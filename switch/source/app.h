// BienChipocludo (Switch) - estado de la app
#pragma once
#include "common.h"
#include "gfx.h"

void app_init(void);
void app_exit(void);
bool app_update(const Input *in);          // false para salir
bool app_render(Canvas *c, bool force);    // true si dibujó algo
bool app_wants_relaunch(void);
