#!/bin/sh
# Builds a small Mesa for OpenCrow's Linux environment (Alpine, aarch64) with the virgl driver,
# which Alpine's own Mesa leaves out. Installed into /opt/opencrow-gl and used only in GPU mode
# (via LD_LIBRARY_PATH), it sends OpenGL from Linux programs to the virgl server in the app,
# which draws with the phone's GPU. Runs inside an alpine:3.24 aarch64 container.
# Usage: build.sh OUT_DIR   ->  OUT_DIR/opencrow-gl-aarch64.tar.gz (+ .sha256)
set -eu
OUT=${1:?output dir}
VER=26.1.6
SHA=5296b88a0f1e012e2cb9ada150a2bbadf728ca81e5a4fb2ab43c83a4d2158606
apk add --no-cache build-base meson samurai python3 py3-mako py3-yaml py3-packaging bison flex curl \
  linux-headers libdrm-dev libx11-dev libxext-dev libxfixes-dev libxshmfence-dev libxxf86vm-dev libxcb-dev \
  xorgproto zlib-dev zstd-dev expat-dev
WORK=$(mktemp -d)
curl -fsSL --retry 3 -o "$WORK/mesa.tar.xz" "https://archive.mesa3d.org/mesa-$VER.tar.xz"
echo "$SHA  $WORK/mesa.tar.xz" | sha256sum -c -
tar xJf "$WORK/mesa.tar.xz" -C "$WORK"
cd "$WORK/mesa-$VER"
meson setup build --prefix=/opt/opencrow-gl --libdir=lib --buildtype=release -Db_ndebug=true \
  -Dplatforms=x11 -Dgallium-drivers=virgl,softpipe -Dvulkan-drivers= -Dllvm=disabled \
  -Dglx=dri -Degl=enabled -Dgbm=enabled -Dgles1=disabled -Dgles2=enabled -Dopengl=true \
  -Dgallium-va=disabled -Dgallium-rusticl=false -Dvideo-codecs= -Dzstd=enabled -Dexpat=enabled \
  -Dxmlconfig=disabled -Dxlib-lease=disabled -Dvalgrind=disabled -Dlibunwind=disabled \
  -Dlmsensors=disabled -Dbuild-tests=false -Dtools= -Dshader-cache=enabled
ninja -C build
DESTDIR="$WORK/inst" ninja -C build install
cd "$WORK/inst/opt/opencrow-gl"
rm -rf include lib/pkgconfig
find lib -name '*.so*' -type f -exec strip --strip-unneeded {} \;
cp "$WORK/mesa-$VER/docs/license.rst" LICENSE.rst 2>/dev/null || true
mkdir -p "$OUT"
tar czf "$OUT/opencrow-gl-aarch64.tar.gz" -C "$WORK/inst/opt" opencrow-gl
cd "$OUT" && sha256sum opencrow-gl-aarch64.tar.gz | cut -d' ' -f1 > opencrow-gl-aarch64.tar.gz.sha256
ls -l "$OUT"
