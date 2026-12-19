// BienChipocludo (Switch) - ajustes y datos guardados en sdmc:/config/BienChipocludo
#include "settings.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// mismos tonos que la app de Fire TV (Tema.kt)
const Tone k_tones[TONE_COUNT] = {
    {"chicle", "Chicle", 0xFF5FA2, 0x6A3FB5, {0xFFE1F0, 0xEDE3FF, 0xDDF3FF}, {0x2A1530, 0x1E1838, 0x121A2E}},
    {"uva", "Uva", 0x9B5CFF, 0x4E2F8C, {0xEFE6FF, 0xE3E8FF, 0xF6E6FF}, {0x1F1436, 0x17142E, 0x100E22}},
    {"menta", "Menta", 0x16B88A, 0x1F6553, {0xDCFAEE, 0xE3F6FF, 0xF0FFE6}, {0x0F2620, 0x0F2226, 0x0B1919}},
    {"mandarina", "Mandarina", 0xFF8A3D, 0x94461A, {0xFFEAD6, 0xFFF4D4, 0xFFE2E2}, {0x2B1B10, 0x261712, 0x1A1210}},
    {"cielo", "Cielo", 0x3D9BFF, 0x21508F, {0xDDEFFF, 0xE6E8FF, 0xDEFBFF}, {0x0F1A2E, 0x101C33, 0x0B1322}},
    {"fresa", "Fresa", 0xFF4D6D, 0x8C1E3A, {0xFFE0E6, 0xFFEFE0, 0xFFE6F4}, {0x2B1017, 0x24111C, 0x180B10}},
};

Settings g_set;

static u32 mix(u32 a, u32 b, int t) {   // t/255 de b sobre a
    u32 r = (((a >> 16) & 255) * (255 - t) + ((b >> 16) & 255) * t) / 255;
    u32 g = (((a >> 8) & 255) * (255 - t) + ((b >> 8) & 255) * t) / 255;
    u32 bl = ((a & 255) * (255 - t) + (b & 255) * t) / 255;
    return (r << 16) | (g << 8) | bl;
}

Theme theme_current(void) {
    const Tone *t = &k_tones[g_set.tone >= 0 && g_set.tone < TONE_COUNT ? g_set.tone : 0];
    Theme th;
    th.dark = g_set.dark;
    th.accent = t->accent;
    th.primary = t->primary;
    for (int i = 0; i < 3; i++) th.bg[i] = g_set.dark ? t->bg_dark[i] : t->bg_light[i];
    if (g_set.dark) {
        th.text = 0xF4F0FF;
        th.text2 = mix(th.bg[1], 0xFFFFFF, 0xB3);
        th.title = t->accent;
        th.surface = 0x2A2538;
        th.border = mix(0x2A2538, 0xFFFFFF, 0x33);
        th.panel = 0x1E1A2B;
        th.badge = mix(0x2A2538, 0xFFFFFF, 0x33);
        th.logo_zone = 0x36304A;
    } else {
        th.text = t->primary;
        th.text2 = mix(0xFFFFFF, t->primary, 0xA6);
        th.title = t->primary;
        th.surface = 0xFFFFFF;
        th.border = mix(0xFFFFFF, t->primary, 0x26);
        th.panel = 0xFFFFFF;
        th.badge = mix(0xFFFFFF, t->accent, 0x22);
        th.logo_zone = mix(0xFFFFFF, t->accent, 0x14);
    }
    th.on_accent = 0xFFFFFF;
    return th;
}

int quality_height(int q) { return q == 1 ? 1080 : q == 2 ? 720 : q == 3 ? 480 : 0; }

static void path(char *out, size_t cap, const char *name) { snprintf(out, cap, "%s/%s", plat_config_dir(), name); }

void settings_reset(void) {
    memset(&g_set, 0, sizeof g_set);
    g_set.dark = false;
    g_set.tone = 0;
    g_set.quality = 0;
    g_set.hardware = true;
    g_set.open_last = true;
    g_set.auto_update = true;
}

/* ---------- favoritos y demás ---------- */
typedef struct { char **v; int n; } StrList;
typedef struct { char *k, *v; } Pair;
static StrList s_favs, s_off;
static Pair *s_pref;
static int s_npref;
static char s_last[256];
static bool s_loading_done = true;

static void sl_add(StrList *l, const char *s) {
    char **p = realloc(l->v, sizeof(char *) * (l->n + 1));
    if (!p) return;
    l->v = p;
    l->v[l->n++] = strdup(s);
}
static int sl_find(const StrList *l, const char *s) {
    for (int i = 0; i < l->n; i++) if (!strcmp(l->v[i], s)) return i;
    return -1;
}
static void sl_del(StrList *l, int i) {
    free(l->v[i]);
    memmove(&l->v[i], &l->v[i + 1], sizeof(char *) * (l->n - i - 1));
    l->n--;
}

