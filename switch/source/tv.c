// BienChipocludo (Switch) - reproductor de canales en vivo
//
// Hilos:
//   lector:  abre la señal (HLS, MPEG-TS por HTTP...), elige la calidad y reparte los paquetes
//   video:   decodifica (con el chip de video de la Switch si se puede) y deja el cuadro ya
//            ajustado a la pantalla en una cola pequeña
//   audio:   decodifica y manda el sonido a la salida; su posición es el reloj de la imagen
//   (el hilo principal solo toma el cuadro que ya toca mostrar)
//
// Con decodificación por hardware el chip VIC convierte y escala el cuadro a RGBA directamente,
// así que el procesador casi no trabaja aunque el canal sea 1080p.
#include "tv.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <math.h>
#include <malloc.h>
#include <pthread.h>
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswscale/swscale.h>
#include <libswresample/swresample.h>
#include <libavutil/opt.h>
#include <libavutil/hwcontext.h>
#include <libavutil/channel_layout.h>
#include <libavutil/time.h>

#define OUTQ          3
#define MAX_VPKTS     600
#define MAX_APKTS     900
#define USER_AGENT    "Mozilla/5.0 (Nintendo Switch) BienChipocludo/" APP_VERSION

typedef struct PktNode { AVPacket *pkt; struct PktNode *next; } PktNode;
typedef struct {
    PktNode *head, *tail;
    int n;
    pthread_mutex_t m;
    pthread_cond_t c;
    bool flush_mark;
} PktQueue;

typedef struct { u32 *px; double pts; } OutFrame;

struct Tv {
    char *url;
    TvOptions opt;
    char ca_file[256];

    pthread_t th_read, th_video, th_audio;
    bool started_read, started_video, started_audio;
    pthread_mutex_t m;
    volatile bool quit;
    volatile TvState state;
    char err[96];

    AVFormatContext *fmt;
    AVCodecContext *vdec, *adec;
    AVBufferRef *hwdev;
    int vidx, aidx;
    struct SwsContext *sws;
    SwrContext *swr;
    bool hw_active;

    PktQueue vq, aq;
    volatile bool reader_done;

    // salida de video
    int ow, oh, ostride;            // tamaño ajustado a 1280x720, renglón alineado a 256 bytes
    OutFrame q[OUTQ];
    int qr, qn;
    u32 *shown;
    bool have_shown;
    double shown_pts;
    u64 last_new_ms;

    // reloj
    volatile bool audio_ok;
    volatile bool audio_base_set;
    volatile double audio_base;
    volatile bool video_started;    // el audio espera al primer cuadro
    u64 sys_start;
    double sys_base;
    bool sys_started;
    float volume;

    // datos para la pantalla de información
    TvInfo info;
    volatile int st_dec, st_shown, st_drop;
    u64 st_t0;
};

/* ---------- cola de paquetes ---------- */
static void pq_init(PktQueue *q) { memset(q, 0, sizeof *q); pthread_mutex_init(&q->m, NULL); pthread_cond_init(&q->c, NULL); }
static void pq_clear(PktQueue *q) {
    pthread_mutex_lock(&q->m);
    PktNode *n = q->head;
    while (n) { PktNode *x = n->next; av_packet_free(&n->pkt); free(n); n = x; }
    q->head = q->tail = NULL;
    q->n = 0;
    pthread_mutex_unlock(&q->m);
}
static void pq_destroy(PktQueue *q) { pq_clear(q); pthread_mutex_destroy(&q->m); pthread_cond_destroy(&q->c); }
static int pq_count(PktQueue *q) { pthread_mutex_lock(&q->m); int n = q->n; pthread_mutex_unlock(&q->m); return n; }
static void pq_push(PktQueue *q, AVPacket *src) {
    PktNode *nd = malloc(sizeof *nd);
    if (!nd) return;
    nd->pkt = av_packet_alloc();
    if (!nd->pkt) { free(nd); return; }
    av_packet_move_ref(nd->pkt, src);
    nd->next = NULL;
    pthread_mutex_lock(&q->m);
    if (q->tail) q->tail->next = nd; else q->head = nd;
    q->tail = nd;
    q->n++;
    pthread_cond_signal(&q->c);
    pthread_mutex_unlock(&q->m);
}
// espera hasta 50 ms; NULL si no hay nada
static AVPacket *pq_pop(PktQueue *q) {
    pthread_mutex_lock(&q->m);
    if (!q->head) {
        struct timespec ts;
        clock_gettime(CLOCK_REALTIME, &ts);
        ts.tv_nsec += 50 * 1000000L;
        if (ts.tv_nsec >= 1000000000L) { ts.tv_sec++; ts.tv_nsec -= 1000000000L; }
        pthread_cond_timedwait(&q->c, &q->m, &ts);
    }
    PktNode *nd = q->head;
    if (nd) {
        q->head = nd->next;
        if (!q->head) q->tail = NULL;
        q->n--;
    }
    pthread_mutex_unlock(&q->m);
    if (!nd) return NULL;
    AVPacket *p = nd->pkt;
    free(nd);
    return p;
}

