// BienChipocludo (Switch) - descargas por HTTP/HTTPS (con la red de FFmpeg)
#pragma once
#include "common.h"

void net_init(void);                 // escribe los certificados en la SD
const char *net_ca_file(void);
// descarga completa en memoria (termina en 0); false si falla, si tarda más de timeout_ms o si pasa de max_bytes
bool net_get(const char *url, char **out, size_t *len, size_t max_bytes, int timeout_ms, volatile bool *cancel);
