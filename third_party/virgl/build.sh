#!/usr/bin/env bash
# Builds virgl_test_server for Android (arm64) with the NDK: the GPU bridge for the Linux
# environment. Programs in Alpine render through Mesa's virpipe driver, which sends OpenGL
# commands over a socket to this server, which draws them with the phone's own EGL/GLES driver.
#
# Sources: virglrenderer 1.3.0 and libepoxy 1.5.10 (MIT), with Termux's Android patches
# (MIT, from termux-packages/packages/virglrenderer-android; the ANGLE ones left out).
# Venus is on: Alpine's Mesa has no virgl OpenGL driver, but it has Venus (Vulkan over this
# server, run on the phone's own Vulkan driver) and Zink (OpenGL on Vulkan).
# Output: static executables named like libraries so Android extracts them:
#   $1/libvirgl.so (virgl_test_server) and $1/libvirgl_render.so (virgl_render_server, for Venus).
set -euo pipefail
OUT="$(realpath -m "${1:?output dir}")"
HERE="$(cd "$(dirname "$0")" && pwd)"
NDK="${ANDROID_NDK_ROOT:-${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:-}}}"
[ -d "$NDK" ] || { echo "No NDK found" >&2; exit 1; }
API=28
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
WORK="$(mktemp -d)"
PREFIX="$WORK/prefix"

fetch() { # url sha256 file
  curl -fsSL --retry 3 -o "$WORK/$3" "$1"
  echo "$2  $WORK/$3" | sha256sum -c -
}
fetch https://gitlab.freedesktop.org/virgl/virglrenderer/-/archive/virglrenderer-1.3.0/virglrenderer-virglrenderer-1.3.0.tar.gz \
  56170f8caa1bb642a2624b649e3bcca095ec2834814e5c308efc8a85a709e4ce virgl.tgz
fetch https://github.com/anholt/libepoxy/archive/refs/tags/1.5.10.tar.gz \
  a7ced37f4102b745ac86d6a70a9da399cc139ff168ba6b8002b4d8d43c900c15 epoxy.tgz
mkdir -p "$WORK/virgl" "$WORK/epoxy"
tar xzf "$WORK/virgl.tgz" -C "$WORK/virgl" --strip-components=1
tar xzf "$WORK/epoxy.tgz" -C "$WORK/epoxy" --strip-components=1
for p in "$HERE"/patches/*.patch; do patch -d "$WORK/virgl" -p1 -s < "$p"; done

cat > "$WORK/cross.txt" <<CROSS
[binaries]
c = '$TC/aarch64-linux-android$API-clang'
cpp = '$TC/aarch64-linux-android$API-clang++'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'
pkg-config = 'pkg-config'

[built-in options]
# The Android Vulkan patch (0011) is written for Termux and switches on with __TERMUX__.
c_args = ['-D__TERMUX__']
cpp_args = ['-D__TERMUX__']

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
CROSS
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
export PKG_CONFIG_PATH=""

meson setup "$WORK/epoxy-build" "$WORK/epoxy" --cross-file "$WORK/cross.txt" --prefix "$PREFIX" --libdir lib \
  --buildtype release --default-library static -Degl=yes -Dglx=no -Dx11=false -Dtests=false -Ddocs=false
ninja -C "$WORK/epoxy-build" install

virgl() { # venus=true|false, then ninja targets
  local v=$1; shift
  rm -rf "$WORK/virgl-build"
  meson setup "$WORK/virgl-build" "$WORK/virgl" --cross-file "$WORK/cross.txt" --prefix "$PREFIX" --libdir lib \
    --buildtype release --default-library static -Dplatforms=egl -Dvenus=$v -Dtests=false -Dvideo=false &&
  ninja -C "$WORK/virgl-build" "$@"
}

mkdir -p "$OUT"
# Venus first; if it doesn't build, still ship the plain OpenGL server.
if virgl true vtest/virgl_test_server server/virgl_render_server; then
  "$TC/llvm-strip" -o "$OUT/libvirgl_render.so" "$WORK/virgl-build/server/virgl_render_server"
else
  echo "::warning::Venus build failed; building virgl without Venus"
  virgl false vtest/virgl_test_server
fi
"$TC/llvm-strip" -o "$OUT/libvirgl.so" "$WORK/virgl-build/vtest/virgl_test_server"
ls -l "$OUT"/libvirgl*.so
