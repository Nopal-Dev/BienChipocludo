// BienChipocludo (Switch) - tipos comunes e interfaz de la plataforma
#pragma once
#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>

#define APP_NAME     "BienChipocludo"
#define APP_VERSION  "0.1.0"
#define UPDATE_REPO  "Nopal-Dev/BienChipocludo"
#define UPDATE_ASSET "BienChipocludo.nro"
#define UPDATE_TAG_PREFIX "switch-v"   // las releases de la Fire TV usan v1.0.N

#define SCREEN_W 1280
#define SCREEN_H 720

typedef uint8_t  u8;
typedef uint16_t u16;
typedef uint32_t u32;
typedef uint64_t u64;
typedef int64_t  s64;

/* ---------- buttons (our own bit layout, mapped per platform) ---------- */
enum {
    BTN_A      = 1 << 0,
    BTN_B      = 1 << 1,
    BTN_X      = 1 << 2,
    BTN_Y      = 1 << 3,
    BTN_L      = 1 << 4,
    BTN_R      = 1 << 5,
    BTN_ZL     = 1 << 6,
    BTN_ZR     = 1 << 7,
    BTN_PLUS   = 1 << 8,
    BTN_MINUS  = 1 << 9,
    BTN_UP     = 1 << 10,
    BTN_DOWN   = 1 << 11,
    BTN_LEFT   = 1 << 12,
    BTN_RIGHT  = 1 << 13,
    BTN_RS_UP   = 1 << 14,
    BTN_RS_DOWN = 1 << 15,
};

typedef struct {
    u32 down;      // pressed this frame
    u32 held;      // currently held
    float lx, ly;  // left stick -1..1 (y up positive)
    float rx, ry;  // right stick
    bool touching;
    bool touch_start;
    bool touch_end;
    int tx, ty;    // touch position (first finger)
    int touch_count;
    int tx2, ty2;  // second finger
} Input;

/* ---------- plataforma ---------- */
bool        plat_init(void);
void        plat_exit(void);
bool        plat_loop(void);                 // false cuando hay que salir
void        plat_input(Input *in);
u32        *plat_fb_begin(int *stride_px);  // framebuffer RGBA8888
void        plat_fb_end(void);
const void *plat_font(size_t *size);
u64         plat_ms(void);
const char *plat_config_dir(void);
void        plat_sleep_ms(int ms);
void        plat_cpu_boost(bool on);
bool        plat_is_applet_mode(void);
bool        plat_clock(int *hour, int *minute);
bool        plat_battery(int *percent, bool *charging);
const char *plat_self_path(void);
void        plat_set_self_path(const char *argv0);
void        plat_relaunch(void);
void        plat_rand(void *buf, size_t len);
bool        plat_keyboard(const char *title, const char *initial, char *out, size_t cap);
void        plat_screen_awake(bool on);
bool        plat_get_ip(char *out, size_t len);
int         plat_system_lang(void);

/* ---------- audio (48 kHz, stereo, s16) ---------- */
bool plat_audio_open(void);
void plat_audio_write(const int16_t *pcm, int frames);   // blocks while the output queue is full
u64  plat_audio_played(void);                            // frames actually played since open/flush
void plat_audio_flush(void);
void plat_audio_close(void);
