// BienChipocludo (Switch) - listas M3U y catálogo de canales (versión en C de Fuentes.kt)
#pragma once
#include "common.h"

typedef struct {
    char  num[16];        // "2.1", "101"...
    char *name;
    char *group;
    char *logo;           // NULL si no tiene
    char *key;            // nombre normalizado, sin "(internet)" ni "(mexico)"
    char *search;         // texto normalizado para el buscador: nombre, número y grupo
    char **urls;          // urls[0] = principal; el resto, respaldos en orden
    int   nurls;
} Channel;

typedef struct {
    Channel *ch;
    int n, cap;
} ChannelList;

void   chlist_free(ChannelList *l);
// lee una lista M3U y agrega sus canales a l; los que no traen tvg-chno se numeran desde first_num
int    m3u_parse(ChannelList *l, const char *text, size_t len, int first_num);
// junta los canales que son el mismo (por nombre) y deja los respaldos en orden (Fuentes.combinar)
void   chlist_combine(const ChannelList *in, ChannelList *out);
bool   channel_only_antenna(const Channel *c);   // tarjeta "antena:" sin señal en línea

// quita acentos, pasa a minúsculas y recorta (para comparar y buscar)
void   text_normalize(const char *in, char *out, size_t cap);
