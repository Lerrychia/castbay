#!/bin/sh
# Proves the build really landed at API $1 (default 21), not just that its stamp claims so.
# Three checks: the native .so's ELF note, the merged manifest's minSdkVersion, and the
# libcrypto build stamp. Usage: check-api21.sh [api]
set -eu

API=${1:-21}
# 0x15 = 21, 0x17 = 23: the first uint32 of .note.android.ident's description.
case $API in
  21) note=15 ;;
  23) note=17 ;;
  *) echo "unsupported API $API (note byte unknown)" >&2; exit 1 ;;
esac

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
NDK=${ANDROID_NDK_ROOT:-$SDK/ndk/$(sed -n 's/.*ndkVersion *= *"\(.*\)".*/\1/p' airplay/build.gradle.kts)}
TC=$(ls -d "$NDK"/toolchains/llvm/prebuilt/* | head -n1)
READELF=$(ls "$TC"/bin/llvm-readelf* | head -n1)
status=0

# 1. Every native .so built by this checkout carries the API in .note.android.ident.
so_found=0
while IFS= read -r so; do
  so_found=1
  if "$READELF" --notes "$so" 2>/dev/null | grep -q "description data: ${note} 00 00 00"; then
    echo "native $(basename "$so"): API $API"
  else
    echo "native $(basename "$so"): NOT API $API" >&2
    "$READELF" --notes "$so" 2>/dev/null | grep "description data" >&2 || true
    status=1
  fi
done <<EOF
$(find airplay/build app/build -name 'libcastbay_protocol.so' -type f 2>/dev/null)
EOF

if [ "$so_found" -eq 0 ]; then
  echo "no libcastbay_protocol.so found; the native build did not run" >&2
  status=1
fi

# 2. The merged manifest's minSdkVersion.
manifest=$(find app/build/intermediates/merged_manifest -name AndroidManifest.xml -type f 2>/dev/null | head -n1)
if [ -z "$manifest" ]; then
  echo "no merged manifest found" >&2
  status=1
elif grep -q "android:minSdkVersion=\"$API\"" "$manifest"; then
  echo "merged manifest: minSdkVersion=$API"
else
  echo "merged manifest: minSdkVersion is not $API" >&2
  grep "uses-sdk" -A2 "$manifest" >&2 || true
  status=1
fi

# 3. The libcrypto build stamp records api $API.
for abi in armeabi-v7a arm64-v8a; do
  stamp=third_party/openssl-android/$abi/stamp
  if [ -f "$stamp" ] && grep -q "api $API" "$stamp"; then
    echo "libcrypto/$abi stamp: api $API"
  else
    echo "libcrypto/$abi stamp: not api $API (missing or stale)" >&2
    [ -f "$stamp" ] && cat "$stamp" >&2 || echo "no stamp at $stamp" >&2
    status=1
  fi
done

exit $status