static void set_error(Tv *t, const char *msg) {
    pthread_mutex_lock(&t->m);
    if (t->state != TV_ERROR) {
        snprintf(t->err, sizeof t->err, "%s", msg);
        t->state = TV_ERROR;
    }
    pthread_mutex_unlock(&t->m);
}

static int interrupt_cb(void *opaque) { return ((Tv *)opaque)->quit; }

/* ---------- reloj ---------- */
static double clock_now(Tv *t) {
    if (t->audio_ok) {
        if (!t->audio_base_set) return -1;
        return t->audio_base + (double)plat_audio_played() / 48000.0;
    }
    if (!t->sys_started) return -1;
    return t->sys_base + (double)(plat_ms() - t->sys_start) / 1000.0;
}

static double ts_seconds(AVFormatContext *fmt, int idx, int64_t ts) {
    return ts == AV_NOPTS_VALUE ? NAN : ts * av_q2d(fmt->streams[idx]->time_base);
}

/* ---------- decodificador ---------- */
#ifdef __SWITCH__
static enum AVPixelFormat pick_hw_format(AVCodecContext *ctx, const enum AVPixelFormat *fmts) {
    for (const enum AVPixelFormat *p = fmts; *p != AV_PIX_FMT_NONE; p++) {
#ifdef __SWITCH__
        if (*p == AV_PIX_FMT_NVTEGRA) return *p;
#endif
    }
    return fmts[0];
}
#endif

static AVCodecContext *open_video_decoder(Tv *t, AVStream *st) {
    const AVCodec *c = avcodec_find_decoder(st->codecpar->codec_id);
    if (!c) return NULL;
    AVCodecContext *ctx = avcodec_alloc_context3(c);
    if (!ctx) return NULL;
    avcodec_parameters_to_context(ctx, st->codecpar);
    t->hw_active = false;
#ifdef __SWITCH__
    if (t->opt.hardware && (st->codecpar->codec_id == AV_CODEC_ID_H264 || st->codecpar->codec_id == AV_CODEC_ID_HEVC ||
                            st->codecpar->codec_id == AV_CODEC_ID_MPEG2VIDEO)) {
        if (!t->hwdev) av_hwdevice_ctx_create(&t->hwdev, AV_HWDEVICE_TYPE_NVTEGRA, NULL, NULL, 0);
        if (t->hwdev) {
            ctx->hw_device_ctx = av_buffer_ref(t->hwdev);
            ctx->get_format = pick_hw_format;
            t->hw_active = true;
        }
    }
#endif
    if (!t->hw_active) {
        ctx->thread_count = plat_is_applet_mode() ? 2 : 3;
        ctx->thread_type = FF_THREAD_FRAME | FF_THREAD_SLICE;
        ctx->flags2 |= AV_CODEC_FLAG2_FAST;
    }
    if (avcodec_open2(ctx, c, NULL) < 0) { avcodec_free_context(&ctx); return NULL; }
    return ctx;
}

static AVCodecContext *open_audio_decoder(AVStream *st) {
    const AVCodec *c = avcodec_find_decoder(st->codecpar->codec_id);
    if (!c) return NULL;
    AVCodecContext *ctx = avcodec_alloc_context3(c);
    if (!ctx) return NULL;
    avcodec_parameters_to_context(ctx, st->codecpar);
    if (avcodec_open2(ctx, c, NULL) < 0) { avcodec_free_context(&ctx); return NULL; }
    return ctx;
}

