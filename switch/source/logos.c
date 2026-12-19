// BienChipocludo (Switch) - logos de los canales
#include "logos.h"
#include "net.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <sys/stat.h>

#define CACHE   256
#define PENDING 64
#define WORKERS 2

typedef enum { L_EMPTY, L_WAIT, L_LOADING, L_READY, L_FAILED } LState;
typedef struct {
    char *url;
    u32 hash;
    LState st;
    Image img;
    u64 used;
} Logo;

static Logo s_c[CACHE];
static pthread_mutex_t s_m = PTHREAD_MUTEX_INITIALIZER;
static pthread_t s_th[WORKERS];
static bool s_started[WORKERS];
static volatile bool s_quit;
static volatile bool s_changed;
static u64 s_tick;
static char s_dir[256];

static u32 fnv(const char *s) {
    u32 h = 2166136261u;
    while (*s) { h ^= (u8)*s++; h *= 16777619u; }
    return h;
}

static bool read_cache(u32 h, char **data, size_t *len) {
    char p[300];
    snprintf(p, sizeof p, "%s/%08x.img", s_dir, h);
    FILE *f = fopen(p, "rb");
    if (!f) return false;
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (n <= 0 || n > 4 * 1024 * 1024) { fclose(f); return false; }
    *data = malloc((size_t)n);
    if (!*data) { fclose(f); return false; }
    *len = fread(*data, 1, (size_t)n, f);
    fclose(f);
    return *len == (size_t)n;
}

static void write_cache(u32 h, const char *data, size_t len) {
    char p[300];
    snprintf(p, sizeof p, "%s/%08x.img", s_dir, h);
    FILE *f = fopen(p, "wb");
    if (!f) return;
    fwrite(data, 1, len, f);
    fclose(f);
}

static void *worker(void *arg) {
    (void)arg;
    while (!s_quit) {
        // el pedido más reciente que espera
        pthread_mutex_lock(&s_m);
        int pick = -1;
        u64 best = 0;
        for (int i = 0; i < CACHE; i++)
            if (s_c[i].st == L_WAIT && s_c[i].used >= best) { best = s_c[i].used; pick = i; }
        char *url = NULL;
        u32 h = 0;
        if (pick >= 0) { s_c[pick].st = L_LOADING; url = strdup(s_c[pick].url); h = s_c[pick].hash; }
        pthread_mutex_unlock(&s_m);
        if (pick < 0) { plat_sleep_ms(30); continue; }

        char *data = NULL;
        size_t len = 0;
        bool from_disk = read_cache(h, &data, &len);
        if (!from_disk) net_get(url, &data, &len, 3 * 1024 * 1024, 12000, &s_quit);
        Image full = {0}, fit = {0};
        bool ok = data && image_decode(&full, (const u8 *)data, len) && image_fit_copy(&fit, &full, LOGO_W, LOGO_H);
        if (ok && !from_disk) write_cache(h, data, len);
        image_free(&full);
        free(data);

        pthread_mutex_lock(&s_m);
        // el lugar pudo haberse reutilizado mientras tanto
        if (s_c[pick].st == L_LOADING && s_c[pick].url && !strcmp(s_c[pick].url, url)) {
            if (ok) { s_c[pick].img = fit; s_c[pick].st = L_READY; }
            else { s_c[pick].st = L_FAILED; image_free(&fit); }
            s_changed = true;
        } else image_free(&fit);
        pthread_mutex_unlock(&s_m);
        free(url);
    }
    return NULL;
}

void logos_init(void) {
    snprintf(s_dir, sizeof s_dir, "%s/logos", plat_config_dir());
    mkdir(s_dir, 0777);
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 256 * 1024);
    for (int i = 0; i < WORKERS; i++) s_started[i] = pthread_create(&s_th[i], &at, worker, NULL) == 0;
    pthread_attr_destroy(&at);
}

void logos_exit(void) {
    s_quit = true;
    for (int i = 0; i < WORKERS; i++) if (s_started[i]) pthread_join(s_th[i], NULL);
    for (int i = 0; i < CACHE; i++) { free(s_c[i].url); image_free(&s_c[i].img); }
    memset(s_c, 0, sizeof s_c);
}

const Image *logo_get(const char *url) {
    if (!url || !url[0]) return NULL;
    u32 h = fnv(url);
    const Image *res = NULL;
    pthread_mutex_lock(&s_m);
    s_tick++;
    int found = -1, free_slot = -1, oldest = -1;
    u64 old_t = (u64)-1;
    for (int i = 0; i < CACHE; i++) {
        if (s_c[i].st == L_EMPTY) { if (free_slot < 0) free_slot = i; continue; }
        if (s_c[i].hash == h && !strcmp(s_c[i].url, url)) { found = i; break; }
        if (s_c[i].st != L_LOADING && s_c[i].used < old_t) { old_t = s_c[i].used; oldest = i; }
    }
    if (found >= 0) {
        s_c[found].used = s_tick;
        if (s_c[found].st == L_READY) res = &s_c[found].img;
    } else {
        int slot = free_slot >= 0 ? free_slot : oldest;
        if (slot >= 0) {
            free(s_c[slot].url);
            image_free(&s_c[slot].img);
            s_c[slot].url = strdup(url);
            s_c[slot].hash = h;
            s_c[slot].st = L_WAIT;
            s_c[slot].used = s_tick;
        }
    }
    // no dejar que se junten demasiados pedidos viejos: los que esperan desde hace mucho se olvidan
    int waiting = 0;
    for (int i = 0; i < CACHE; i++) if (s_c[i].st == L_WAIT) waiting++;
    if (waiting > PENDING) {
        for (int i = 0; i < CACHE && waiting > PENDING; i++)
            if (s_c[i].st == L_WAIT && s_tick - s_c[i].used > 200) { free(s_c[i].url); s_c[i].url = NULL; s_c[i].st = L_EMPTY; waiting--; }
    }
    pthread_mutex_unlock(&s_m);
    return res;
}

bool logos_changed(void) {
    bool c = s_changed;
    s_changed = false;
    return c;
}
