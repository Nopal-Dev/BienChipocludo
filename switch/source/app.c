// BienChipocludo (Switch) - pantallas: catálogo, ver canal, señales del canal y Personalizar
#include "app.h"
#include "gfx.h"
#include "m3u.h"
#include "catalog.h"
#include "logos.h"
#include "net.h"
#include "settings.h"
#include "tv.h"
#include "updater.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <pthread.h>

#define MARGIN    40
#define HEAD_H    96
#define PILLS_Y   104
#define PILLS_H   44
#define GRID_Y    164
#define BOTTOM_H  56
#define COLS      5
#define CARD_W    224
#define CARD_H    196
#define GAP       20
#define HOLD_MS   800
#define OSD_MS    4500
#define CONFIRM_MS 10000

enum { SCR_CATALOG, SCR_WATCH, SCR_SETTINGS };

static int s_screen = SCR_CATALOG;
static bool s_dirty = true;
static bool s_quit;

/* ---------- catálogo ---------- */
static ChannelList s_ch;
static bool s_loaded;
static char **s_groups;
static int s_ngroups;
static int s_pill;                 // 0 favoritos, 1 todos, 2.. grupos; -1 resultados de búsqueda
static int s_pill_scroll_target;
static float s_pill_scroll;
static char s_query[128];
static int *s_view;
static int s_nview;
static int s_focus;
static float s_scroll, s_scroll_target;
static bool s_started_last;

/* ---------- ver canal ---------- */
static Tv *s_tv;
static int s_play;                 // índice del canal en s_ch
static int *s_play_list;           // lista en la que se cambia con ▲▼ (copia de la vista)
static int s_play_n;
static int s_src;                  // señal actual (índice en urls)
static int s_src_tries;            // cuántas señales se intentaron en esta apertura
static char s_src_msg[160];
static u64 s_src_start;
static bool s_src_confirmed;
static u64 s_osd_until;
static bool s_all_failed;
static char s_fail_reason[96];

/* ---------- panel de señales ---------- */
static bool s_panel;
static int s_panel_ch;
static int s_panel_sel;
static char s_probe_res[32][40];
static volatile int s_probe_state[32];   // 0 nada, 1 probando, 2 bien, 3 mal
static volatile bool s_probe_busy, s_probe_cancel;
static pthread_t s_probe_th;
static bool s_probe_started;

/* ---------- ajustes ---------- */
static int s_set_sel;

/* ---------- varios ---------- */
static char s_toast[160];
static u64 s_toast_until;
static u64 s_a_down;
static bool s_a_long_done;
static bool s_upd_dialog;
static bool s_upd_auto_done;
static bool s_need_relaunch;

static void toast(const char *msg) {
    snprintf(s_toast, sizeof s_toast, "%s", msg);
    s_toast_until = plat_ms() + 2600;
    s_dirty = true;
}

/* ================================================================ vista */
static bool is_fav_ch(int i) { return fav_has(s_ch.ch[i].key); }

static void build_groups(void) {
    for (int i = 0; i < s_ngroups; i++) free(s_groups[i]);
    free(s_groups);
    s_groups = NULL;
    s_ngroups = 0;
    for (int i = 0; i < s_ch.n; i++) {
        const char *g = s_ch.ch[i].group;
        bool found = false;
        for (int k = 0; k < s_ngroups; k++) if (!strcmp(s_groups[k], g)) { found = true; break; }
        if (found) continue;
        char **p = realloc(s_groups, sizeof(char *) * (s_ngroups + 1));
        if (!p) break;
        s_groups = p;
        s_groups[s_ngroups++] = strdup(g);
    }
}

static const char *pill_label(int p) {
    if (p == -1) return "Resultados";
    if (p == 0) return "Favoritos";
    if (p == 1) return "Todos";
    return s_groups[p - 2];
}
static int pill_count(void) { return 2 + s_ngroups; }

static void rebuild_view(void) {
    free(s_view);
    s_view = malloc(sizeof(int) * (s_ch.n + 1));
    s_nview = 0;
    if (!s_view) return;
    if (s_pill == 0) {
        // en el orden de los favoritos
        for (int f = 0; f < fav_count(); f++) {
            const char *k = fav_at(f);
            for (int i = 0; i < s_ch.n; i++) if (!strcmp(s_ch.ch[i].key, k)) { s_view[s_nview++] = i; break; }
        }
    } else if (s_pill == -1) {
        char q[128];
        text_normalize(s_query, q, sizeof q);
        for (int i = 0; i < s_ch.n; i++) if (strstr(s_ch.ch[i].search, q)) s_view[s_nview++] = i;
    } else {
        const char *g = s_pill >= 2 ? s_groups[s_pill - 2] : NULL;
        for (int i = 0; i < s_ch.n; i++) if (!g || !strcmp(s_ch.ch[i].group, g)) s_view[s_nview++] = i;
    }
    if (s_focus >= s_nview) s_focus = s_nview ? s_nview - 1 : 0;
    if (s_focus < 0) s_focus = 0;
    s_dirty = true;
}

static int find_channel(const char *key) {
    for (int i = 0; i < s_ch.n; i++) if (!strcmp(s_ch.ch[i].key, key)) return i;
    return -1;
}

static int grid_content_h(void) {
    int rows = (s_nview + COLS - 1) / COLS;
    return rows * (CARD_H + GAP);
}

static void ensure_focus_visible(void) {
    int row = s_focus / COLS;
    int view_h = SCREEN_H - BOTTOM_H - GRID_Y - 8;
    float top = (float)row * (CARD_H + GAP), bot = top + CARD_H;
    if (top < s_scroll_target) s_scroll_target = top;
    if (bot > s_scroll_target + view_h) s_scroll_target = bot - view_h;
    float maxs = (float)(grid_content_h() - view_h);
    if (s_scroll_target > maxs) s_scroll_target = maxs;
    if (s_scroll_target < 0) s_scroll_target = 0;
}

/* ================================================================ reproducir */
static TvOptions tv_options(void) {
    TvOptions o;
    o.hardware = g_set.hardware;
    int q = quality_height(g_set.quality);
    o.max_height = q ? q : (g_set.hardware ? 1080 : 720);
    o.ca_file = net_ca_file();
    return o;
}

static int next_enabled_source(const Channel *c, int from) {
    for (int i = from; i < c->nurls; i++) if (!source_disabled(c->urls[i])) return i;
    return -1;
}

// la primera señal que se prueba: la predeterminada si está activa, si no la primera activa
static int first_source(const Channel *c) {
    const char *pref = source_preferred(c->key);
    if (pref) for (int i = 0; i < c->nurls; i++) if (!strcmp(c->urls[i], pref) && !source_disabled(pref)) return i;
    return next_enabled_source(c, 0);
}

static void stop_tv(void) {
    if (s_tv) { tv_close(s_tv); s_tv = NULL; }
    plat_screen_awake(false);
}

static void start_source(int src) {
    stop_tv();
    const Channel *c = &s_ch.ch[s_play];
    s_src = src;
    s_src_start = plat_ms();
    s_src_confirmed = false;
    s_all_failed = false;
    if (src < 0 || src >= c->nurls || channel_only_antenna(c)) {
        s_all_failed = true;
        snprintf(s_fail_reason, sizeof s_fail_reason, channel_only_antenna(c) ? "Este canal todavía no tiene una señal en línea." :
                 "Todas sus señales están desactivadas.");
        s_dirty = true;
        return;
    }
    TvOptions o = tv_options();
    s_tv = tv_open(c->urls[src], &o);
    plat_screen_awake(true);
    s_dirty = true;
}

