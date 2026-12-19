// BienChipocludo (Switch) - prueba en PC: maneja la app con botones simulados y guarda capturas
#include "../source/app.h"
#include "../source/settings.h"
#include "../source/updater.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define STB_IMAGE_WRITE_IMPLEMENTATION
#include "stb_image_write.h"

static Canvas c;

static void frame_in(u32 down, u32 held) {
    Input in = {0};
    in.down = down;
    in.held = held;
    app_update(&in);
    gfx_reset_clip(&c);
    app_render(&c, false);
    usleep(16000);
}
static void frame(u32 down) { frame_in(down, 0); }
static void wait_ms(int ms) { for (int t = 0; t < ms; t += 17) frame(0); }
static void press(u32 b) { frame(b); wait_ms(150); }
static void hold(u32 b, int ms) { frame_in(b, b); for (int t = 0; t < ms; t += 17) frame_in(0, b); frame(0); wait_ms(150); }

static void shot(const char *name) {
    gfx_reset_clip(&c);
    app_render(&c, true);
    char p[256];
    snprintf(p, sizeof p, "pc/out/%s.png", name);
    u8 *rgb = malloc(SCREEN_W * SCREEN_H * 3);
    for (int i = 0; i < SCREEN_W * SCREEN_H; i++) {
        u32 v = c.px[i];
        rgb[i * 3] = v & 0xFF; rgb[i * 3 + 1] = (v >> 8) & 0xFF; rgb[i * 3 + 2] = (v >> 16) & 0xFF;
    }
    stbi_write_png(p, SCREEN_W, SCREEN_H, 3, rgb, SCREEN_W * 3);
    free(rgb);
    printf("guardada %s\n", p);
}

int main(int argc, char **argv) {
    const char *sc = argc > 1 ? argv[1] : "catalogo";
    system("mkdir -p pc/out");
    if (!getenv("BC_KEEP")) system("rm -rf pc_config");
    system("mkdir -p pc_config");
    c.w = SCREEN_W; c.h = SCREEN_H; c.stride = SCREEN_W;
    c.px = malloc(sizeof(u32) * SCREEN_W * SCREEN_H);
    size_t fsz;
    const void *font = plat_font(&fsz);
    font_init(font, fsz);
    if (getenv("BC_API_BASE")) updater_set_api_base(getenv("BC_API_BASE"));
    app_init();
    gfx_reset_clip(&c);
    app_render(&c, true);
    shot("00_cargando");
    wait_ms(2500);

    if (!strcmp(sc, "catalogo")) {
        shot("01_catalogo");
        press(BTN_RIGHT); press(BTN_Y); wait_ms(300);
        press(BTN_RIGHT); press(BTN_RIGHT); press(BTN_Y); wait_ms(2700);
        shot("02_favorito");
        press(BTN_DOWN); press(BTN_DOWN); wait_ms(400);
        shot("03_abajo");
        press(BTN_L); wait_ms(400);
        shot("04_favoritos");
        press(BTN_R); press(BTN_R); press(BTN_R); wait_ms(400);
        shot("05_grupo");
        setenv("BC_KEYBOARD", "canal 5", 1);
        press(BTN_X); wait_ms(400);
        shot("06_busqueda");
        press(BTN_B);
        press(BTN_MINUS); wait_ms(300);
        shot("07_ajustes");
        press(BTN_RIGHT);          // modo oscuro
        press(BTN_DOWN); press(BTN_RIGHT); press(BTN_RIGHT);   // tono
        wait_ms(300);
        shot("08_ajustes_oscuro");
        press(BTN_B); wait_ms(400);
        shot("09_catalogo_oscuro");
    } else if (!strcmp(sc, "ver")) {
        press(BTN_A);
        wait_ms(300);
        shot("10_conectando");
        wait_ms(5000);
        shot("11_viendo");
        wait_ms(5000);
        shot("12_sin_osd");
        press(BTN_DOWN);                 // canal con la primera señal rota: pasa a la de respaldo
        wait_ms(9000);
        shot("13_respaldo");
        hold(BTN_A, 900);
        shot("14_senales");
        press(BTN_ZR);
        wait_ms(12000);
        shot("15_probadas");
        press(BTN_B);
        press(BTN_DOWN);                 // canal sin ninguna señal que funcione
        wait_ms(12000);
        shot("16_fallo");
        press(BTN_B);
        wait_ms(500);
        shot("17_regreso");
    }
    app_exit();
    return 0;
}
