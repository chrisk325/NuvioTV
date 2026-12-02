#!/usr/bin/env bash
# Builds the Nuvio Usenet engine (github.com/NuvioMedia/nuvio-usenet-engine, GPL-3.0) as a static
# library for tvOS: the engine's iOS library (cmd/nuvio-usenet-ios), built against the Apple TV
# SDKs. tvOS cannot start a child process like Android's sidecar, so the app links the engine and
# runs its loopback HTTP server in-process through nuvio_usenet_start / nuvio_usenet_stop.
#
# Usage: build-usenet-engine.sh ENGINE_SOURCE_DIR OUTPUT_DIR
# Output: OUTPUT_DIR/NuvioUsenet.xcframework (appletvos arm64 + appletvsimulator arm64) and
#         OUTPUT_DIR/include/{nuvio_usenet.h,module.modulemap} so Swift can `import NuvioUsenet`.
#
# When the engine cannot be built (no Go toolchain, a compile error), a stub library with the same
# C API is built instead and the script still succeeds: the app then reports that this build has no
# Usenet engine instead of failing to build. Set USENET_REQUIRE_ENGINE=1 to fail instead.
set -uo pipefail

SRC="$(cd "$1" 2>/dev/null && pwd || echo "$1")"
OUT="$2"
MIN_TVOS="${MIN_TVOS:-17.0}"
GO="${GO:-go}"

rm -rf "$OUT"
mkdir -p "$OUT/include" "$OUT/work"
OUT="$(cd "$OUT" && pwd)"

write_headers() {
  cat > "$OUT/include/nuvio_usenet.h" <<'EOF'
#ifndef NUVIO_USENET_H
#define NUVIO_USENET_H
#ifdef __cplusplus
extern "C" {
#endif
/* Starts the engine's loopback HTTP server in this process (stopping a running one first).
 * Returns {"protocol":1,"port":N} or {"error":"..."}; release it with nuvio_usenet_free. */
char *nuvio_usenet_start(char *bootstrap_json);
/* Closes the server and its sessions; returns once they are closed. */
void nuvio_usenet_stop(void);
/* Releases a record returned by nuvio_usenet_start. */
void nuvio_usenet_free(char *record);
/* 1 when this is the real engine, 0 for the stub built when the engine could not be. */
int nuvio_usenet_available(void);
#ifdef __cplusplus
}
#endif
#endif
EOF
  cat > "$OUT/include/module.modulemap" <<'EOF'
module NuvioUsenet {
    header "nuvio_usenet.h"
    export *
}
EOF
}

# Mach-O platform numbers (LC_BUILD_VERSION): 3 = tvOS, 8 = tvOS simulator.
platform_name() { [[ "$1" == appletvos ]] && echo tvos || echo tvossimulator; }