static void play_channel(int idx, const int *list, int n) {
    if (idx < 0 || idx >= s_ch.n) return;
    if (list != s_play_list) {
        free(s_play_list);
        s_play_list = malloc(sizeof(int) * (n > 0 ? n : 1));
        s_play_n = 0;
        if (s_play_list) { memcpy(s_play_list, list, sizeof(int) * n); s_play_n = n; }
    }
    s_play = idx;
    s_src_tries = 0;
    s_src_msg[0] = 0;
    set_last_channel(s_ch.ch[idx].key);
    s_screen = SCR_WATCH;
    s_osd_until = plat_ms() + OSD_MS;
    start_source(first_source(&s_ch.ch[idx]));
}

static void change_channel(int delta) {
    if (s_play_n <= 0) return;
    int pos = 0;
    for (int i = 0; i < s_play_n; i++) if (s_play_list[i] == s_play) { pos = i; break; }
    pos = (pos + delta + s_play_n) % s_play_n;
    play_channel(s_play_list[pos], s_play_list, s_play_n);
}

// si la señal falla, se prueba la siguiente activa (como los respaldos de la Fire TV)
static void watch_tick(void) {
    if (!s_tv || s_screen != SCR_WATCH) return;
    TvState st = tv_state(s_tv);
    const Channel *c = &s_ch.ch[s_play];
    if (st == TV_ERROR) {
        char why[96];
        snprintf(why, sizeof why, "%s", tv_error(s_tv));
        s_src_tries++;
        int next = next_enabled_source(c, s_src + 1);
        if (next < 0 && s_src_tries < c->nurls) next = next_enabled_source(c, 0);
        if (next >= 0 && next != s_src && s_src_tries < c->nurls) {
            snprintf(s_src_msg, sizeof s_src_msg, "La señal %d %s; probando la %d...", s_src + 1, why, next + 1);
            s_osd_until = plat_ms() + OSD_MS;
            start_source(next);
        } else {
            stop_tv();
            s_all_failed = true;
            snprintf(s_fail_reason, sizeof s_fail_reason, "%s", why);
        }
        s_dirty = true;
        return;
    }
    // una señal de respaldo que ya se vio 10 s se recuerda como la predeterminada
    if (!s_src_confirmed && st == TV_PLAYING && plat_ms() - s_src_start > CONFIRM_MS) {
        s_src_confirmed = true;
        const char *pref = source_preferred(c->key);
        if (s_src_tries > 0 && (!pref || strcmp(pref, c->urls[s_src]))) source_set_preferred(c->key, c->urls[s_src]);
    }
}

/* ================================================================ probar señales */
static void *probe_thread(void *arg) {
    int ch = (int)(intptr_t)arg;
    const Channel *c = &s_ch.ch[ch];
    int n = c->nurls < 32 ? c->nurls : 32;
    for (int i = 0; i < n && !s_probe_cancel; i++) {
        s_probe_state[i] = 1;
        s_dirty = true;
        char info[40] = "";
        bool ok = tv_probe(c->urls[i], net_ca_file(), 9000, info, sizeof info);
        snprintf(s_probe_res[i], sizeof s_probe_res[i], "%s", info);
        s_probe_state[i] = ok ? 2 : 3;
        s_dirty = true;
    }
    s_probe_busy = false;
    s_dirty = true;
    return NULL;
}

static void probe_stop(void) {
    if (s_probe_started) {
        s_probe_cancel = true;
        pthread_join(s_probe_th, NULL);
        s_probe_started = false;
    }
    s_probe_busy = false;
    s_probe_cancel = false;
}

static void probe_start(int ch) {
    probe_stop();
    memset((void *)s_probe_state, 0, sizeof s_probe_state);
    memset(s_probe_res, 0, sizeof s_probe_res);
    s_probe_busy = true;
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 256 * 1024);
    s_probe_started = pthread_create(&s_probe_th, &at, probe_thread, (void *)(intptr_t)ch) == 0;
    pthread_attr_destroy(&at);
    if (!s_probe_started) s_probe_busy = false;
}

static void open_panel(int ch) {
    if (ch < 0) return;
    if (s_panel_ch != ch) {
        probe_stop();
        memset((void *)s_probe_state, 0, sizeof s_probe_state);
    }
    s_panel = true;
    s_panel_ch = ch;
    s_panel_sel = (s_screen == SCR_WATCH && ch == s_play && s_src >= 0) ? s_src : 0;
    s_dirty = true;
}

/* ================================================================ init */
void app_init(void) {
    settings_load();
    net_init();
    logos_init();
    catalog_start();
    s_pill = 1;
    s_panel_ch = -1;
}

void app_exit(void) {
    probe_stop();
    stop_tv();
    logos_exit();
    settings_save();
    state_save();
    chlist_free(&s_ch);
}

bool app_wants_relaunch(void) { return s_need_relaunch; }

/* ================================================================ entrada */
static void catalog_activate(void) {
    if (!s_nview) return;
    play_channel(s_view[s_focus], s_view, s_nview);
}

static void do_search(void) {
    char q[128] = "";
    if (!plat_keyboard("Buscar por nombre, número o grupo", s_query, q, sizeof q)) return;
    if (!q[0]) { s_query[0] = 0; if (s_pill == -1) s_pill = 1; rebuild_view(); return; }
    snprintf(s_query, sizeof s_query, "%s", q);
    s_pill = -1;
    s_focus = 0;
    s_scroll = s_scroll_target = 0;
    rebuild_view();
}

static void set_pill(int p) {
    int n = pill_count();
    if (p < 0) p = n - 1;
    if (p >= n) p = 0;
    s_pill = p;
    s_focus = 0;
    s_scroll = s_scroll_target = 0;
    rebuild_view();
}

static void catalog_input(const Input *in, bool tap_a, bool long_a) {
    u32 d = in->down;
    if (!s_loaded) return;
    if (tap_a) catalog_activate();
    if (long_a && s_nview) open_panel(s_view[s_focus]);
    if (d & BTN_Y && s_nview) {
        int i = s_view[s_focus];
        fav_toggle(s_ch.ch[i].key);
        toast(is_fav_ch(i) ? "Agregado a favoritos" : "Quitado de favoritos");
        if (s_pill == 0) rebuild_view();
    }
    if (d & BTN_X) do_search();
    if (d & BTN_B && s_pill == -1) { s_query[0] = 0; set_pill(1); }
    if (d & BTN_L) set_pill(s_pill <= 0 ? pill_count() - 1 : s_pill - 1);
    if (d & BTN_R) set_pill(s_pill < 0 ? 1 : s_pill + 1);
    if (d & BTN_MINUS) { s_screen = SCR_SETTINGS; s_set_sel = 0; s_dirty = true; }
    int f = s_focus;
    if (d & BTN_LEFT && f > 0) f--;
    if (d & BTN_RIGHT && f + 1 < s_nview) f++;
    if (d & BTN_UP && f >= COLS) f -= COLS;
    if (d & BTN_DOWN) { if (f + COLS < s_nview) f += COLS; else if (f / COLS < (s_nview - 1) / COLS) f = s_nview - 1; }
    if (d & BTN_RS_DOWN) s_scroll_target += CARD_H;
    if (d & BTN_RS_UP) s_scroll_target -= CARD_H;
    if (f != s_focus) { s_focus = f; ensure_focus_visible(); s_dirty = true; }
    // toque: abrir la tarjeta o cambiar de grupo
    if (in->touch_end) {
        int tx = in->tx, ty = in->ty;
        if (ty >= GRID_Y && ty < SCREEN_H - BOTTOM_H) {
            int col = (tx - MARGIN) / (CARD_W + GAP);
            int row = (int)((ty - GRID_Y + s_scroll) / (CARD_H + GAP));
            int k = row * COLS + col;
            if (col >= 0 && col < COLS && k >= 0 && k < s_nview) {
                if (k == s_focus) catalog_activate();
                else { s_focus = k; s_dirty = true; }
            }
        }
    }
}