/* ---------- salida de video ---------- */
static bool alloc_output(Tv *t, int vw, int vh, AVRational sar) {
    double aspect = (double)vw / (vh > 0 ? vh : 1);
    if (sar.num > 0 && sar.den > 0) aspect *= (double)sar.num / sar.den;
    int w = SCREEN_W, h = (int)(SCREEN_W / aspect + 0.5);
    if (h > SCREEN_H) { h = SCREEN_H; w = (int)(SCREEN_H * aspect + 0.5); }
    w &= ~1;
    h &= ~1;
    if (w == t->ow && h == t->oh && t->q[0].px) return true;
    pthread_mutex_lock(&t->m);
    for (int i = 0; i < OUTQ; i++) { free(t->q[i].px); t->q[i].px = NULL; }
    free(t->shown);
    t->shown = NULL;
    t->qr = t->qn = 0;
    t->have_shown = false;
    t->ow = w;
    t->oh = h;
    t->ostride = ((w * 4 + 255) & ~255) / 4;        // el VIC pide renglones alineados a 256 bytes
    size_t sz = ((size_t)t->ostride * (h + 2) * 4 + 0xFFF) & ~(size_t)0xFFF;
    bool ok = true;
    for (int i = 0; i < OUTQ; i++) { t->q[i].px = memalign(0x1000, sz); ok = ok && t->q[i].px; }
    t->shown = memalign(0x1000, sz);
    ok = ok && t->shown;
    pthread_mutex_unlock(&t->m);
    return ok;
}

#ifdef __SWITCH__
static void noop_free(void *opaque, uint8_t *data) { (void)opaque; (void)data; }
#endif

// convierte el cuadro decodificado a RGBA del tamaño de salida, en dst
static bool convert_frame(Tv *t, AVFrame *f, u32 *dst) {
    size_t sz = (size_t)t->ostride * t->oh * 4;
#ifdef __SWITCH__
    if (f->format == AV_PIX_FMT_NVTEGRA) {
        AVFrame *o = av_frame_alloc();
        if (!o) return false;
        o->format = AV_PIX_FMT_RGBA;
        o->width = t->ow;
        o->height = t->oh;
        o->data[0] = (uint8_t *)dst;
        o->linesize[0] = t->ostride * 4;
        o->buf[0] = av_buffer_create((uint8_t *)dst, sz, noop_free, NULL, 0);
        int r = o->buf[0] ? av_hwframe_transfer_data(o, f, 0) : -1;
        av_frame_free(&o);
        return r >= 0;
    }
#endif
    t->sws = sws_getCachedContext(t->sws, f->width, f->height, f->format, t->ow, t->oh, AV_PIX_FMT_RGBA,
                                  SWS_FAST_BILINEAR, NULL, NULL, NULL);
    if (!t->sws) return false;
    uint8_t *d[4] = {(uint8_t *)dst, NULL, NULL, NULL};
    int ls[4] = {t->ostride * 4, 0, 0, 0};
    sws_scale(t->sws, (const uint8_t *const *)f->data, f->linesize, 0, f->height, d, ls);
    (void)sz;
    return true;
}

static int out_count(Tv *t) { pthread_mutex_lock(&t->m); int n = t->qn; pthread_mutex_unlock(&t->m); return n; }

static void push_video(Tv *t, AVFrame *f, double pts) {
    if (!alloc_output(t, f->width, f->height, f->sample_aspect_ratio)) { set_error(t, "sin memoria"); return; }
    while (!t->quit && out_count(t) >= OUTQ) plat_sleep_ms(3);
    if (t->quit) return;
    double now = clock_now(t);
    // un cuadro que ya va tarde se salta sin convertirlo
    if (t->have_shown && now >= 0 && !isnan(pts) && pts < now - 0.25) { t->st_drop++; return; }
    pthread_mutex_lock(&t->m);
    int slot = (t->qr + t->qn) % OUTQ;
    u32 *dst = t->q[slot].px;
    pthread_mutex_unlock(&t->m);
    if (!convert_frame(t, f, dst)) {
        if (f->format != AV_PIX_FMT_NONE && t->hw_active) set_error(t, "falló el chip de video");
        return;
    }
    pthread_mutex_lock(&t->m);
    t->q[slot].pts = pts;
    t->qn++;
    pthread_mutex_unlock(&t->m);
    t->video_started = true;
}