# Re-tags every object in ARCHIVE whose LC_BUILD_VERSION names another platform (Go may stamp its
# own object as iOS): the linker refuses to put iOS objects in a tvOS app.
retag_archive() {
  local archive="$1" sdk="$2" sdkver
  sdkver="$(xcrun --sdk "$sdk" --show-sdk-version)"
  local dir; dir="$(mktemp -d)"
  (cd "$dir" && ar -x "$archive") || return 1
  local changed=0 obj
  for obj in "$dir"/*.o; do
    [[ -f "$obj" ]] || continue
    local plat
    plat="$(otool -l "$obj" 2>/dev/null | awk '/LC_BUILD_VERSION/{f=1} f&&/platform/{print $2; exit}')"
    if [[ -n "$plat" && "$plat" != "TVOS" && "$plat" != "TVOSSIMULATOR" && "$plat" != "3" && "$plat" != "8" ]]; then
      echo "retagging $(basename "$obj") (platform $plat) for $(platform_name "$sdk")"
      vtool -set-build-version "$(platform_name "$sdk")" "$MIN_TVOS" "$sdkver" -replace -output "$obj.new" "$obj" \
        && mv "$obj.new" "$obj" && changed=1
    fi
  done
  if [[ $changed == 1 ]]; then
    rm -f "$archive"
    (cd "$dir" && libtool -static -o "$archive" ./*.o) || return 1
  fi
  rm -rf "$dir"
}

# build_slice NAME SDK CLANG_TARGET
build_slice() {
  local name="$1" sdk="$2" target="$3"
  local work="$OUT/work/$name" sdk_path cc cxx
  sdk_path="$(xcrun --sdk "$sdk" --show-sdk-path)" || return 1
  cc="$(xcrun --sdk "$sdk" --find clang)" || return 1
  cxx="$(xcrun --sdk "$sdk" --find clang++)" || return 1
  mkdir -p "$work"

  cmake -S "$SRC/third_party/rapidyenc-native" -B "$work/rapidyenc" \
    -DCMAKE_SYSTEM_NAME=tvOS -DCMAKE_OSX_SYSROOT="$sdk" -DCMAKE_OSX_ARCHITECTURES=arm64 \
    -DCMAKE_OSX_DEPLOYMENT_TARGET="$MIN_TVOS" -DTARGET_ARCH=arm64 \
    -DCMAKE_TRY_COMPILE_TARGET_TYPE=STATIC_LIBRARY -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_BUILD_TYPE=Release -DDISABLE_SHARED=ON -DDISABLE_TOOL=ON -DDISABLE_CRC=ON || return 1
  cmake --build "$work/rapidyenc" --target rapidyenc_static -j 4 || return 1
  local yenc="$work/rapidyenc/rapidyenc_static/librapidyenc.a"

  # tvOS is GOOS=ios with the Apple TV SDK: same kernel and libSystem, another platform tag.
  (cd "$SRC" && env CGO_ENABLED=1 GOOS=ios GOARCH=arm64 CC="$cc" CXX="$cxx" \
    CGO_CFLAGS="-isysroot $sdk_path -target $target -O2" \
    CGO_CXXFLAGS="-isysroot $sdk_path -target $target -O2" \
    CGO_LDFLAGS="-isysroot $sdk_path -target $target $yenc" \
    "$GO" build -trimpath -buildvcs=false -buildmode=c-archive -ldflags="-s -w -buildid=" \
    -o "$work/libgo.a" ./cmd/nuvio-usenet-ios) || return 1

  # Marks the real engine (the stub answers 0).
  printf 'int nuvio_usenet_available(void) { return 1; }\n' > "$work/available.c"
  "$cc" -isysroot "$sdk_path" -target "$target" -O2 -c "$work/available.c" -o "$work/available.o" || return 1

  libtool -static -o "$work/libnuvio_usenet.a" "$work/libgo.a" "$yenc" "$work/available.o" || return 1
  retag_archive "$work/libnuvio_usenet.a" "$sdk" || return 1
}

build_stub_slice() {
  local name="$1" sdk="$2" target="$3"
  local work="$OUT/work/$name" sdk_path cc
  sdk_path="$(xcrun --sdk "$sdk" --show-sdk-path)"
  cc="$(xcrun --sdk "$sdk" --find clang)"
  rm -rf "$work"; mkdir -p "$work"
  cat > "$work/stub.c" <<'EOF'
#include <stdlib.h>
#include <string.h>
char *nuvio_usenet_start(char *bootstrap_json) {
    (void)bootstrap_json;
    return strdup("{\"error\":\"This build does not include the Usenet engine.\"}");
}
void nuvio_usenet_stop(void) {}
void nuvio_usenet_free(char *record) { free(record); }
int nuvio_usenet_available(void) { return 0; }
EOF
  "$cc" -isysroot "$sdk_path" -target "$target" -O2 -c "$work/stub.c" -o "$work/stub.o"
  libtool -static -o "$work/libnuvio_usenet.a" "$work/stub.o"
}

make_xcframework() {
  rm -rf "$OUT/NuvioUsenet.xcframework"
  xcodebuild -create-xcframework \
    -library "$OUT/work/tvos-arm64/libnuvio_usenet.a" \
    -library "$OUT/work/tvos-simulator-arm64/libnuvio_usenet.a" \
    -output "$OUT/NuvioUsenet.xcframework"
}

write_headers
engine_ok=0
if [[ -f "$SRC/cmd/nuvio-usenet-ios/library.go" ]] && command -v "$GO" >/dev/null && command -v cmake >/dev/null; then
  "$GO" version
  if build_slice tvos-arm64 appletvos "arm64-apple-tvos$MIN_TVOS" &&
     build_slice tvos-simulator-arm64 appletvsimulator "arm64-apple-tvos$MIN_TVOS-simulator"; then
    engine_ok=1
  fi
else
  echo "Engine source, Go or CMake missing."
fi

if [[ $engine_ok != 1 ]]; then
  if [[ "${USENET_REQUIRE_ENGINE:-0}" == 1 ]]; then
    echo "::error::The Usenet engine could not be built for tvOS."
    exit 1
  fi
  echo "::warning::The Usenet engine could not be built for tvOS; linking a stub (Usenet playback will be unavailable in this build)."
  build_stub_slice tvos-arm64 appletvos "arm64-apple-tvos$MIN_TVOS" || exit 1
  build_stub_slice tvos-simulator-arm64 appletvsimulator "arm64-apple-tvos$MIN_TVOS-simulator" || exit 1
fi

make_xcframework || exit 1
echo "$engine_ok" > "$OUT/engine-built"
rm -rf "$OUT/work"
ls -la "$OUT" "$OUT/NuvioUsenet.xcframework"
