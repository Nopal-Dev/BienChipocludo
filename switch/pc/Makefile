# Prueba en PC (desde la carpeta switch/: make -f pc/Makefile)
CC      := gcc
CFLAGS  := -O2 -g -Wall -Wextra -Wno-unused-parameter -Wno-unused-result -Wno-format-truncation -DBC_PC -Isource -Ipc
SRC     := source/app.c source/gfx.c source/settings.c source/m3u.c source/catalog.c source/logos.c source/net.c \
           source/tv.c source/updater.c pc/platform_pc.c pc/main_pc.c
LIBS    := -lavformat -lavcodec -lswscale -lswresample -lavutil -lmbedtls -lmbedx509 -lmbedcrypto -lm -lpthread

pc/bc_pc: $(SRC) source/*.h
	$(CC) $(CFLAGS) -o $@ $(SRC) $(LIBS)

clean:
	rm -f pc/bc_pc