static void watch_input(const Input *in, bool tap_a, bool long_a) {
    u32 d = in->down;
    if (d & BTN_B) {
        stop_tv();
        s_screen = SCR_CATALOG;
        for (int i = 0; i < s_nview; i++) if (s_view[i] == s_play) { s_focus = i; ensure_focus_visible(); }
        s_scroll = s_scroll_target;
        s_dirty = true;
        return;
    }
    if (d & BTN_UP) { change_channel(-1); return; }
    if (d & BTN_DOWN) { change_channel(1); return; }
    if (tap_a || (d & (BTN_LEFT | BTN_RIGHT))) {
        if (s_all_failed && tap_a) { s_src_tries = 0; start_source(first_source(&s_ch.ch[s_play])); }
        s_osd_until = plat_ms() + OSD_MS;
        s_dirty = true;
    }
    if (long_a || (d & BTN_X)) open_panel(s_play);
    if (d & BTN_Y) {
        fav_toggle(s_ch.ch[s_play].key);
        toast(is_fav_ch(s_play) ? "Agregado a favoritos" : "Quitado de favoritos");
        s_osd_until = plat_ms() + OSD_MS;
    }
    if (d & BTN_MINUS) { stop_tv(); s_screen = SCR_SETTINGS; s_set_sel = 0; s_dirty = true; }
    if (in->touch_end) { s_osd_until = plat_ms() + OSD_MS; s_dirty = true; }
}

static void panel_input(const Input *in, bool tap_a) {
    u32 d = in->down;
    const Channel *c = &s_ch.ch[s_panel_ch];
    int n = c->nurls;
    if (d & BTN_B) { s_panel = false; s_dirty = true; return; }
    if (d & BTN_UP && s_panel_sel > 0) { s_panel_sel--; s_dirty = true; }
    if (d & BTN_DOWN && s_panel_sel + 1 < n) { s_panel_sel++; s_dirty = true; }
    const char *u = c->urls[s_panel_sel];
    if (tap_a && !channel_only_antenna(c)) {
        s_panel = false;
        if (s_screen != SCR_WATCH || s_play != s_panel_ch) {
            const int *list = s_screen == SCR_WATCH ? s_play_list : s_view;
            int ln = s_screen == SCR_WATCH ? s_play_n : s_nview;
            s_play = s_panel_ch;
            set_last_channel(c->key);
            if (list != s_play_list) {
                free(s_play_list);
                s_play_list = malloc(sizeof(int) * (ln > 0 ? ln : 1));
                s_play_n = 0;
                if (s_play_list && ln) { memcpy(s_play_list, list, sizeof(int) * ln); s_play_n = ln; }
            }
            s_screen = SCR_WATCH;
        }
        s_src_tries = c->nurls;        // la eligió la persona: no saltar a otra si falla
        s_src_msg[0] = 0;
        s_osd_until = plat_ms() + OSD_MS;
        start_source(s_panel_sel);
        return;
    }
    if (d & BTN_Y && !channel_only_antenna(c)) {
        bool off = !source_disabled(u);
        source_set_disabled(u, off);
        toast(off ? "Señal desactivada" : "Señal activada");
    }
    if (d & BTN_X && !channel_only_antenna(c)) {
        const char *pref = source_preferred(c->key);
        bool is = pref && !strcmp(pref, u);
        source_set_preferred(c->key, is ? NULL : u);
        toast(is ? "Ya no es la predeterminada" : "Señal predeterminada");
    }
    if (d & BTN_ZR && !s_probe_busy && !channel_only_antenna(c)) probe_start(s_panel_ch);
    if (fav_has(c->key)) {
        if (d & BTN_L) { fav_move(c->key, -1); toast("Subió en favoritos"); if (s_pill == 0) rebuild_view(); }
        if (d & BTN_R) { fav_move(c->key, 1); toast("Bajó en favoritos"); if (s_pill == 0) rebuild_view(); }
    }
    s_dirty = true;
}

enum { SET_MODE, SET_TONE, SET_QUALITY, SET_HW, SET_LAST, SET_EXTRA, SET_RELOAD, SET_AUTOUPD, SET_CHECK, SET_RESET, SET_COUNT };

static void settings_change(int row, int dir) {
    switch (row) {
    case SET_MODE: g_set.dark = !g_set.dark; break;
    case SET_TONE: g_set.tone = (g_set.tone + dir + TONE_COUNT) % TONE_COUNT; break;
    case SET_QUALITY: g_set.quality = (g_set.quality + dir + 4) % 4; break;
    case SET_HW: g_set.hardware = !g_set.hardware; break;
    case SET_LAST: g_set.open_last = !g_set.open_last; break;
    case SET_AUTOUPD: g_set.auto_update = !g_set.auto_update; break;
    default: return;
    }
    settings_save();
    s_dirty = true;
}

static void settings_input(const Input *in, bool tap_a) {
    u32 d = in->down;
    if (d & (BTN_B | BTN_MINUS)) { s_screen = SCR_CATALOG; s_dirty = true; return; }
    if (d & BTN_UP && s_set_sel > 0) { s_set_sel--; s_dirty = true; }
    if (d & BTN_DOWN && s_set_sel + 1 < SET_COUNT) { s_set_sel++; s_dirty = true; }
    if (d & BTN_LEFT) settings_change(s_set_sel, -1);
    if (d & BTN_RIGHT) settings_change(s_set_sel, 1);
    if (!tap_a) return;
    switch (s_set_sel) {
    case SET_EXTRA: {
        char u[512] = "";
        if (plat_keyboard("Dirección de una lista M3U (vacía para quitarla)", g_set.extra_list, u, sizeof u)) {
            snprintf(g_set.extra_list, sizeof g_set.extra_list, "%s", u);
            settings_save();
            catalog_start();
            toast(u[0] ? "Cargando la lista extra..." : "Lista extra quitada");
        }
        break;
    }
    case SET_RELOAD: catalog_start(); toast("Recargando canales..."); break;
    case SET_CHECK: updater_check(); s_upd_dialog = true; break;
    case SET_RESET: settings_reset(); settings_save(); toast("Ajustes restablecidos"); break;
    default: settings_change(s_set_sel, 1); break;
    }
    s_dirty = true;
}

static bool update_dialog_input(const Input *in) {
    if (!s_upd_dialog) return false;
    UpdInfo u = updater_info();
    u32 d = in->down;
    if (u.state == UPD_AVAILABLE) {
        if (d & BTN_A) updater_download();
        if (d & BTN_B) { s_upd_dialog = false; updater_reset(); }
    } else if (u.state == UPD_DONE) {
        if (d & BTN_A) { s_need_relaunch = true; s_quit = true; plat_relaunch(); }
        if (d & BTN_B) s_upd_dialog = false;
    } else if (u.state != UPD_DOWNLOADING && u.state != UPD_CHECKING) {
        if (d & (BTN_A | BTN_B)) { s_upd_dialog = false; updater_reset(); }
    }
    s_dirty = true;
    return true;
}

