#!/bin/sh
# Builds libdropbearmulti.so (Dropbear: ssh, scp, key tool and server in one program) for arm64 Android into
# app/src/main/jniLibs/arm64-v8a. It is a program, not a library: Android runs a program only from the app's native
# library folder, and only files named lib*.so are unpacked there.
#   DROPBEAR_SRC: an unpacked Dropbear 2026.95 source tree (https://github.com/mkj/dropbear, tag DROPBEAR_2026.95).
# ssh/dropbear-android.patch: any login name is the app's own user, home and PATH come from the server's environment,
# no /etc/shells, a getpass() for Bionic. ssh/localoptions.h: keys only, one user.
set -eu
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK directory (27.2 is the tested one)}"
: "${DROPBEAR_SRC:?Set DROPBEAR_SRC to an unpacked Dropbear 2026.95 source tree}"
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
HOST=${NDK_HOST_TAG:-darwin-x86_64}
T="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOST/bin"
JNI="$ROOT/app/src/main/jniLibs/arm64-v8a"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
cp -R "$DROPBEAR_SRC/." "$WORK/"
cd "$WORK"
patch -p1 -N < "$ROOT/ssh/dropbear-android.patch" || true
cp "$ROOT/ssh/localoptions.h" localoptions.h
CC="$T/aarch64-linux-android28-clang" AR="$T/llvm-ar" RANLIB="$T/llvm-ranlib" CFLAGS="-Os -fPIE" \
  LDFLAGS="-pie -Wl,-z,max-page-size=16384" ./configure --host=aarch64-linux-android --disable-zlib --disable-utmp \
  --disable-utmpx --disable-wtmp --disable-wtmpx --disable-lastlog --disable-syslog --disable-shadow \
  --disable-pututline --disable-pututxline --disable-loginfunc --disable-pam --enable-bundled-libtom >/dev/null
make -j"${JOBS:-4}" PROGRAMS="dropbear dbclient dropbearkey scp" MULTI=1 SCPPROGRESS=1 >/dev/null
mkdir -p "$JNI"
"$T/llvm-strip" -o "$JNI/libdropbearmulti.so" dropbearmulti
ls -l "$JNI/libdropbearmulti.so"
