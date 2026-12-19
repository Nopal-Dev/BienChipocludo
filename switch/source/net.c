// BienChipocludo (Switch) - descargas por HTTP/HTTPS
#include "net.h"
#include "cacert.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <libavformat/avformat.h>
#include <libavutil/dict.h>

static char s_ca[256];

void net_init(void) {
    avformat_network_init();
    snprintf(s_ca, sizeof s_ca, "%s/cacert.pem", plat_config_dir());
    struct stat st;
    if (stat(s_ca, &st) == 0 && st.st_size == (off_t)(sizeof(k_cacert_pem) - 1)) return;
    FILE *f = fopen(s_ca, "wb");
    if (!f) { s_ca[0] = 0; return; }
    fwrite(k_cacert_pem, 1, sizeof(k_cacert_pem) - 1, f);
    fclose(f);
}

const char *net_ca_file(void) { return s_ca; }

typedef struct { u64 deadline; volatile bool *cancel; } Ctx;
static int interrupt_cb(void *o) {
    Ctx *c = o;
    return plat_ms() > c->deadline || (c->cancel && *c->cancel);
}

bool net_get(const char *url, char **out, size_t *len, size_t max_bytes, int timeout_ms, volatile bool *cancel) {
    *out = NULL;
    *len = 0;
    Ctx ctx = {plat_ms() + (u64)timeout_ms, cancel};
    AVIOInterruptCB cb = {interrupt_cb, &ctx};
    AVDictionary *o = NULL;
    av_dict_set(&o, "user_agent", "BienChipocludo/" APP_VERSION " (Nintendo Switch)", 0);
    av_dict_set(&o, "tls_verify", "0", 0);
    if (s_ca[0]) av_dict_set(&o, "ca_file", s_ca, 0);
    av_dict_set(&o, "rw_timeout", "10000000", 0);
    AVIOContext *io = NULL;
    int r = avio_open2(&io, url, AVIO_FLAG_READ, &cb, &o);
    av_dict_free(&o);
    if (r < 0 || !io) return false;
    size_t cap = 64 * 1024, n = 0;
    char *buf = malloc(cap + 1);
    bool ok = buf != NULL;
    while (ok) {
        if (n == cap) {
            if (cap >= max_bytes) { ok = false; break; }
            cap *= 2;
            if (cap > max_bytes) cap = max_bytes;
            char *nb = realloc(buf, cap + 1);
            if (!nb) { ok = false; break; }
            buf = nb;
        }
        int got = avio_read(io, (unsigned char *)buf + n, (int)(cap - n));
        if (got == AVERROR_EOF || got == 0) break;
        if (got < 0) { ok = false; break; }
        n += (size_t)got;
    }
    avio_closep(&io);
    if (!ok || !n) { free(buf); return false; }
    buf[n] = 0;
    *out = buf;
    *len = n;
    return true;
}
