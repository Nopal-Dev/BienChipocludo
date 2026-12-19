// BienChipocludo (Switch) - listas M3U y catálogo de canales
//
// Es la misma lógica de Fuentes.kt de la app de Fire TV:
//   - "#EXTINF:-1 tvg-chno=.. tvg-logo=.. group-title=..,Nombre" seguido de la URL
//   - "#BC-TRY:<url>" agrega respaldos al canal que sigue
//   - "antena:" es un marcador sin URL; si trae respaldos, el primero pasa a ser la señal principal
//   - al combinar, los canales con el mismo nombre se juntan y sus URLs quedan como respaldos
#include "m3u.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>
#include <strings.h>

static char *dupn(const char *s, size_t n) {
    char *r = malloc(n + 1);
    if (!r) return NULL;
    memcpy(r, s, n);
    r[n] = 0;
    return r;
}
static char *dup(const char *s) { return s ? dupn(s, strlen(s)) : NULL; }

void text_normalize(const char *in, char *out, size_t cap) {
    size_t o = 0;
    const unsigned char *p = (const unsigned char *)in;
    while (*p == ' ' || *p == '\t') p++;
    while (*p && o + 1 < cap) {
        unsigned c = *p;
        if (c < 0x80) { out[o++] = (char)tolower((int)c); p++; continue; }
        // dos bytes UTF-8 de Latin-1 (á, é, ñ, ü...)
        if ((c & 0xE0) == 0xC0 && p[1]) {
            unsigned cp = ((c & 0x1F) << 6) | (p[1] & 0x3F);
            const char *m = NULL;
            static const struct { unsigned lo, hi; const char *r; } tab[] = {
                {0xC0, 0xC5, "a"}, {0xE0, 0xE5, "a"}, {0xC7, 0xC7, "c"}, {0xE7, 0xE7, "c"},
                {0xC8, 0xCB, "e"}, {0xE8, 0xEB, "e"}, {0xCC, 0xCF, "i"}, {0xEC, 0xEF, "i"},
                {0xD1, 0xD1, "n"}, {0xF1, 0xF1, "n"}, {0xD2, 0xD6, "o"}, {0xF2, 0xF6, "o"},
                {0xD9, 0xDC, "u"}, {0xF9, 0xFC, "u"}, {0xDD, 0xDD, "y"}, {0xFD, 0xFF, "y"},
            };
            for (size_t i = 0; i < sizeof tab / sizeof tab[0]; i++) if (cp >= tab[i].lo && cp <= tab[i].hi) m = tab[i].r;
            if (m) { out[o++] = m[0]; p += 2; continue; }
            if (o + 2 < cap) { out[o++] = (char)p[0]; out[o++] = (char)p[1]; }
            p += 2;
            continue;
        }
        out[o++] = (char)c;
        p++;
    }
    while (o > 0 && (out[o - 1] == ' ' || out[o - 1] == '\t' || out[o - 1] == '\r')) o--;
    out[o] = 0;
}

static void name_key(const char *name, char *out, size_t cap) {
    text_normalize(name, out, cap);
    size_t n = strlen(out);
    static const char *suf[] = {" (internet)", " (mexico)"};
    for (int k = 0; k < 2; k++) {
        size_t sl = strlen(suf[k]);
        if (n >= sl && !strcmp(out + n - sl, suf[k])) { n -= sl; out[n] = 0; }
    }
}

bool channel_only_antenna(const Channel *c) {
    return c->nurls == 1 && !strncasecmp(c->urls[0], "antena:", 7);
}

static void channel_free(Channel *c) {
    free(c->name); free(c->group); free(c->logo); free(c->key); free(c->search);
    for (int i = 0; i < c->nurls; i++) free(c->urls[i]);
    free(c->urls);
    memset(c, 0, sizeof *c);
}

void chlist_free(ChannelList *l) {
    for (int i = 0; i < l->n; i++) channel_free(&l->ch[i]);
    free(l->ch);
    memset(l, 0, sizeof *l);
}