bool app_update(const Input *in) {
    u64 now = plat_ms();
    // A: toque normal al soltar; mantener 0.8 s abre las señales del canal
    bool tap_a = false, long_a = false;
    if (in->down & BTN_A) { s_a_down = now; s_a_long_done = false; }
    if (s_a_down && (in->held & BTN_A) && !s_a_long_done && now - s_a_down >= HOLD_MS) { long_a = true; s_a_long_done = true; }
    if (s_a_down && !(in->held & BTN_A)) { if (!s_a_long_done) tap_a = true; s_a_down = 0; }

    // llegó el catálogo
    char warn[256];
    if (catalog_take(&s_ch, warn, sizeof warn)) {
        // la lista cambió: lo que apuntaba a canales viejos se recalcula por nombre
        char cur[256] = "";
        if (s_screen == SCR_WATCH && s_tv) snprintf(cur, sizeof cur, "%s", last_channel());
        build_groups();
        bool first = !s_loaded;
        s_loaded = true;
        if (first) s_pill = fav_count() ? 0 : 1;
        if (s_pill >= pill_count()) s_pill = 1;
        rebuild_view();
        if (s_panel) s_panel = false;
        if (cur[0]) {
            int i = find_channel(cur);
            if (i >= 0) { s_play = i; free(s_play_list); s_play_list = NULL; s_play_n = 0;
                          s_play_list = malloc(sizeof(int) * (s_nview ? s_nview : 1));
                          if (s_play_list) { memcpy(s_play_list, s_view, sizeof(int) * s_nview); s_play_n = s_nview; } }
            else { stop_tv(); s_screen = SCR_CATALOG; }
        }
        if (warn[0]) toast(warn);
        if (first && g_set.open_last && !s_started_last && last_channel()[0]) {
            s_started_last = true;
            int i = find_channel(last_channel());
            if (i >= 0) {
                for (int k = 0; k < s_nview; k++) if (s_view[k] == i) s_focus = k;
                if (s_view[s_focus] != i) { s_pill = 1; rebuild_view(); for (int k = 0; k < s_nview; k++) if (s_view[k] == i) s_focus = k; }
                ensure_focus_visible();
                s_scroll = s_scroll_target;
                play_channel(i, s_view, s_nview);
            }
        }
        if (first && g_set.auto_update && !s_upd_auto_done) { s_upd_auto_done = true; updater_check(); }
        s_dirty = true;
    }
    // una actualización encontrada sola abre el aviso (si no se está viendo un canal)
    {
        UpdInfo u = updater_info();
        if (!s_upd_dialog && u.state == UPD_AVAILABLE && s_screen != SCR_WATCH) { s_upd_dialog = true; s_dirty = true; }
    }

    if (in->down & BTN_PLUS && !s_upd_dialog) return false;
    if (update_dialog_input(in)) return !s_quit;
    if (s_panel) panel_input(in, tap_a);
    else if (s_screen == SCR_CATALOG) catalog_input(in, tap_a, long_a);
    else if (s_screen == SCR_WATCH) watch_input(in, tap_a, long_a);
    else settings_input(in, tap_a);
    watch_tick();

    if (in->down || in->touch_end) s_dirty = true;
    if (s_toast_until && now > s_toast_until) { s_toast_until = 0; s_dirty = true; }
    if (logos_changed()) s_dirty = true;
    return !s_quit;
}

/* ================================================================ dibujo */
static void draw_background(Canvas *c, const Theme *t) {
    gfx_vgradient2(c, 0, 0, SCREEN_W, SCREEN_H / 2, t->bg[0], t->bg[1]);
    gfx_vgradient2(c, 0, SCREEN_H / 2, SCREEN_W, SCREEN_H - SCREEN_H / 2, t->bg[1], t->bg[2]);
}

static int draw_status(Canvas *c, const Theme *t, int right_x, int baseline, u32 col, u32 col2) {
    int x = right_x;
    int pct = 0;
    bool charging = false;
    if (plat_battery(&pct, &charging)) {
        int bw = 34, bh = 18, by = baseline - 15;
        x -= bw + 4;
        gfx_rrect_outline(c, x, by, bw, bh, 4, 2, col2, 255);
        gfx_rrect(c, x + bw, by + 5, 4, bh - 10, 1, col2, 255);
        int fill = (bw - 8) * (pct < 0 ? 0 : pct > 100 ? 100 : pct) / 100;
        u32 fc = charging ? 0x2FBF71 : (pct <= 15 ? 0xFF4D5E : col);
        if (fill > 0) gfx_rect(c, x + 4, by + 4, fill, bh - 8, fc, 255);
        char p[16];
        snprintf(p, sizeof p, "%d%%", pct);
        x -= text_width(18, p) + 8;
        text_draw(c, x, baseline, 18, col2, p);
    }
    int h, m;
    if (plat_clock(&h, &m)) {
        char tm[16];
        snprintf(tm, sizeof tm, "%d:%02d", h, m);
        x -= text_width(20, tm) + 20;
        text_draw(c, x, baseline, 20, col, tm);
    }
    (void)t;
    return right_x - x;
}

// "^v" y "<>" se dibujan como flechas (la fuente de la Switch no trae esos símbolos)
static int button_w(const char *b) {
    if (!strcmp(b, "^v") || !strcmp(b, "<>")) return 40;
    int bl = text_width(16, b);
    return bl < 14 ? 28 : bl + 16;
}

static void draw_button(Canvas *c, int x, int cy, const char *b, u32 bg, u32 fg) {
    int bw = button_w(b);
    gfx_rrect(c, x, cy - 14, bw, 28, 14, bg, 255);
    if (!strcmp(b, "^v")) {
        float up[] = {x + 13.0f, cy + 4.0f, x + 19.0f, cy - 6.0f, x + 25.0f - 6.0f + 6.0f, cy + 4.0f};
        float dn[] = {x + 21.0f, cy - 4.0f, x + 33.0f, cy - 4.0f, x + 27.0f, cy + 6.0f};
        up[4] = x + 25.0f;
        gfx_polygon(c, up, 3, fg, 255);
        gfx_polygon(c, dn, 3, fg, 255);
    } else if (!strcmp(b, "<>")) {
        float l[] = {x + 9.0f, (float)cy, x + 18.0f, cy - 6.0f, x + 18.0f, cy + 6.0f};
        float r[] = {x + 31.0f, (float)cy, x + 22.0f, cy - 6.0f, x + 22.0f, cy + 6.0f};
        gfx_polygon(c, l, 3, fg, 255);
        gfx_polygon(c, r, 3, fg, 255);
    } else text_draw_center(c, x + bw / 2, cy + 6, 16, fg, b);
}

static void draw_hints(Canvas *c, const Theme *t, const char **btns, const char **labels, int n, u32 col) {
    int x = SCREEN_W - MARGIN;
    int cy = SCREEN_H - BOTTOM_H / 2;
    for (int i = n - 1; i >= 0; i--) {
        int lw = text_width(18, labels[i]);
        x -= lw;
        text_draw(c, x, cy + 6, 18, col, labels[i]);
        int bw = button_w(btns[i]);
        x -= bw + 8;
        draw_button(c, x, cy, btns[i], t->accent, 0xFFFFFF);
        x -= 26;
    }
}

static void draw_spinner(Canvas *c, int cx, int cy, int r, u32 col) {
    u64 t = plat_ms() / 90;
    for (int i = 0; i < 8; i++) {
        float a = i * 0.785398f;
        int alpha = 60 + (int)(((i + 8 - (int)(t % 8)) % 8) * 195 / 7);
        gfx_circle(c, cx + (int)(cosf(a) * r), cy + (int)(sinf(a) * r), r / 4 + 1, col, alpha);
    }
}

