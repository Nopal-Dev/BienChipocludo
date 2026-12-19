# BienChipocludo para Nintendo Switch

La app de BienChipocludo hecha **homebrew para Nintendo Switch** (`.nro`): ve la tele abierta gratis de México
por internet, con el mismo catálogo, los mismos canales y los mismos tonos que la versión de Fire TV.

*BienChipocludo for Nintendo Switch: a free, open source homebrew (.nro) app for Atmosphère CFW to watch free
Mexican TV channels (HLS/M3U streams) with hardware video decoding, favorites, search and channel fallbacks.*

## Funciones

- **Catálogo** con tarjetas, logos y grupos (Favoritos, Todos, Televisa, Cultura, Regionales...). L/R cambia de grupo.
- **Buscador** por nombre, número (2.1, 11.1...) o grupo con el teclado de la Switch (X).
- **Favoritos ⭐** con Y; su orden se cambia en las señales del canal con L/R.
- **Ver canal**: arriba/abajo cambia de canal, A muestra la información, Y favorito, mantener A (o X) abre las señales, B regresa.
- **Respaldos automáticos**: si una señal falla, prueba la siguiente. La que funcione después de 10 s queda como predeterminada.
- **Señales del canal** (mantener A): ver una en específico, probarlas todas (ZR), elegir la predeterminada (X), desactivar (Y).
- **Chip de video de la Switch**: decodifica H.264 y HEVC por hardware y el chip VIC escala la imagen, así que los canales en 1080p no se traban.
- **Personalizar** (botón −): modo claro u oscuro, 6 tonos, calidad máxima, decodificador, abrir en el último canal y una lista M3U extra.
- **Se actualiza sola**: al abrir revisa si hay una release `switch-v...` nueva en GitHub y la instala con un botón.

Las listas de canales son las de la app de Fire TV (`app/src/main/assets/`): la app baja de GitHub la versión más nueva
de `canales_mexico.m3u` y, si no hay internet para eso, usa la copia que va dentro del `.nro`.

## Instalación

1. Necesitas una Switch con **Atmosphère** y el **Homebrew Menu**.
2. Descarga **`BienChipocludo.nro`** de la [release de Switch más nueva](https://github.com/Nopal-Dev/BienChipocludo/releases)
   (las que dicen *BienChipocludo para Switch*; las demás son el APK de la Fire TV).
3. Cópialo a `sd:/switch/` de tu tarjeta SD.
4. Abre el Homebrew Menu **manteniendo R al iniciar cualquier juego** (modo aplicación: más memoria y el chip de video
   funciona mejor) y elige **BienChipocludo**.

Para desinstalar, borra `sd:/switch/BienChipocludo.nro` y, si quieres quitar también tus favoritos y ajustes,
`sd:/config/BienChipocludo/`.

## Controles

| Botón | Catálogo | Viendo un canal |
|---|---|---|
| A | Ver el canal | Mostrar qué canal es / reintentar |
| Mantener A | Señales del canal | Señales del canal |
| Y | Favorito | Favorito |
| X | Buscar | Señales del canal |
| L / R | Cambiar de grupo | — |
| Arriba / abajo | Moverse | Cambiar de canal |
| − | Ajustes | Ajustes |
| B | Quitar la búsqueda | Regresar al catálogo |
| + | Salir | Salir |

## Compilar

GitHub lo compila solo con `.github/workflows/switch.yml` cada vez que cambia algo en `switch/`. Para compilar en
tu compu necesitas devkitPro (devkitA64 y libnx):

```sh
cd switch
./tools/build_deps.sh "$PWD/.deps"     # FFmpeg (con nvtegra) y mbedtls, una sola vez
make DEPS="$PWD/.deps"
```

Para probar la interfaz en una PC con Linux (sin Switch): `make -f pc/Makefile && ./pc/bc_pc catalogo`
(necesita las bibliotecas de FFmpeg y mbedtls del sistema; guarda capturas en `pc/out/`).

## Licencia

**GPL-3.0** ([LICENSE](LICENSE)): la decodificación por hardware usa el soporte *nvtegra* de FFmpeg, que solo se
puede compilar con licencia GPL. Usa FFmpeg (GPL), mbedtls (Apache-2.0), stb_image y stb_truetype (dominio público)
y los certificados de Mozilla (MPL-2.0). La parte de dibujo y el actualizador vienen de
[NDGallery](https://github.com/Nopal-Dev/NDGallery).