static void *video_thread(void *arg) {
    Tv *t = arg;
    AVFrame *f = av_frame_alloc();
    while (!t->quit) {
        AVPacket *pkt = pq_pop(&t->vq);
        if (!pkt) {
            if (t->reader_done && pq_count(&t->vq) == 0) break;
            continue;
        }
        int r = avcodec_send_packet(t->vdec, pkt);
        av_packet_free(&pkt);
        if (r < 0 && r != AVERROR(EAGAIN)) continue;
        while (!t->quit && avcodec_receive_frame(t->vdec, f) == 0) {
            t->st_dec++;
            int64_t ts = f->best_effort_timestamp != AV_NOPTS_VALUE ? f->best_effort_timestamp : f->pts;
            double pts = ts_seconds(t->fmt, t->vidx, ts);
            if (!t->info.width) {
                t->info.width = f->width;
                t->info.height = f->height;
            }
            push_video(t, f, pts);
            av_frame_unref(f);
        }
    }
    av_frame_free(&f);
    return NULL;
}

/* ---------- audio ---------- */
static void *audio_thread(void *arg) {
    Tv *t = arg;
    AVFrame *f = av_frame_alloc();
    static int16_t out[8192 * 2];
    u64 wait_start = plat_ms();
    // espera el primer cuadro (o 3 s) para que imagen y sonido arranquen juntos
    while (!t->quit && !t->video_started && t->vidx >= 0 && plat_ms() - wait_start < 3000) plat_sleep_ms(5);
    u64 written = 0;
    while (!t->quit) {
        AVPacket *pkt = pq_pop(&t->aq);
        if (!pkt) {
            if (t->reader_done && pq_count(&t->aq) == 0) break;
            continue;
        }
        int r = avcodec_send_packet(t->adec, pkt);
        av_packet_free(&pkt);
        if (r < 0 && r != AVERROR(EAGAIN)) continue;
        while (!t->quit && avcodec_receive_frame(t->adec, f) == 0) {
            int64_t ts = f->best_effort_timestamp != AV_NOPTS_VALUE ? f->best_effort_timestamp : f->pts;
            double pts = ts_seconds(t->fmt, t->aidx, ts);
            if (!t->swr) {
                AVChannelLayout stereo = AV_CHANNEL_LAYOUT_STEREO;
                if (swr_alloc_set_opts2(&t->swr, &stereo, AV_SAMPLE_FMT_S16, 48000, &f->ch_layout, f->format,
                                        f->sample_rate, 0, NULL) < 0 || swr_init(t->swr) < 0) {
                    swr_free(&t->swr);
                    av_frame_unref(f);
                    continue;
                }
            }
            if (!isnan(pts)) {
                double expected = t->audio_base + (double)written / 48000.0;
                if (!t->audio_base_set) { t->audio_base = pts; t->audio_base_set = true; written = 0; }
                else if (fabs(pts - expected) > 2.0) {
                    // salto en las marcas de tiempo (cambio de segmento o reinicio de la señal)
                    t->audio_base = pts - (double)written / 48000.0;
                }
            }
            uint8_t *o[1] = {(uint8_t *)out};
            int n = swr_convert(t->swr, o, 8192, (const uint8_t **)f->extended_data, f->nb_samples);
            if (n > 0) {
                float v = t->volume;
                if (v < 0.999f) for (int i = 0; i < n * 2; i++) out[i] = (int16_t)(out[i] * v);
                plat_audio_write(out, n);    // se bloquea si la salida va llena: eso marca el ritmo
                written += (u64)n;
            }
            av_frame_unref(f);
        }
    }
    av_frame_free(&f);
    return NULL;
}

/* ---------- elegir calidad ---------- */
static long stream_bitrate(AVFormatContext *fmt, int idx) {
    AVStream *st = fmt->streams[idx];
    if (st->codecpar->bit_rate > 0) return (long)st->codecpar->bit_rate;
    for (unsigned p = 0; p < fmt->nb_programs; p++) {
        AVProgram *pr = fmt->programs[p];
        for (unsigned k = 0; k < pr->nb_stream_indexes; k++) {
            if ((int)pr->stream_index[k] != idx) continue;
            AVDictionaryEntry *e = av_dict_get(pr->metadata, "variant_bitrate", NULL, 0);
            if (e) return atol(e->value);
        }
    }
    return 0;
}