// TV de dibujito para el título
static void draw_tv_icon(Canvas *c, int x, int y, int s, u32 col, u32 screen) {
    gfx_rrect(c, x, y + s / 5, s, s * 3 / 4, s / 6, col, 255);
    gfx_rrect(c, x + s / 10, y + s / 5 + s / 10, s - s / 5, s * 3 / 4 - s / 5, s / 10, screen, 255);
    float l[] = {x + s * 0.35f, y + s * 0.22f, x + s * 0.2f, y + 0.0f, x + s * 0.25f, y + 0.0f, x + s * 0.42f, y + s * 0.22f};
    float r[] = {x + s * 0.58f, y + s * 0.22f, x + s * 0.75f, y + 0.0f, x + s * 0.8f, y + 0.0f, x + s * 0.65f, y + s * 0.22f};
    gfx_polygon(c, l, 4, col, 255);
    gfx_polygon(c, r, 4, col, 255);
}

static void draw_logo_or_initials(Canvas *c, const Theme *t, const Channel *ch, int x, int y, int w, int h, u32 zone) {
    const Image *lg = logo_get(ch->logo);
    if (lg) {
        gfx_image_alpha(c, lg, x + (w - lg->w) / 2, y + (h - lg->h) / 2, 255);
        return;
    }
    // sin logo: iniciales en un círculo del color del tono
    char ini[8] = "";
    int k = 0;
    for (const char *p = ch->name; *p && k < 2; p++) {
        if ((p == ch->name || p[-1] == ' ') && ((*p >= 'A' && *p <= 'Z') || (*p >= 'a' && *p <= 'z') || (*p >= '0' && *p <= '9')))
            ini[k++] = (*p >= 'a' && *p <= 'z') ? (char)(*p - 32) : *p;
    }
    ini[k] = 0;
    if (!k) snprintf(ini, sizeof ini, "TV");
    int r = h * 2 / 5;
    gfx_circle(c, x + w / 2, y + h / 2, r, t->accent, 255);
    text_draw_center(c, x + w / 2, y + h / 2 + r / 3 + 2, r, 0xFFFFFF, ini);
    (void)zone;
}

static void draw_card(Canvas *c, const Theme *t, int idx, int x, int y, bool focus) {
    const Channel *ch = &s_ch.ch[idx];
    if (focus) {
        gfx_rrect(c, x - 6, y - 6, CARD_W + 12, CARD_H + 12, 24, t->accent, 255);
        gfx_rrect(c, x - 2, y - 2, CARD_W + 4, CARD_H + 4, 20, t->surface, 255);
    } else {
        gfx_rrect(c, x + 2, y + 4, CARD_W, CARD_H, 20, 0x000000, t->dark ? 60 : 18);   // sombra
        gfx_rrect(c, x, y, CARD_W, CARD_H, 20, t->surface, 255);
    }
    int zx = x + 12, zy = y + 12, zw = CARD_W - 24, zh = 116;
    gfx_rrect(c, zx, zy, zw, zh, 14, t->logo_zone, 255);
    draw_logo_or_initials(c, t, ch, zx + 4, zy + 4, zw - 8, zh - 8, t->logo_zone);
    if (fav_has(ch->key)) gfx_star(c, (float)(zx + zw - 18), (float)(zy + 18), 12, 0xFFC43D, 255);
    if (channel_only_antenna(ch)) {
        gfx_rrect(c, zx + 8, zy + zh - 30, 78, 22, 11, 0x000000, 120);
        text_draw(c, zx + 16, zy + zh - 13, 15, 0xFFFFFF, "Antena");
    }
    text_draw_fit(c, x + 14, y + 156, 20, t->text, ch->name, CARD_W - 28);
    char sub[160];
    snprintf(sub, sizeof sub, "%s · %s", ch->num, ch->group);
    text_draw_fit(c, x + 14, y + 182, 16, t->text2, sub, CARD_W - 28);
}

static void render_catalog(Canvas *c, const Theme *t) {
    draw_background(c, t);
    // encabezado
    draw_tv_icon(c, MARGIN, 26, 46, t->accent, t->surface);
    int x = MARGIN + 60;
    text_draw(c, x, 62, 34, t->title, "BienChipocludo");
    char cnt[64];
    if (s_loaded) snprintf(cnt, sizeof cnt, "%d canales", s_ch.n);
    else snprintf(cnt, sizeof cnt, "Cargando canales...");
    text_draw(c, x + text_width(34, "BienChipocludo") + 16, 60, 18, t->text2, cnt);
    int sw = draw_status(c, t, SCREEN_W - MARGIN, 58, t->text, t->text2);
    // buscador
    int bw = 300, bx = SCREEN_W - MARGIN - sw - 24 - bw;
    gfx_rrect(c, bx, 30, bw, 44, 22, t->surface, 255);
    gfx_rrect_outline(c, bx, 30, bw, 44, 22, 2, t->border, 255);
    gfx_circle(c, bx + 26, 50, 8, t->text2, 255);
    gfx_circle(c, bx + 26, 50, 5, t->surface, 255);
    gfx_rect(c, bx + 31, 55, 6, 3, t->text2, 255);
    text_draw_fit(c, bx + 46, 59, 18, s_query[0] ? t->text : t->text2, s_query[0] ? s_query : "Buscar canal", bw - 96);
    draw_button(c, bx + bw - 40, 52, "X", t->accent, 0xFFFFFF);

    // grupos
    int px = MARGIN - (int)s_pill_scroll;
    int first = s_pill == -1 ? -1 : 0;
    int focus_x = 0, focus_w = 0;
    for (int p = first; p < pill_count(); p++) {
        const char *lb = pill_label(p);
        int lw = text_width(18, lb) + (p == 0 ? 52 : 36);
        bool sel = p == s_pill;
        if (px + lw > 0 && px < SCREEN_W) {
            gfx_rrect(c, px, PILLS_Y, lw, PILLS_H - 6, 19, sel ? t->accent : t->surface, 255);
            int tx = px + 18;
            if (p == 0) { gfx_star(c, (float)(px + 24), (float)(PILLS_Y + 19), 9, sel ? 0xFFFFFF : 0xFFC43D, 255); tx = px + 40; }
            text_draw(c, tx, PILLS_Y + 26, 18, sel ? 0xFFFFFF : t->text, lb);
        }
        if (sel) { focus_x = px + (int)s_pill_scroll; focus_w = lw; }
        px += lw + 10;
    }
    // que el grupo elegido quede a la vista
    if (focus_x - s_pill_scroll_target < MARGIN) s_pill_scroll_target = focus_x - MARGIN;
    if (focus_x + focus_w - s_pill_scroll_target > SCREEN_W - MARGIN) s_pill_scroll_target = focus_x + focus_w - (SCREEN_W - MARGIN);
    if (s_pill_scroll_target < 0) s_pill_scroll_target = 0;

    // rejilla
    gfx_set_clip(c, 0, GRID_Y - 12, SCREEN_W, SCREEN_H - BOTTOM_H - GRID_Y + 12);
    if (!s_loaded) {
        draw_spinner(c, SCREEN_W / 2, 380, 26, t->accent);
        text_draw_center(c, SCREEN_W / 2, 450, 22, t->text, "Cargando canales...");
    } else if (!s_nview) {
        const char *msg = s_pill == 0 ? "Aún no tienes favoritos" : s_pill == -1 ? "No se encontró ningún canal" : "No hay canales";
        const char *sub = s_pill == 0 ? "Presiona Y sobre un canal para agregarlo aquí." :
                          s_pill == -1 ? "Prueba con otro nombre, un número (2.1) o un grupo." : "";
        gfx_star(c, SCREEN_W / 2.0f, 350, 34, s_pill == 0 ? 0xFFC43D : t->border, 255);
        text_draw_center(c, SCREEN_W / 2, 430, 26, t->text, msg);
        text_draw_center(c, SCREEN_W / 2, 466, 19, t->text2, sub);
    } else {
        int row0 = (int)(s_scroll / (CARD_H + GAP));
        int rows_vis = (SCREEN_H - GRID_Y) / (CARD_H + GAP) + 2;
        for (int r = row0; r < row0 + rows_vis; r++) {
            for (int col = 0; col < COLS; col++) {
                int k = r * COLS + col;
                if (k >= s_nview) break;
                int cx = MARGIN + col * (CARD_W + GAP);
                int cy = GRID_Y + r * (CARD_H + GAP) - (int)s_scroll;
                draw_card(c, t, s_view[k], cx, cy, k == s_focus);
            }
        }
        // barra de desplazamiento
        int view_h = SCREEN_H - BOTTOM_H - GRID_Y - 8;
        int ch_h = grid_content_h();
        if (ch_h > view_h) {
            int bh = view_h * view_h / ch_h;
            if (bh < 30) bh = 30;
            int by = GRID_Y + (int)((view_h - bh) * (s_scroll / (ch_h - view_h)));
            gfx_rrect(c, SCREEN_W - 16, by, 6, bh, 3, t->accent, 160);
        }
    }
    gfx_reset_clip(c);

    // barra de abajo
    gfx_rect(c, 0, SCREEN_H - BOTTOM_H, SCREEN_W, BOTTOM_H, t->panel, t->dark ? 235 : 215);
    if (s_loaded && s_nview) {
        const Channel *ch = &s_ch.ch[s_view[s_focus]];
        int alts = ch->nurls;
        char info[96];
        snprintf(info, sizeof info, alts > 1 ? "%d señales" : alts == 1 && !channel_only_antenna(ch) ? "1 señal" : "Sin señal en línea", alts);
        text_draw(c, MARGIN, SCREEN_H - BOTTOM_H / 2 + 6, 17, t->text2, info);
    }
    const char *b[] = {"A", "Mant. A", "Y", "L/R", "-", "+"};
    const char *l[] = {"Ver", "Señales", "Favorito", "Grupo", "Ajustes", "Salir"};
    draw_hints(c, t, b, l, 6, t->text);
}

