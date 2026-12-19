// BienChipocludo (Switch) - ajustes, favoritos, señales y tonos de color (como Tema.kt)
#pragma once
#include "common.h"

typedef struct {
    const char *key, *name;
    u32 accent, primary;
    u32 bg_light[3], bg_dark[3];
} Tone;

#define TONE_COUNT 6
extern const Tone k_tones[TONE_COUNT];

typedef struct {
    bool dark;
    int  tone;            // índice en k_tones
    int  quality;         // 0 automática, 1 = 1080p, 2 = 720p, 3 = 480p
    bool hardware;        // chip de video
    bool open_last;       // abrir en el último canal
    bool auto_update;
    char extra_list[512]; // lista M3U extra (opcional)
} Settings;

extern Settings g_set;

// colores ya resueltos para el modo y el tono (equivalente a la clase Tema)
typedef struct {
    u32 accent, primary;
    u32 text, text2, title, surface, border, panel, badge, logo_zone, on_accent;
    u32 bg[3];
    bool dark;
} Theme;
Theme theme_current(void);
int   quality_height(int q);

void settings_load(void);
void settings_save(void);
void settings_reset(void);

/* ---------- favoritos, último canal y señales ---------- */
int   fav_count(void);
const char *fav_at(int i);
bool  fav_has(const char *key);
void  fav_toggle(const char *key);
void  fav_move(const char *key, int delta);     // subir (-1) o bajar (+1) entre los favoritos
int   fav_index(const char *key);

const char *last_channel(void);
void  set_last_channel(const char *key);

bool  source_disabled(const char *url);
void  source_set_disabled(const char *url, bool off);
const char *source_preferred(const char *key);  // URL predeterminada del canal (o NULL)
void  source_set_preferred(const char *key, const char *url);

void  state_save(void);