static Channel *chlist_push(ChannelList *l) {
    if (l->n == l->cap) {
        int nc = l->cap ? l->cap * 2 : 256;
        Channel *p = realloc(l->ch, sizeof(Channel) * nc);
        if (!p) return NULL;
        l->ch = p;
        l->cap = nc;
    }
    Channel *c = &l->ch[l->n++];
    memset(c, 0, sizeof *c);
    return c;
}

static void add_url(Channel *c, const char *u) {
    for (int i = 0; i < c->nurls; i++) if (!strcmp(c->urls[i], u)) return;
    char **p = realloc(c->urls, sizeof(char *) * (c->nurls + 1));
    if (!p) return;
    c->urls = p;
    c->urls[c->nurls++] = dup(u);
}

static void finish_channel(Channel *c) {
    char k[256];
    name_key(c->name, k, sizeof k);
    c->key = dup(k);
    char s[600], t[300];
    text_normalize(c->name, t, sizeof t);
    snprintf(s, sizeof s, "%s %s ", t, c->num);
    size_t sl = strlen(s);
    text_normalize(c->group ? c->group : "", s + sl, sizeof s - sl);
    c->search = dup(s);
}

// valor de un atributo key="valor" dentro de la línea #EXTINF
static bool attr(const char *attrs, size_t len, const char *key, char *out, size_t cap) {
    size_t kl = strlen(key);
    for (size_t i = 0; i + kl + 2 <= len; i++) {
        if (strncasecmp(attrs + i, key, kl) || attrs[i + kl] != '=' || attrs[i + kl + 1] != '"') continue;
        if (i > 0 && (isalnum((unsigned char)attrs[i - 1]) || attrs[i - 1] == '-' || attrs[i - 1] == '_')) continue;
        const char *v = attrs + i + kl + 2;
        const char *e = memchr(v, '"', len - (size_t)(v - attrs));
        if (!e) return false;
        size_t n = (size_t)(e - v);
        if (n >= cap) n = cap - 1;
        memcpy(out, v, n);
        out[n] = 0;
        return true;
    }
    return false;
}

int m3u_parse(ChannelList *l, const char *text, size_t len, int first_num) {
    int added = 0, next = first_num;
    char name[256] = "";
    bool have_info = false;
    char attrs[2048] = "";
    char *alts[32];
    int nalts = 0;
    size_t pos = 0;
    while (pos < len) {
        size_t e = pos;
        while (e < len && text[e] != '\n') e++;
        // línea recortada
        size_t a = pos, b = e;
        while (a < b && (text[a] == ' ' || text[a] == '\t' || text[a] == '\r')) a++;
        while (b > a && (text[b - 1] == ' ' || text[b - 1] == '\t' || text[b - 1] == '\r')) b--;
        if (b - a >= 3 && (u8)text[a] == 0xEF && (u8)text[a + 1] == 0xBB && (u8)text[a + 2] == 0xBF) a += 3;   // BOM
        pos = e + 1;
        size_t n = b - a;
        const char *ln = text + a;
        if (!n) continue;
        if (n >= 7 && !strncasecmp(ln, "#EXTINF", 7)) {
            const char *colon = memchr(ln, ':', n);
            const char *body = colon ? colon + 1 : ln + n;
            size_t bl = (size_t)(ln + n - body);
            // coma fuera de comillas
            long comma = -1;
            bool q = false;
            for (size_t i = 0; i < bl; i++) {
                if (body[i] == '"') q = !q;
                else if (body[i] == ',' && !q) { comma = (long)i; break; }
            }
            size_t al = comma >= 0 ? (size_t)comma : bl;
            if (al >= sizeof attrs) al = sizeof attrs - 1;
            memcpy(attrs, body, al);
            attrs[al] = 0;
            if (comma >= 0) {
                const char *nm = body + comma + 1;
                size_t nl = bl - (size_t)comma - 1;
                while (nl && (*nm == ' ')) { nm++; nl--; }
                if (nl >= sizeof name) nl = sizeof name - 1;
                memcpy(name, nm, nl);
                name[nl] = 0;
            } else snprintf(name, sizeof name, "Canal");
            have_info = true;
            for (int i = 0; i < nalts; i++) free(alts[i]);
            nalts = 0;
            continue;
        }
        if (n >= 8 && !strncasecmp(ln, "#BC-TRY:", 8)) {
            const char *u = ln + 8;
            size_t ul = n - 8;
            while (ul && *u == ' ') { u++; ul--; }
            if (ul >= 4 && !strncasecmp(u, "http", 4) && nalts < 32) alts[nalts++] = dupn(u, ul);
            continue;
        }
        if (ln[0] == '#') continue;
        if (have_info) {
            char url[2048];
            size_t ul = n < sizeof url - 1 ? n : sizeof url - 1;
            memcpy(url, ln, ul);
            url[ul] = 0;
            Channel *c = chlist_push(l);
            if (!c) break;
            char chno[32] = "", logo[1024] = "", group[128] = "";
            size_t atl = strlen(attrs);
            attr(attrs, atl, "tvg-chno", chno, sizeof chno);
            attr(attrs, atl, "tvg-logo", logo, sizeof logo);
            attr(attrs, atl, "group-title", group, sizeof group);
            if (chno[0]) snprintf(c->num, sizeof c->num, "%s", chno);
            else snprintf(c->num, sizeof c->num, "%d", next++);
            c->name = dup(name[0] ? name : "Canal");
            c->group = dup(group[0] ? group : "Internet");
            c->logo = logo[0] ? dup(logo) : NULL;
            bool marker = !strncasecmp(url, "antena:", 7);
            if (marker && nalts > 0) {
                for (int i = 0; i < nalts; i++) add_url(c, alts[i]);   // la primera alternativa es la principal
            } else {
                add_url(c, url);
                for (int i = 0; i < nalts; i++) add_url(c, alts[i]);
            }
            finish_channel(c);
            added++;
        }
        have_info = false;
        attrs[0] = 0;
        for (int i = 0; i < nalts; i++) free(alts[i]);
        nalts = 0;
    }
    for (int i = 0; i < nalts; i++) free(alts[i]);
    return added;
}