static void render_watch(Canvas *c, const Theme *t) {
    gfx_clear(c, 0x000000);
    const Channel *ch = &s_ch.ch[s_play];
    const u32 *px = NULL;
    int w = 0, h = 0, stride = 0;
    if (s_tv) tv_frame(s_tv, &px, &w, &h, &stride);   // da el cuadro actual aunque no haya cambiado
    if (px && !s_all_failed) gfx_blit(c, px, w, h, stride, (SCREEN_W - w) / 2, (SCREEN_H - h) / 2);
    TvState st = s_tv ? tv_state(s_tv) : TV_ERROR;
    u64 now = plat_ms();
    bool osd = now < s_osd_until || st == TV_CONNECTING || s_all_failed;

    if (s_all_failed) {
        int pw = 720, ph = 250, pxx = (SCREEN_W - pw) / 2, py = (SCREEN_H - ph) / 2 - 30;
        gfx_rrect(c, pxx, py, pw, ph, 24, t->panel, 240);
        char title[200];
        snprintf(title, sizeof title, "No se pudo abrir %s", ch->name);
        text_draw_center(c, SCREEN_W / 2, py + 64, 26, t->text, title);
        text_draw_center(c, SCREEN_W / 2, py + 104, 19, t->text2, s_fail_reason);
        text_draw_center(c, SCREEN_W / 2, py + 150, 18, t->text2, "Las señales comunitarias a veces cambian o dejan de funcionar.");
        text_draw_center(c, SCREEN_W / 2, py + 204, 18, t->text, "A: reintentar   ·   Mantén A: ver sus señales   ·   Arriba/abajo: otro canal");
    } else if (st == TV_CONNECTING) {
        draw_spinner(c, SCREEN_W / 2, SCREEN_H / 2 - 30, 26, t->accent);
        char msg[200];
        snprintf(msg, sizeof msg, "Conectando con %s...", ch->name);
        text_draw_center(c, SCREEN_W / 2, SCREEN_H / 2 + 40, 22, 0xFFFFFF, msg);
    } else if (st == TV_BUFFERING) {
        draw_spinner(c, SCREEN_W - 70, 70, 16, 0xFFFFFF);
    }

    if (osd) {
        // tarjeta del canal abajo
        int ph = 132, py = SCREEN_H - ph - 24, pw = SCREEN_W - 2 * MARGIN;
        gfx_rrect(c, MARGIN, py, pw, ph, 24, t->panel, 230);
        gfx_rrect(c, MARGIN + 16, py + 16, 180, 100, 14, t->logo_zone, 255);
        const Image *lg = logo_get(ch->logo);
        if (lg) {
            // el logo de la caché es de 196x104 como mucho: se centra en la zona
            int lw = lg->w > 172 ? 172 : lg->w, lh = lg->h > 92 ? 92 : lg->h;
            gfx_set_clip(c, MARGIN + 20, py + 20, 172, 92);
            gfx_image_alpha(c, lg, MARGIN + 16 + (180 - lg->w) / 2, py + 16 + (100 - lg->h) / 2, 255);
            gfx_reset_clip(c);
            (void)lw; (void)lh;
        } else draw_logo_or_initials(c, t, ch, MARGIN + 16, py + 16, 180, 100, t->logo_zone);
        int tx = MARGIN + 216;
        char title[200];
        snprintf(title, sizeof title, "%s  %s", ch->num, ch->name);
        text_draw_fit(c, tx, py + 48, 28, t->text, title, pw - 560);
        if (fav_has(ch->key)) gfx_star(c, (float)(tx + text_width(28, title) + 22), (float)(py + 38), 12, 0xFFC43D, 255);
        char line2[200];
        int enabled = 0;
        for (int i = 0; i < ch->nurls; i++) if (!source_disabled(ch->urls[i])) enabled++;
        if (s_src >= 0) snprintf(line2, sizeof line2, "%s · Señal %d de %d", ch->group, s_src + 1, ch->nurls);
        else snprintf(line2, sizeof line2, "%s", ch->group);
        text_draw_fit(c, tx, py + 80, 19, t->text2, line2, pw - 560);
        if (s_src_msg[0]) text_draw_fit(c, tx, py + 110, 17, t->accent, s_src_msg, pw - 560);
        else if (s_tv && st != TV_CONNECTING) {
            TvInfo inf = tv_info(s_tv);
            char tech[160];
            snprintf(tech, sizeof tech, "%dx%d %s · %s%s", inf.width, inf.height, inf.codec,
                     inf.hw ? "chip de video" : "procesador", inf.audio ? "" : " · sin audio");
            text_draw_fit(c, tx, py + 110, 17, t->text2, tech, pw - 560);
        }
        draw_status(c, t, SCREEN_W - MARGIN - 24, py + 48, t->text, t->text2);
        // controles
        const char *hb[] = {"^v", "Y", "Mant. A", "B"};
        const char *hl[] = {"Canal", "Favorito", "Señales", "Catálogo"};
        int hx = SCREEN_W - MARGIN - 24, hy = py + 100;
        for (int i = 3; i >= 0; i--) {
            hx -= text_width(17, hl[i]);
            text_draw(c, hx, hy + 6, 17, t->text, hl[i]);
            int bw = button_w(hb[i]);
            hx -= bw + 8;
            draw_button(c, hx, hy, hb[i], t->accent, 0xFFFFFF);
            hx -= 22;
        }
        (void)enabled;
    }
}

static const char *set_label(int row) {
    static const char *l[] = {"Modo", "Tono", "Calidad máxima", "Decodificar con", "Abrir en el último canal", "Lista M3U extra",
                              "Recargar canales", "Buscar actualizaciones al abrir", "Buscar actualización ahora", "Restablecer ajustes"};
    return l[row];
}