static int choose_video(Tv *t) {
    int best = -1, bh = 0, count = 0;
    long bbr = 0;
    int maxh = t->opt.max_height > 0 ? t->opt.max_height : 100000;
    for (unsigned i = 0; i < t->fmt->nb_streams; i++) {
        AVCodecParameters *cp = t->fmt->streams[i]->codecpar;
        if (cp->codec_type != AVMEDIA_TYPE_VIDEO || (t->fmt->streams[i]->disposition & AV_DISPOSITION_ATTACHED_PIC)) continue;
        if (!avcodec_find_decoder(cp->codec_id)) continue;
        count++;
        int h = cp->height > 0 ? cp->height : 480;
        long br = stream_bitrate(t->fmt, (int)i);
        bool fits = h <= maxh;
        bool bfits = bh <= maxh;
        bool better;
        if (best < 0) better = true;
        else if (fits != bfits) better = fits;
        else if (fits) better = h > bh || (h == bh && br > bbr);
        else better = h < bh || (h == bh && br < bbr);
        if (better) { best = (int)i; bh = h; bbr = br; }
    }
    t->info.variants = count;
    t->info.bitrate = bbr;
    return best;
}

static void *read_thread(void *arg) {
    Tv *t = arg;
    AVDictionary *o = NULL;
    av_dict_set(&o, "user_agent", USER_AGENT, 0);
    av_dict_set(&o, "rw_timeout", "12000000", 0);
    av_dict_set(&o, "timeout", "12000000", 0);
    av_dict_set(&o, "reconnect", "1", 0);
    av_dict_set(&o, "reconnect_streamed", "1", 0);
    av_dict_set(&o, "reconnect_delay_max", "4", 0);
    av_dict_set(&o, "http_persistent", "1", 0);
    av_dict_set(&o, "tls_verify", "0", 0);
    if (t->ca_file[0]) av_dict_set(&o, "ca_file", t->ca_file, 0);
    av_dict_set(&o, "probesize", "1500000", 0);
    av_dict_set(&o, "analyzeduration", "2500000", 0);
    t->fmt = avformat_alloc_context();
    if (!t->fmt) { set_error(t, "sin memoria"); av_dict_free(&o); return NULL; }
    t->fmt->interrupt_callback.callback = interrupt_cb;
    t->fmt->interrupt_callback.opaque = t;
    int r = avformat_open_input(&t->fmt, t->url, NULL, &o);
    av_dict_free(&o);
    if (r < 0) {
        t->fmt = NULL;
        if (!t->quit) {
            char e[64];
            av_strerror(r, e, sizeof e);
            char msg[96];
            snprintf(msg, sizeof msg, r == AVERROR_HTTP_FORBIDDEN ? "la señal no permite verse aquí (403)" :
                     r == AVERROR_HTTP_NOT_FOUND ? "la señal ya no existe (404)" : "no respondió (%s)", e);
            set_error(t, msg);
        }
        t->reader_done = true;
        return NULL;
    }
    if (avformat_find_stream_info(t->fmt, NULL) < 0 && !t->quit) {
        set_error(t, "no se pudo leer la señal");
        t->reader_done = true;
        return NULL;
    }
    if (t->quit) { t->reader_done = true; return NULL; }
    t->vidx = choose_video(t);
    t->aidx = av_find_best_stream(t->fmt, AVMEDIA_TYPE_AUDIO, -1, t->vidx, NULL, 0);
    if (t->aidx >= 0 && !avcodec_find_decoder(t->fmt->streams[t->aidx]->codecpar->codec_id)) t->aidx = -1;
    if (t->vidx < 0 && t->aidx < 0) { set_error(t, "formato no compatible"); t->reader_done = true; return NULL; }
    for (unsigned i = 0; i < t->fmt->nb_streams; i++)
        t->fmt->streams[i]->discard = ((int)i == t->vidx || (int)i == t->aidx) ? AVDISCARD_DEFAULT : AVDISCARD_ALL;

    if (t->vidx >= 0) {
        AVStream *vs = t->fmt->streams[t->vidx];
        snprintf(t->info.codec, sizeof t->info.codec, "%s", avcodec_get_name(vs->codecpar->codec_id));
        t->vdec = open_video_decoder(t, vs);
        if (!t->vdec && t->hw_active) { t->opt.hardware = false; t->vdec = open_video_decoder(t, vs); }
        if (!t->vdec) { set_error(t, "no se puede decodificar el video"); t->reader_done = true; return NULL; }
        t->info.hw = t->hw_active;
    }
    if (t->aidx >= 0) {
        t->adec = open_audio_decoder(t->fmt->streams[t->aidx]);
        if (t->adec && plat_audio_open()) t->audio_ok = true;
        else if (t->adec) avcodec_free_context(&t->adec);
        if (!t->audio_ok) t->aidx = -1;
        t->info.audio = t->audio_ok;
    }
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 256 * 1024);
    if (t->vdec) t->started_video = pthread_create(&t->th_video, &at, video_thread, t) == 0;
    if (t->audio_ok) t->started_audio = pthread_create(&t->th_audio, &at, audio_thread, t) == 0;
    pthread_attr_destroy(&at);

    AVPacket *pkt = av_packet_alloc();
    int errors = 0;
    while (!t->quit) {
        // no leer de más si las colas van llenas
        if (pq_count(&t->vq) > MAX_VPKTS || pq_count(&t->aq) > MAX_APKTS) { plat_sleep_ms(10); continue; }
        r = av_read_frame(t->fmt, pkt);
        if (r < 0) {
            if (t->quit) break;
            if (r == AVERROR(EAGAIN)) { plat_sleep_ms(10); continue; }
            if (r == AVERROR_EOF || ++errors > 20) {
                set_error(t, r == AVERROR_EOF ? "la transmisión terminó" : "se perdió la señal");
                break;
            }
            plat_sleep_ms(200);
            continue;
        }
        errors = 0;
        if (pkt->stream_index == t->vidx) pq_push(&t->vq, pkt);
        else if (pkt->stream_index == t->aidx) pq_push(&t->aq, pkt);
        av_packet_unref(pkt);
    }
    av_packet_free(&pkt);
    t->reader_done = true;
    return NULL;
}

