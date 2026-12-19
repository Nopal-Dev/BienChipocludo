// BienChipocludo (Switch) - logos de los canales: descarga en segundo plano, caché en memoria y en la SD
#pragma once
#include "gfx.h"

#define LOGO_W 196
#define LOGO_H 104

void logos_init(void);
void logos_exit(void);
// el logo ya listo (ajustado a LOGO_W x LOGO_H) o NULL; si no está, lo pide (los últimos pedidos van primero)
const Image *logo_get(const char *url);
bool logos_changed(void);          // true si llegó algún logo desde la última vez