static void set_value(int row, char *out, size_t cap) {
    static const char *q[] = {"Automática", "1080p", "720p", "480p"};
    switch (row) {
    case SET_MODE: snprintf(out, cap, "%s", g_set.dark ? "Oscuro" : "Claro"); break;
    case SET_TONE: snprintf(out, cap, "%s", k_tones[g_set.tone].name); break;
    case SET_QUALITY: snprintf(out, cap, "%s", q[g_set.quality]); break;
    case SET_HW: snprintf(out, cap, "%s", g_set.hardware ? "Chip de video (recomendado)" : "Procesador"); break;
    case SET_LAST: snprintf(out, cap, "%s", g_set.open_last ? "Sí" : "No"); break;
    case SET_EXTRA: snprintf(out, cap, "%s", g_set.extra_list[0] ? g_set.extra_list : "Ninguna"); break;
    case SET_AUTOUPD: snprintf(out, cap, "%s", g_set.auto_update ? "Sí" : "No"); break;
    default: out[0] = 0; break;
    }
}

static void render_settings(Canvas *c, const Theme *t) {
    draw_background(c, t);
    draw_tv_icon(c, MARGIN, 26, 46, t->accent, t->surface);
    text_draw(c, MARGIN + 60, 62, 34, t->title, "Personalizar y ajustes");
    draw_status(c, t, SCREEN_W - MARGIN, 58, t->text, t->text2);
    int y = 110, rh = 48;
    gfx_rrect(c, MARGIN, y - 10, SCREEN_W - 2 * MARGIN, SET_COUNT * rh + 20, 24, t->surface, 255);
    for (int r = 0; r < SET_COUNT; r++) {
        int ry = y + r * rh;
        bool sel = r == s_set_sel;
        if (sel) gfx_rrect(c, MARGIN + 10, ry, SCREEN_W - 2 * MARGIN - 20, rh - 4, 16, t->badge, 255);
        if (sel) gfx_rrect(c, MARGIN + 10, ry + 8, 6, rh - 20, 3, t->accent, 255);
        text_draw(c, MARGIN + 32, ry + 30, 20, t->text, set_label(r));
        char v[600];
        set_value(r, v, sizeof v);
        int vx = SCREEN_W - MARGIN - 32;
        if (r == SET_TONE) {
            // muestras de los 6 tonos
            for (int k = TONE_COUNT - 1; k >= 0; k--) {
                vx -= 30;
                gfx_circle(c, vx + 11, ry + 22, k == g_set.tone ? 12 : 9, k_tones[k].accent, 255);
                if (k == g_set.tone) gfx_rrect_outline(c, vx - 4, ry + 7, 30, 30, 15, 2, t->text, 255);
            }
            vx -= 16;
        }
        if (v[0]) {
            int maxw = 520;
            int w = text_width(19, v);
            if (w > maxw) w = maxw;
            text_draw_fit(c, vx - w, ry + 30, 19, sel ? t->accent : t->text2, v, maxw);
            if (sel && r != SET_EXTRA && r != SET_TONE) {
                gfx_triangle_right(c, vx + 8, ry + 15, 14, t->accent, 255);
            }
        }
    }
    char about[160];
    snprintf(about, sizeof about, "BienChipocludo %s para Nintendo Switch · software libre (GPL-3.0) · Nopal-Dev", APP_VERSION);
    text_draw(c, MARGIN, SCREEN_H - BOTTOM_H - 14, 16, t->text2, about);
    gfx_rect(c, 0, SCREEN_H - BOTTOM_H, SCREEN_W, BOTTOM_H, t->panel, t->dark ? 235 : 215);
    const char *b[] = {"^v", "<>", "A", "B"};
    const char *l[] = {"Elegir", "Cambiar", "Aceptar", "Regresar"};
    draw_hints(c, t, b, l, 4, t->text);
}

static void render_panel(Canvas *c, const Theme *t) {
    const Channel *ch = &s_ch.ch[s_panel_ch];
    gfx_rect(c, 0, 0, SCREEN_W, SCREEN_H, 0x000000, 140);
    int pw = 900, ph = 560, px = (SCREEN_W - pw) / 2, py = (SCREEN_H - ph) / 2;
    gfx_rrect(c, px, py, pw, ph, 26, t->surface, 255);
    gfx_rrect(c, px + 24, py + 24, 150, 80, 14, t->logo_zone, 255);
    const Image *lg = logo_get(ch->logo);
    if (lg) {
        gfx_set_clip(c, px + 28, py + 28, 142, 72);
        gfx_image_alpha(c, lg, px + 24 + (150 - lg->w) / 2, py + 24 + (80 - lg->h) / 2, 255);
        gfx_reset_clip(c);
    } else draw_logo_or_initials(c, t, ch, px + 24, py + 24, 150, 80, t->logo_zone);
    char title[200];
    snprintf(title, sizeof title, "%s  %s", ch->num, ch->name);
    text_draw_fit(c, px + 196, py + 60, 26, t->text, title, pw - 230);
    char sub[160];
    if (fav_has(ch->key)) snprintf(sub, sizeof sub, "%s · Favorito %d de %d", ch->group, fav_index(ch->key) + 1, fav_count());
    else snprintf(sub, sizeof sub, "%s", ch->group);
    text_draw_fit(c, px + 196, py + 92, 18, t->text2, sub, pw - 230);

    int ly = py + 128, rh = 50;
    int maxrows = 6;
    int first = s_panel_sel >= maxrows ? s_panel_sel - maxrows + 1 : 0;
    if (channel_only_antenna(ch)) {
        text_draw(c, px + 32, ly + 36, 20, t->text, "Este canal solo se ve por antena y todavía no tiene una señal en línea.");
    }
    const char *pref = source_preferred(ch->key);
    for (int i = first; i < ch->nurls && i < first + maxrows && !channel_only_antenna(ch); i++) {
        int ry = ly + (i - first) * rh;
        bool sel = i == s_panel_sel;
        bool off = source_disabled(ch->urls[i]);
        bool is_pref = pref && !strcmp(pref, ch->urls[i]);
        bool playing = s_screen == SCR_WATCH && s_play == s_panel_ch && s_src == i && s_tv;
        if (sel) gfx_rrect(c, px + 16, ry, pw - 32, rh - 6, 14, t->badge, 255);
        char lab[32];
        snprintf(lab, sizeof lab, "Señal %d", i + 1);
        text_draw(c, px + 32, ry + 30, 20, off ? t->text2 : t->text, lab);
        // el servidor, para reconocerla
        char host[200] = "";
        const char *u = ch->urls[i];
        const char *h = strstr(u, "://");
        h = h ? h + 3 : u;
        size_t hl = strcspn(h, "/:?");
        if (hl >= sizeof host) hl = sizeof host - 1;
        memcpy(host, h, hl);
        host[hl] = 0;
        text_draw_fit(c, px + 140, ry + 30, 17, t->text2, host, 330);
        int bx = px + pw - 32;
        char tag[64] = "";
        int st = i < 32 ? s_probe_state[i] : 0;
        if (st == 1) snprintf(tag, sizeof tag, "probando...");
        else if (st >= 2) snprintf(tag, sizeof tag, "%s", s_probe_res[i]);
        if (tag[0]) {
            int tw = text_width(16, tag) + 20;
            bx -= tw;
            gfx_rrect(c, bx, ry + 10, tw, 26, 13, st == 2 ? 0x2FBF71 : st == 3 ? 0xFF4D5E : t->border, 255);
            text_draw(c, bx + 10, ry + 29, 16, 0xFFFFFF, tag);
            bx -= 8;
        }
        const char *flags[3];
        int nf = 0;
        if (playing) flags[nf++] = "viendo";
        if (is_pref) flags[nf++] = "predeterminada";
        if (off) flags[nf++] = "desactivada";
        for (int f = 0; f < nf; f++) {
            int tw = text_width(16, flags[f]) + 20;
            bx -= tw;
            gfx_rrect(c, bx, ry + 10, tw, 26, 13, f == 0 && playing ? t->accent : t->badge, 255);
            text_draw(c, bx + 10, ry + 29, 16, f == 0 && playing ? 0xFFFFFF : t->text, flags[f]);
            bx -= 8;
        }
    }
    if (ch->nurls > maxrows) {
        char more[64];
        snprintf(more, sizeof more, "%d de %d", s_panel_sel + 1, ch->nurls);
        text_draw(c, px + 32, py + ph - 92, 16, t->text2, more);
    }
    const char *b[] = {"A", "Y", "X", "ZR", "L/R", "B"};
    const char *l[] = {"Ver esta", "Activar/desactivar", "Predeterminada", s_probe_busy ? "Probando..." : "Probar todas",
                       "Mover favorito", "Cerrar"};
    int n = fav_has(ch->key) ? 6 : 5;
    if (n == 5) { b[4] = "B"; l[4] = "Cerrar"; }
    int hx = px + pw - 28, hy = py + ph - 38;
    for (int i = n - 1; i >= 0; i--) {
        hx -= text_width(17, l[i]);
        text_draw(c, hx, hy + 6, 17, t->text, l[i]);
        int bw = button_w(b[i]);
        hx -= bw + 8;
        draw_button(c, hx, hy, b[i], t->accent, 0xFFFFFF);
        hx -= 20;
    }
}

