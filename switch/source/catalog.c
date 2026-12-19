// BienChipocludo (Switch) - carga del catálogo, en el mismo orden que la app de Fire TV:
//   1. canales.m3u incluida (números desde 101)
//   2. canales_mexico.m3u: primero la versión de GitHub (se regenera cada semana), si no la incluida (1001)
//   3. lista gratuita de m3uplayerpro (3001), si responde
//   4. la lista M3U extra de Ajustes (5001)
#include "catalog.h"
#include "net.h"
#include "settings.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>

#define LISTA_MEXICO_GITHUB "https://raw.githubusercontent.com/Nopal-Dev/BienChipocludo/main/app/src/main/assets/canales_mexico.m3u"
#define LISTA_OFICIAL_GRATUITA "https://m3uplayerpro.com/free-streams/country/mexico/playlist.m3u"

#ifdef __SWITCH__
#include "canales_m3u.h"
#include "canales_mexico_m3u.h"
static const char *embedded(const char *name, size_t *len) {
    if (!strcmp(name, "canales.m3u")) { *len = canales_m3u_size; return (const char *)canales_m3u; }
    *len = canales_mexico_m3u_size;
    return (const char *)canales_mexico_m3u;
}
#else
static char *s_emb[2];
static size_t s_emb_len[2];
static const char *embedded(const char *name, size_t *len) {
    int i = strcmp(name, "canales.m3u") ? 1 : 0;
    if (!s_emb[i]) {
        const char *dir = getenv("BC_ASSETS") ? getenv("BC_ASSETS") : "../app/src/main/assets";
        char p[512];
        snprintf(p, sizeof p, "%s/%s", dir, name);
        FILE *f = fopen(p, "rb");
        if (!f) { *len = 0; return ""; }
        fseek(f, 0, SEEK_END);
        long n = ftell(f);
        fseek(f, 0, SEEK_SET);
        s_emb[i] = malloc((size_t)n + 1);
        s_emb_len[i] = fread(s_emb[i], 1, (size_t)n, f);
        s_emb[i][s_emb_len[i]] = 0;
        fclose(f);
    }
    *len = s_emb_len[i];
    return s_emb[i];
}
#endif

static pthread_mutex_t s_m = PTHREAD_MUTEX_INITIALIZER;
static volatile bool s_busy;
static bool s_has_new;
static ChannelList s_new;
static char s_warn[256];

static const char *env_or(const char *k, const char *def) {
#ifndef __SWITCH__
    const char *v = getenv(k);
    if (v) return v;
#else
    (void)k;
#endif
    return def;
}

static void *load_thread(void *arg) {
    (void)arg;
    ChannelList raw = {0};
    char warn[256] = "";
    size_t len = 0;
    const char *inc = embedded("canales.m3u", &len);
    m3u_parse(&raw, inc, len, 101);

    char *txt = NULL;
    size_t tl = 0;
    const char *mx_url = env_or("BC_LISTA_MEXICO", LISTA_MEXICO_GITHUB);
    if (mx_url[0] && net_get(mx_url, &txt, &tl, 8 * 1024 * 1024, 8000, NULL) && !strncmp(txt, "#EXTM3U", 7)) {
        m3u_parse(&raw, txt, tl, 1001);
    } else {
        const char *mx = embedded("canales_mexico.m3u", &len);
        m3u_parse(&raw, mx, len, 1001);
    }
    free(txt);
    txt = NULL;

    const char *of_url = env_or("BC_LISTA_OFICIAL", LISTA_OFICIAL_GRATUITA);
    if (of_url[0] && net_get(of_url, &txt, &tl, 8 * 1024 * 1024, 6000, NULL)) m3u_parse(&raw, txt, tl, 3001);
    free(txt);
    txt = NULL;

    if (g_set.extra_list[0]) {
        if (net_get(g_set.extra_list, &txt, &tl, 16 * 1024 * 1024, 10000, NULL)) {
            if (!m3u_parse(&raw, txt, tl, 5001)) snprintf(warn, sizeof warn, "La lista extra no tiene canales");
        } else snprintf(warn, sizeof warn, "La lista extra no respondió");
        free(txt);
    }

    ChannelList comb;
    chlist_combine(&raw, &comb);
    chlist_free(&raw);
    pthread_mutex_lock(&s_m);
    chlist_free(&s_new);
    s_new = comb;
    s_has_new = true;
    snprintf(s_warn, sizeof s_warn, "%s", warn);
    s_busy = false;
    pthread_mutex_unlock(&s_m);
    return NULL;
}

void catalog_start(void) {
    pthread_mutex_lock(&s_m);
    if (s_busy) { pthread_mutex_unlock(&s_m); return; }
    s_busy = true;
    pthread_mutex_unlock(&s_m);
    pthread_t th;
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 256 * 1024);
    pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
    if (pthread_create(&th, &at, load_thread, NULL) != 0) s_busy = false;
    pthread_attr_destroy(&at);
}

bool catalog_busy(void) { return s_busy; }

bool catalog_take(ChannelList *out, char *warn, size_t warn_cap) {
    pthread_mutex_lock(&s_m);
    bool has = s_has_new;
    if (has) {
        chlist_free(out);
        *out = s_new;
        memset(&s_new, 0, sizeof s_new);
        s_has_new = false;
        if (warn) snprintf(warn, warn_cap, "%s", s_warn);
    }
    pthread_mutex_unlock(&s_m);
    return has;
}
