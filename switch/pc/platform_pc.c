// BienChipocludo (Switch) - plataforma de pruebas en PC (sin ventana: guarda capturas)
#include "../source/common.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <pthread.h>
#include <sys/stat.h>

static u8 *s_font;

bool plat_init(void) { return true; }
void plat_exit(void) {}
bool plat_loop(void) { return true; }
void plat_input(Input *in) { memset(in, 0, sizeof *in); }
u32 *plat_fb_begin(int *s) { *s = SCREEN_W; return NULL; }
void plat_fb_end(void) {}

const void *plat_font(size_t *size) {
    FILE *f = fopen("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    s_font = malloc((size_t)n);
    fread(s_font, 1, (size_t)n, f);
    fclose(f);
    *size = (size_t)n;
    return s_font;
}

u64 plat_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (u64)ts.tv_sec * 1000 + (u64)ts.tv_nsec / 1000000;
}
void plat_sleep_ms(int ms) { usleep((useconds_t)ms * 1000); }
bool plat_get_ip(char *out, size_t len) { snprintf(out, len, "192.168.1.50"); return true; }
const char *plat_config_dir(void) { return "pc_config"; }
bool plat_keyboard(const char *title, const char *initial, char *out, size_t cap) {
    const char *v = getenv("BC_KEYBOARD");
    if (!v) return false;
    snprintf(out, cap, "%s", v);
    return true;
}
void plat_screen_awake(bool on) { (void)on; }
int plat_system_lang(void) { return 0; }

/* ---------------- misc ---------------- */
static char s_self[512] = "pc_config/BienChipocludo.nro";
void plat_set_self_path(const char *a) { if (a && a[0]) snprintf(s_self, sizeof s_self, "%s", a); }
const char *plat_self_path(void) { return s_self; }
int g_pc_relaunch;
void plat_relaunch(void) { g_pc_relaunch = 1; }
void plat_cpu_boost(bool on) { (void)on; }
void plat_rand(void *buf, size_t len) {
    FILE *f = fopen("/dev/urandom", "rb");
    if (f) { fread(buf, 1, len, f); fclose(f); }
}

/* ---------------- audio: real-time simulation (no sound) ---------------- */
static pthread_mutex_t s_am = PTHREAD_MUTEX_INITIALIZER;
static u64 s_written, s_played, s_last;
static bool s_aopen;
u64 g_pc_audio_frames_total;

static void a_update(void) {
    u64 now = plat_ms();
    if (s_last) {
        u64 add = (now - s_last) * 48;
        s_played += add;
        if (s_played > s_written) s_played = s_written;
    }
    s_last = now;
}
bool plat_audio_open(void) { s_aopen = true; s_written = s_played = 0; s_last = 0; return true; }
void plat_audio_write(const int16_t *pcm, int frames) {
    (void)pcm;
    for (;;) {
        pthread_mutex_lock(&s_am);
        a_update();
        bool full = s_written - s_played > 6 * 1024;
        if (!full) { s_written += (u64)frames; g_pc_audio_frames_total += (u64)frames; }
        pthread_mutex_unlock(&s_am);
        if (!full) return;
        usleep(2000);
    }
}
u64 plat_audio_played(void) {
    pthread_mutex_lock(&s_am);
    a_update();
    u64 v = s_played;
    pthread_mutex_unlock(&s_am);
    return v;
}
void plat_audio_flush(void) { pthread_mutex_lock(&s_am); s_written = s_played = 0; s_last = 0; pthread_mutex_unlock(&s_am); }
void plat_audio_close(void) { s_aopen = false; }
bool plat_is_applet_mode(void) { return getenv("BC_APPLET") != NULL; }
bool plat_clock(int *h, int *m) {
    if (getenv("BC_FAKE_TIME")) { *h = 15; *m = 43; return true; }
    time_t t = time(NULL); struct tm tm; localtime_r(&t, &tm); *h = tm.tm_hour; *m = tm.tm_min; return true;
}
bool plat_battery(int *p, bool *c) { *p = 76; *c = false; return true; }