/* ---------------- combinar (solo internet) ---------------- */
typedef struct { const char *key; int idx; } Slot;

static u32 hash_str(const char *s) {
    u32 h = 2166136261u;
    while (*s) { h ^= (u8)*s++; h *= 16777619u; }
    return h;
}

static void copy_channel(Channel *d, const Channel *s) {
    memset(d, 0, sizeof *d);
    memcpy(d->num, s->num, sizeof d->num);
    d->name = dup(s->name);
    d->group = dup(s->group);
    d->logo = dup(s->logo);
    d->key = dup(s->key);
    d->search = dup(s->search);
    for (int i = 0; i < s->nurls; i++) add_url(d, s->urls[i]);
}

void chlist_combine(const ChannelList *in, ChannelList *out) {
    memset(out, 0, sizeof *out);
    int cap = 1;
    while (cap < in->n * 2 + 16) cap <<= 1;
    Slot *tab = calloc((size_t)cap, sizeof(Slot));
    if (!tab) return;
    for (int t = 0; t < in->n; t++) {
        const Channel *c = &in->ch[t];
        u32 h = hash_str(c->key) & (u32)(cap - 1);
        while (tab[h].key && strcmp(tab[h].key, c->key)) h = (h + 1) & (u32)(cap - 1);
        if (!tab[h].key) {
            Channel *d = chlist_push(out);
            if (!d) break;
            copy_channel(d, c);
            tab[h].key = c->key;
            tab[h].idx = out->n - 1;
            continue;
        }
        if (channel_only_antenna(c)) continue;
        Channel *base = &out->ch[tab[h].idx];
        if (channel_only_antenna(base)) {
            // el marcador sin URL se sustituye por la señal en línea encontrada en otra lista
            for (int i = 0; i < base->nurls; i++) free(base->urls[i]);
            free(base->urls);
            base->urls = NULL;
            base->nurls = 0;
            for (int i = 0; i < c->nurls; i++) add_url(base, c->urls[i]);
            if (!base->logo && c->logo) base->logo = dup(c->logo);
        } else {
            for (int i = 0; i < c->nurls; i++) add_url(base, c->urls[i]);
        }
    }
    free(tab);
}