/* ---------- API ---------- */
Tv *tv_open(const char *url, const TvOptions *opt) {
    Tv *t = calloc(1, sizeof *t);
    if (!t) return NULL;
    t->url = strdup(url);
    t->opt = *opt;
    if (opt->ca_file) snprintf(t->ca_file, sizeof t->ca_file, "%s", opt->ca_file);
    t->opt.ca_file = t->ca_file;
    t->vidx = t->aidx = -1;
    t->volume = 1.0f;
    t->state = TV_CONNECTING;
    t->st_t0 = plat_ms();
    pthread_mutex_init(&t->m, NULL);
    pq_init(&t->vq);
    pq_init(&t->aq);
    plat_cpu_boost(true);
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 512 * 1024);
    t->started_read = pthread_create(&t->th_read, &at, read_thread, t) == 0;
    pthread_attr_destroy(&at);
    if (!t->started_read) set_error(t, "no se pudo iniciar");
    return t;
}

void tv_close(Tv *t) {
    if (!t) return;
    t->quit = true;
    if (t->started_read) pthread_join(t->th_read, NULL);
    t->reader_done = true;
    if (t->started_video) pthread_join(t->th_video, NULL);
    if (t->started_audio) pthread_join(t->th_audio, NULL);
    if (t->audio_ok) { plat_audio_flush(); plat_audio_close(); }
    plat_cpu_boost(false);
    pq_destroy(&t->vq);
    pq_destroy(&t->aq);
    if (t->vdec) avcodec_free_context(&t->vdec);
    if (t->adec) avcodec_free_context(&t->adec);
    if (t->hwdev) av_buffer_unref(&t->hwdev);
    if (t->fmt) avformat_close_input(&t->fmt);
    if (t->sws) sws_freeContext(t->sws);
    if (t->swr) swr_free(&t->swr);
    for (int i = 0; i < OUTQ; i++) free(t->q[i].px);
    free(t->shown);
    free(t->url);
    pthread_mutex_destroy(&t->m);
    free(t);
}

TvState tv_state(Tv *t) {
    if (!t) return TV_ERROR;
    if (t->state == TV_ERROR) return TV_ERROR;
    if (!t->have_shown) return TV_CONNECTING;
    if (plat_ms() - t->last_new_ms > 1500) return TV_BUFFERING;
    return TV_PLAYING;
}

const char *tv_error(Tv *t) { return t ? t->err : ""; }

void tv_set_volume(Tv *t, float v) { if (t) t->volume = v < 0 ? 0 : v > 1 ? 1 : v; }

