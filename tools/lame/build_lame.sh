#!/bin/bash
# Ніка Плейстрім: збирає libnikalame.so (LAME 3.100, LGPL) для arm64-v8a. Результат: lame-out/arm64-v8a/libnikalame.so
set -euo pipefail
OUT="$(pwd)/lame-out/arm64-v8a"
mkdir -p "$OUT" lame-src
cd lame-src
ok=0
for u in \
  "https://downloads.sourceforge.net/project/lame/lame/3.100/lame-3.100.tar.gz" \
  "https://sourceforge.net/projects/lame/files/lame/3.100/lame-3.100.tar.gz/download" \
  "https://deb.debian.org/debian/pool/main/l/lame/lame_3.100.orig.tar.gz"; do
  if curl -fL --retry 3 -o lame.tgz "$u" && tar xzf lame.tgz; then ok=1; break; fi
done
[ "$ok" = 1 ] || { echo "LAME source not downloaded"; exit 1; }
SRC=$(ls -d lame-3.100* | head -1)
L="$SRC/libmp3lame"
# Android: без config.h; ieee754_float32_t = float.
sed -i 's/ieee754_float32_t/float/g' "$L"/*.h "$L"/*.c
cat > "$L/config.h" <<'H'
#define STDC_HEADERS 1
#define HAVE_STDINT_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_LIMITS_H 1
#define HAVE_STRING_H 1
#define HAVE_STDLIB_H 1
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL_H 1
#define HAVE_UNISTD_H 1
#define PROTOTYPES 1
#define TAKEHIRO_IEEE754_HACK 1
H
NDK="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}"
[ -n "$NDK" ] || NDK=$(ls -d /usr/local/lib/android/sdk/ndk/* | sort -V | tail -1)
CC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
echo "CC=$CC"
FILES="bitstream.c encoder.c fft.c gain_analysis.c id3tag.c lame.c mpglib_interface.c newmdct.c presets.c psymodel.c quantize.c quantize_pvt.c reservoir.c set_get.c tables.c takehiro.c util.c vbrquantize.c VbrTag.c version.c"
SRCS=""
for f in $FILES; do SRCS="$SRCS $L/$f"; done
"$CC" -shared -fPIC -O2 -DHAVE_CONFIG_H -w -Wno-error=implicit-function-declaration -Wno-error=implicit-int -Wno-error=int-conversion -I"$L" -I"$SRC/include" -o "$OUT/libnikalame.so" \
  ../tools/lame/nikalame.c $SRCS -lm -Wl,-soname,libnikalame.so
ls -la "$OUT"
