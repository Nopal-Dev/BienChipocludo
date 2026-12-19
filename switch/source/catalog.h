// BienChipocludo (Switch) - carga del catálogo en segundo plano (listas incluidas, de GitHub y extra)
#pragma once
#include "m3u.h"

void catalog_start(void);                 // (re)carga en un hilo
bool catalog_busy(void);
// si terminó una carga, pasa la lista nueva a *out (y libera la anterior); true si hubo cambio
bool catalog_take(ChannelList *out, char *warn, size_t warn_cap);