bool tv_frame(Tv *t, const u32 **px, int *w, int *h, int *stride_px) {
    if (!t) return false;
    bool changed = false;
    double now = clock_now(t);
    for (;;) {
        pthread_mutex_lock(&t->m);
        if (!t->qn || !t->shown) { pthread_mutex_unlock(&t->m); break; }
        OutFrame *f = &t->q[t->qr];
        double pts = f->pts;
        bool newer_due = t->qn > 1 && now >= 0 && t->q[(t->qr + 1) % OUTQ].pts <= now + 0.005;
        pthread_mutex_unlock(&t->m);
        if (!t->audio_ok && !t->sys_started) { t->sys_started = true; t->sys_base = isnan(pts) ? 0 : pts; t->sys_start = plat_ms(); now = t->sys_base; }
        // sin audio todavía: el primer cuadro se muestra de una vez
        if (t->have_shown && !isnan(pts) && (now < 0 || pts > now + 0.005)) {
            // si el reloj se fue muy lejos (salto de marcas), no congelar la imagen
            if (now >= 0 && pts - now > 3.0) { if (!t->audio_ok) { t->sys_base = pts; t->sys_start = plat_ms(); } }
            else break;
        }
        if (newer_due && t->have_shown) {
            t->st_drop++;
        } else {
            memcpy(t->shown, f->px, (size_t)t->ostride * t->oh * 4);
            t->shown_pts = pts;
            t->have_shown = true;
            t->last_new_ms = plat_ms();
            t->st_shown++;
            changed = true;
        }
        pthread_mutex_lock(&t->m);
        t->qr = (t->qr + 1) % OUTQ;
        t->qn--;
        pthread_mutex_unlock(&t->m);
        if (now < 0) break;
    }
    // estadísticas
    u64 ms = plat_ms();
    if (ms - t->st_t0 >= 1000) {
        float s = (ms - t->st_t0) / 1000.0f;
        t->info.fps_decoded = t->st_dec / s;
        t->info.fps_shown = t->st_shown / s;
        t->info.dropped += t->st_drop;
        t->st_dec = t->st_shown = t->st_drop = 0;
        t->st_t0 = ms;
    }
    if (!t->have_shown) return false;
    *px = t->shown;
    *w = t->ow;
    *h = t->oh;
    *stride_px = t->ostride;
    return changed;
}

TvInfo tv_info(Tv *t) {
    TvInfo i = {0};
    if (t) i = t->info;
    return i;
}

typedef struct { u64 deadline; } ProbeCtx;
static int probe_interrupt(void *opaque) { return plat_ms() > ((ProbeCtx *)opaque)->deadline; }

bool tv_probe(const char *url, const char *ca_file, int timeout_ms, char *info, size_t info_cap) {
    ProbeCtx pc = {plat_ms() + (u64)timeout_ms};
    AVFormatContext *fmt = avformat_alloc_context();
    if (!fmt) return false;
    fmt->interrupt_callback.callback = probe_interrupt;
    fmt->interrupt_callback.opaque = &pc;
    AVDictionary *o = NULL;
    av_dict_set(&o, "user_agent", USER_AGENT, 0);
    av_dict_set(&o, "tls_verify", "0", 0);
    if (ca_file && ca_file[0]) av_dict_set(&o, "ca_file", ca_file, 0);
    av_dict_set(&o, "probesize", "500000", 0);
    av_dict_set(&o, "analyzeduration", "1000000", 0);
    int r = avformat_open_input(&fmt, url, NULL, &o);
    av_dict_free(&o);
    if (r < 0) {
        if (info) snprintf(info, info_cap, r == AVERROR_HTTP_FORBIDDEN ? "bloqueada (403)" : r == AVERROR_HTTP_NOT_FOUND ? "no existe (404)" :
                           plat_ms() > pc.deadline ? "no respondió" : "falló");
        return false;
    }
    bool ok = avformat_find_stream_info(fmt, NULL) >= 0;
    int best_h = 0;
    for (unsigned i = 0; ok && i < fmt->nb_streams; i++)
        if (fmt->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_VIDEO && fmt->streams[i]->codecpar->height > best_h)
            best_h = fmt->streams[i]->codecpar->height;
    if (info) {
        if (!ok) snprintf(info, info_cap, "no se pudo leer");
        else if (best_h) snprintf(info, info_cap, "funciona · %dp", best_h);
        else snprintf(info, info_cap, "funciona · solo audio");
    }
    avformat_close_input(&fmt);
    return ok;
}