int fav_count(void) { return s_favs.n; }
const char *fav_at(int i) { return i >= 0 && i < s_favs.n ? s_favs.v[i] : NULL; }
bool fav_has(const char *key) { return sl_find(&s_favs, key) >= 0; }
int fav_index(const char *key) { return sl_find(&s_favs, key); }
void fav_toggle(const char *key) {
    int i = sl_find(&s_favs, key);
    if (i >= 0) sl_del(&s_favs, i); else sl_add(&s_favs, key);
    state_save();
}
void fav_move(const char *key, int delta) {
    int i = sl_find(&s_favs, key), j = i + delta;
    if (i < 0 || j < 0 || j >= s_favs.n) return;
    char *t = s_favs.v[i];
    s_favs.v[i] = s_favs.v[j];
    s_favs.v[j] = t;
    state_save();
}

const char *last_channel(void) { return s_last; }
void set_last_channel(const char *key) { snprintf(s_last, sizeof s_last, "%s", key); state_save(); }

bool source_disabled(const char *url) { return sl_find(&s_off, url) >= 0; }
void source_set_disabled(const char *url, bool off) {
    int i = sl_find(&s_off, url);
    if (off && i < 0) sl_add(&s_off, url);
    if (!off && i >= 0) sl_del(&s_off, i);
    state_save();
}
const char *source_preferred(const char *key) {
    for (int i = 0; i < s_npref; i++) if (!strcmp(s_pref[i].k, key)) return s_pref[i].v;
    return NULL;
}
void source_set_preferred(const char *key, const char *url) {
    for (int i = 0; i < s_npref; i++) if (!strcmp(s_pref[i].k, key)) {
        free(s_pref[i].v);
        if (url) s_pref[i].v = strdup(url);
        else { free(s_pref[i].k); s_pref[i] = s_pref[--s_npref]; }
        state_save();
        return;
    }
    if (!url) return;
    Pair *p = realloc(s_pref, sizeof(Pair) * (s_npref + 1));
    if (!p) return;
    s_pref = p;
    s_pref[s_npref].k = strdup(key);
    s_pref[s_npref].v = strdup(url);
    s_npref++;
    state_save();
}

/* ---------- archivos ---------- */
static char *trim(char *s) {
    size_t n = strlen(s);
    while (n && (s[n - 1] == '\n' || s[n - 1] == '\r')) s[--n] = 0;
    return s;
}

void settings_load(void) {
    settings_reset();
    char p[300], line[1200];
    path(p, sizeof p, "ajustes.ini");
    FILE *f = fopen(p, "r");
    if (f) {
        while (fgets(line, sizeof line, f)) {
            trim(line);
            char *eq = strchr(line, '=');
            if (!eq) continue;
            *eq = 0;
            const char *k = line, *v = eq + 1;
            int iv = atoi(v);
            if (!strcmp(k, "oscuro")) g_set.dark = iv;
            else if (!strcmp(k, "tono")) { for (int i = 0; i < TONE_COUNT; i++) if (!strcmp(v, k_tones[i].key)) g_set.tone = i; }
            else if (!strcmp(k, "calidad")) g_set.quality = iv >= 0 && iv <= 3 ? iv : 0;
            else if (!strcmp(k, "hardware")) g_set.hardware = iv;
            else if (!strcmp(k, "ultimo_al_abrir")) g_set.open_last = iv;
            else if (!strcmp(k, "actualizar_solo")) g_set.auto_update = iv;
            else if (!strcmp(k, "lista_extra")) snprintf(g_set.extra_list, sizeof g_set.extra_list, "%s", v);
        }
        fclose(f);
    }
    path(p, sizeof p, "datos.txt");
    f = fopen(p, "r");
    s_loading_done = false;
    if (f) {
        while (fgets(line, sizeof line, f)) {
            trim(line);
            if (!strncmp(line, "fav ", 4)) sl_add(&s_favs, line + 4);
            else if (!strncmp(line, "off ", 4)) sl_add(&s_off, line + 4);
            else if (!strncmp(line, "ultimo ", 7)) snprintf(s_last, sizeof s_last, "%s", line + 7);
            else if (!strncmp(line, "pref ", 5)) {
                char *tab = strchr(line + 5, '\t');
                if (tab) { *tab = 0; source_set_preferred(line + 5, tab + 1); }
            }
        }
        fclose(f);
    }
    s_loading_done = true;
}

void settings_save(void) {
    char p[300];
    path(p, sizeof p, "ajustes.ini");
    FILE *f = fopen(p, "w");
    if (!f) return;
    fprintf(f, "oscuro=%d\ntono=%s\ncalidad=%d\nhardware=%d\nultimo_al_abrir=%d\nactualizar_solo=%d\nlista_extra=%s\n",
            g_set.dark, k_tones[g_set.tone].key, g_set.quality, g_set.hardware, g_set.open_last, g_set.auto_update,
            g_set.extra_list);
    fclose(f);
}

void state_save(void) {
    if (!s_loading_done) return;
    char p[300];
    path(p, sizeof p, "datos.txt");
    FILE *f = fopen(p, "w");
    if (!f) return;
    for (int i = 0; i < s_favs.n; i++) fprintf(f, "fav %s\n", s_favs.v[i]);
    for (int i = 0; i < s_off.n; i++) fprintf(f, "off %s\n", s_off.v[i]);
    for (int i = 0; i < s_npref; i++) fprintf(f, "pref %s\t%s\n", s_pref[i].k, s_pref[i].v);
    if (s_last[0]) fprintf(f, "ultimo %s\n", s_last);
    fclose(f);
}
