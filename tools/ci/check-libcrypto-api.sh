#!/bin/sh
# Fails if the prebuilt libcrypto needs a libc symbol that does not exist at $1 (default 21).
# Usage: check-libcrypto-api.sh [api]   (NDK from ANDROID_NDK_ROOT, else ANDROID_HOME + airplay/build.gradle.kts)
set -eu

API=${1:-21}
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
NDK=${ANDROID_NDK_ROOT:-$SDK/ndk/$(sed -n 's/.*ndkVersion *= *"\(.*\)".*/\1/p' airplay/build.gradle.kts)}
[ -d "$NDK" ] || { echo "NDK not found at $NDK (set ANDROID_NDK_ROOT)" >&2; exit 1; }
TC=$(ls -d "$NDK"/toolchains/llvm/prebuilt/* | head -n1)
NM=$(ls "$TC"/bin/llvm-nm* | head -n1)
tmp=${TMPDIR:-/tmp}
status=0

for abi in armeabi-v7a arm64-v8a; do
  case $abi in
    armeabi-v7a) sys=arm-linux-androideabi; builtin=arm ;;
    arm64-v8a)   sys=aarch64-linux-android; builtin=aarch64 ;;
  esac
  lib=third_party/openssl-android/$abi/lib/libcrypto.a
  [ -f "$lib" ] || { echo "missing $lib (run tools/build-openssl.sh $abi)" >&2; exit 1; }
  rt=$(ls "$TC"/lib/clang/*/lib/linux/libclang_rt.builtins-$builtin-android.a | head -n1)

  # Symbols libcrypto needs from outside itself.
  "$NM" --format=posix --undefined-only "$lib" | awk '$2=="U"{print $1}' | sort -u > "$tmp/u.$abi"

  # Everything that can satisfy them: libcrypto itself, the API-$API libc stubs, compiler-rt
  # builtins, and the crt objects the linker always adds (they define atexit, forwarding it to
  # __cxa_atexit; no libc.so exports a bare atexit).
  { "$NM" --format=posix --defined-only "$lib"
    for so in libc libm libdl liblog libz; do
      "$NM" --format=posix -D --defined-only "$TC/sysroot/usr/lib/$sys/$API/$so.so"
    done
    "$NM" --format=posix --defined-only "$rt"
    for obj in "$TC"/sysroot/usr/lib/$sys/$API/crt*.o "$TC"/sysroot/usr/lib/$sys/crt*.o; do
      [ -f "$obj" ] && "$NM" --format=posix --defined-only "$obj"
    done
  } 2>/dev/null | awk '{n=$1; sub(/@.*/,"",n); print n}' | sort -u > "$tmp/d.$abi"

  missing=$(comm -23 "$tmp/u.$abi" "$tmp/d.$abi")
  if [ -n "$missing" ]; then
    echo "libcrypto/$abi needs symbols missing at API $API:"; echo "$missing"; status=1
  else
    echo "libcrypto/$abi is API $API clean"
  fi
done
exit $status
