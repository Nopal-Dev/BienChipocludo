// BienChipocludo (Switch) - reproductor de canales en vivo (HLS y transmisiones HTTP) con FFmpeg
#pragma once
#include "common.h"

typedef enum { TV_CONNECTING, TV_PLAYING, TV_BUFFERING, TV_ERROR } TvState;

typedef struct {
    bool hardware;        // decodificar con el chip de video de la Switch (nvtegra)
    int  max_height;      // calidad máxima: 0 = sin límite
    const char *ca_file;  // certificados para https
} TvOptions;

typedef struct {
    int  width, height;   // del video que llega
    char codec[16];
    bool hw;              // se está decodificando por hardware
    float fps_shown, fps_decoded;
    int  dropped;
    int  variants;        // calidades que ofrece la señal
    long bitrate;         // bits/s de la calidad elegida (si se sabe)
    bool audio;
} TvInfo;

typedef struct Tv Tv;

Tv     *tv_open(const char *url, const TvOptions *opt);
void    tv_close(Tv *t);
TvState tv_state(Tv *t);
const char *tv_error(Tv *t);           // texto corto del error
// devuelve el último cuadro que ya toca mostrar (RGBA, ajustado a la pantalla); true si cambió
bool    tv_frame(Tv *t, const u32 **px, int *w, int *h, int *stride_px);
TvInfo  tv_info(Tv *t);
void    tv_set_volume(Tv *t, float v);  // 0..1
// abre la dirección solo para ver si responde (para "Probar señales"); bloquea hasta timeout_ms
bool    tv_probe(const char *url, const char *ca_file, int timeout_ms, char *info, size_t info_cap);
