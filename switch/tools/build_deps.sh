#!/usr/bin/env bash
# Compila las bibliotecas que necesita BienChipocludo para Switch y las instala en $PREFIX:
#   - mbedtls (HTTPS)
#   - FFmpeg con el parche de devkitPro (target-os=horizon) y nvtegra: el chip de video de la Switch.
#     nvtegra pide --enable-gpl, por eso la versión de Switch es GPL-3.0.
# Los parches de tools/patches vienen de los paquetes oficiales de devkitPro (devkitPro/pacman-packages).
set -euo pipefail
: "${DEVKITPRO:=/opt/devkitpro}"
PREFIX="${1:-$DEVKITPRO/portlibs/switch}"
WORK="${WORK:-/tmp/bienchipocludo-deps}"
JOBS="$(nproc 2>/dev/null || echo 2)"
HERE="$(cd "$(dirname "$0")" && pwd)"
export PATH="$DEVKITPRO/devkitA64/bin:$PATH"

FFMPEG_VER=7.1
FFMPEG_SHA256=40973d44970dbc83ef302b0609f2e74982be2d85916dd2ee7472d30678a7abe6
MBEDTLS_VER=2.28.10

mkdir -p "$WORK" "$PREFIX/include" "$PREFIX/lib"
cd "$WORK"

# download with retries (network hiccups happen on CI runners)
fetch() {
  curl -fL --retry 8 --retry-all-errors --retry-delay 5 --connect-timeout 20 -o "$2" "$1"
}
clone() {
  local dest="${@: -1}"
  for i in 1 2 3 4 5; do
    rm -rf "$dest"
    git clone -q "$@" && return 0
    echo "clone failed, retrying in $((i * 10)) s..." >&2
    sleep $((i * 10))
  done
  return 1
}

ARCHFLAGS="-D__SWITCH__ -O2 -march=armv8-a -mtune=cortex-a57 -mtp=soft -fPIC -ftls-model=local-exec -I$DEVKITPRO/libnx/include"

# ---- mbedtls ----
if [ ! -f "$PREFIX/lib/libmbedtls.a" ] || [ ! -d "$PREFIX/include/mbedtls" ]; then
  rm -rf mbedtls
  if fetch "https://github.com/Mbed-TLS/mbedtls/archive/refs/tags/v$MBEDTLS_VER.tar.gz" mbedtls.tar.gz; then
    mkdir mbedtls && tar -xzf mbedtls.tar.gz -C mbedtls --strip-components=1
  else
    clone --depth 1 --branch "v$MBEDTLS_VER" https://github.com/Mbed-TLS/mbedtls mbedtls
  fi
  ( cd mbedtls
    patch -Np1 -i "$HERE/patches/mbedtls-$MBEDTLS_VER.patch"
    python3 scripts/config.py set MBEDTLS_ENTROPY_HARDWARE_ALT
    python3 scripts/config.py set MBEDTLS_NO_PLATFORM_ENTROPY
    python3 scripts/config.py unset MBEDTLS_SELF_TEST
    make -j"$JOBS" -C library CC=aarch64-none-elf-gcc AR=aarch64-none-elf-ar \
      CFLAGS="$ARCHFLAGS -fzero-init-padding-bits=unions -I../include" static
    cp -r include/mbedtls include/psa "$PREFIX/include/"
    cp library/libmbedtls.a library/libmbedx509.a library/libmbedcrypto.a "$PREFIX/lib/" )
fi

# ---- FFmpeg (GPL con nvtegra: HLS, MPEG-TS, HTTPS, H.264/HEVC/MPEG-2, AAC/AC3/MP3) ----
if [ ! -f "$PREFIX/lib/libavformat.a" ]; then
  rm -rf ffmpeg
  if fetch "https://ffmpeg.org/releases/ffmpeg-$FFMPEG_VER.tar.xz" ffmpeg.tar.xz &&
     echo "$FFMPEG_SHA256  ffmpeg.tar.xz" | sha256sum -c -; then
    mkdir ffmpeg && tar -xJf ffmpeg.tar.xz -C ffmpeg --strip-components=1
  else
    clone --depth 1 --branch "n$FFMPEG_VER" https://github.com/FFmpeg/FFmpeg ffmpeg
  fi
  ( cd ffmpeg
    patch -Np1 -i "$HERE/patches/ffmpeg-$FFMPEG_VER.patch"
    ./configure --prefix="$PREFIX" --disable-shared --enable-static \
      --cross-prefix=aarch64-none-elf- --enable-cross-compile --arch=aarch64 --cpu=cortex-a57 --target-os=horizon --enable-pic \
      --extra-cflags="$ARCHFLAGS -D_GNU_SOURCE -I$PREFIX/include" \
      --extra-ldflags="-specs=$DEVKITPRO/libnx/switch.specs -fPIE -L$DEVKITPRO/libnx/lib -L$PREFIX/lib" --extra-libs="-lnx" \
      --disable-runtime-cpudetect --disable-programs --disable-debug --disable-doc --disable-autodetect --enable-asm --enable-neon \
      --enable-gpl --enable-version3 --enable-nvtegra --enable-network --enable-mbedtls \
      --disable-everything --disable-avdevice --disable-avfilter \
      --enable-decoder=h264,hevc,mpeg2video,aac,aac_latm,mp3,mp2,ac3,eac3 \
      --enable-hwaccel=h264_nvtegra,hevc_nvtegra,mpeg2_nvtegra \
      --enable-demuxer=hls,mpegts,mov,aac,mp3,flv,ac3 --enable-parser=h264,hevc,mpegvideo,aac,aac_latm,mpegaudio,ac3 \
      --enable-protocol=http,https,tcp,tls,hls,file,crypto,httpproxy \
      --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb,aac_adtstoasc \
      --enable-swscale --enable-swresample
    make -j"$JOBS"
    make install )
fi
echo "Dependencies installed in $PREFIX"