static void render_update_dialog(Canvas *c, const Theme *t) {
    UpdInfo u = updater_info();
    gfx_rect(c, 0, 0, SCREEN_W, SCREEN_H, 0x000000, 140);
    int pw = 640, ph = 300, px = (SCREEN_W - pw) / 2, py = (SCREEN_H - ph) / 2;
    gfx_rrect(c, px, py, pw, ph, 24, t->surface, 255);
    char line[200];
    const char *title = "Actualizaciones", *body = "", *btn = "OK";
    switch (u.state) {
    case UPD_CHECKING: case UPD_IDLE: body = "Buscando una versión nueva..."; btn = NULL; break;
    case UPD_UP_TO_DATE: body = "Ya tienes la versión más nueva."; break;
    case UPD_AVAILABLE:
        title = "¡Hay una versión nueva!";
        snprintf(line, sizeof line, "BienChipocludo %s está lista para instalarse. Tienes la %s.", u.latest, APP_VERSION);
        body = line;
        btn = "Actualizar";
        break;
    case UPD_DOWNLOADING:
        title = "Descargando...";
        if (u.total) snprintf(line, sizeof line, "%llu de %llu KB", (unsigned long long)(u.done / 1024), (unsigned long long)(u.total / 1024));
        else snprintf(line, sizeof line, "%llu KB", (unsigned long long)(u.done / 1024));
        body = line;
        btn = NULL;
        break;
    case UPD_DONE: title = "Listo"; body = "Presiona A para reiniciar BienChipocludo."; btn = "Reiniciar"; break;
    case UPD_ERROR:
        snprintf(line, sizeof line, "No se pudo revisar: %s", !strcmp(u.error, "offline") ? "sin conexión a internet" : u.error);
        body = line;
        break;
    }
    text_draw(c, px + 32, py + 60, 28, t->text, title);
    text_draw_fit(c, px + 32, py + 104, 19, t->text2, body, pw - 64);
    if (u.state == UPD_AVAILABLE && u.notes[0]) {
        char notes[512];
        snprintf(notes, sizeof notes, "%s", u.notes);
        int ny = py + 140;
        char *save = NULL;
        for (char *ln = strtok_r(notes, "\n", &save); ln && ny < py + ph - 70; ln = strtok_r(NULL, "\n", &save)) {
            if (ln[0] == '#') continue;
            text_draw_fit(c, px + 32, ny, 16, t->text2, ln, pw - 64);
            ny += 24;
        }
    }
    if (u.state == UPD_DOWNLOADING && u.total) {
        gfx_rrect(c, px + 32, py + 150, pw - 64, 14, 7, t->badge, 255);
        gfx_rrect(c, px + 32, py + 150, (int)((pw - 64) * (double)u.done / u.total), 14, 7, t->accent, 255);
    }
    if (u.state == UPD_CHECKING || u.state == UPD_DOWNLOADING) draw_spinner(c, px + pw - 60, py + 54, 14, t->accent);
    if (btn) {
        int bw = 200, bx = px + pw - 32 - bw, by = py + ph - 76;
        gfx_rrect(c, bx, by, bw, 48, 24, t->accent, 255);
        text_draw_center(c, bx + bw / 2, by + 31, 19, 0xFFFFFF, btn);
        if (u.state == UPD_AVAILABLE || u.state == UPD_DONE) {
            gfx_rrect(c, bx - 16 - bw, by, bw, 48, 24, t->badge, 255);
            text_draw_center(c, bx - 16 - bw / 2, by + 31, 19, t->text, "Después");
        }
    }
}

bool app_render(Canvas *c, bool force) {
    // animaciones suaves del desplazamiento
    bool anim = false;
    if (fabsf(s_scroll - s_scroll_target) > 0.5f) { s_scroll += (s_scroll_target - s_scroll) * 0.3f; anim = true; }
    else s_scroll = s_scroll_target;
    if (fabsf(s_pill_scroll - s_pill_scroll_target) > 0.5f) { s_pill_scroll += (s_pill_scroll_target - s_pill_scroll) * 0.3f; anim = true; }
    else s_pill_scroll = s_pill_scroll_target;
    bool spinning = !s_loaded || (s_screen == SCR_WATCH && s_tv && tv_state(s_tv) != TV_PLAYING) || s_probe_busy ||
                    (s_upd_dialog && (updater_info().state == UPD_CHECKING || updater_info().state == UPD_DOWNLOADING));
    bool video = false;
    if (s_screen == SCR_WATCH && s_tv) {
        // ¿hay cuadro nuevo? (se pide aquí y se vuelve a dibujar todo)
        const u32 *px;
        int w, h, st;
        video = tv_frame(s_tv, &px, &w, &h, &st);
    }
    static u64 osd_last;
    u64 now = plat_ms();
    bool osd_edge = s_screen == SCR_WATCH && osd_last && now >= osd_last && osd_last + 60 > now;
    if (s_screen == SCR_WATCH && now < s_osd_until) osd_last = s_osd_until;
    static int last_min = -1;
    int hh, mm;
    if (plat_clock(&hh, &mm) && mm != last_min) { last_min = mm; s_dirty = true; }
    if (!force && !s_dirty && !anim && !spinning && !video && !osd_edge && !(s_screen == SCR_WATCH && now < s_osd_until + 100)) return false;
    s_dirty = false;
    Theme t = theme_current();
    if (s_screen == SCR_CATALOG) render_catalog(c, &t);
    else if (s_screen == SCR_WATCH) render_watch(c, &t);
    else render_settings(c, &t);
    if (s_panel) render_panel(c, &t);
    if (s_upd_dialog) render_update_dialog(c, &t);
    if (s_toast_until) {
        int w = text_width(19, s_toast) + 48;
        int x = (SCREEN_W - w) / 2, y = SCREEN_H - BOTTOM_H - 70;
        gfx_rrect(c, x, y, w, 46, 23, t.dark ? 0x3A3350 : t.primary, 240);
        text_draw_center(c, SCREEN_W / 2, y + 30, 19, 0xFFFFFF, s_toast);
    }
    return true;
}
