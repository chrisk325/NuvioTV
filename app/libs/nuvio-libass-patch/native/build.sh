#!/usr/bin/env bash
# Rebuilds libasskt.so for arm64-v8a and armeabi-v7a (the ABIs TV boxes run) with link-time
# optimisation, Cortex-A53 scheduling and only the JNI and libass API exported, and puts them into
# app/libs/nuvio-libass-release.aar. x86 and x86_64 (emulators) keep the AAR's own.
#
# Sources are the AAR's: nuvio-libass main at 3b1aab1 merged with feature/cpu-blend-overlay
# (8abf5d3), libass at Laskco/mpvNova-libass 6dc26f5, NDK r29 (29.0.14206865), API 21.
#
# Needs: git, ANDROID_NDK_HOME (NDK r29), meson (1.x), ninja, cmake, gperf, unzip, zip, python3.
# WORK names a scratch directory (default: a temp dir, removed afterwards).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
aar="$here/../../nuvio-libass-release.aar"
ndk="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to NDK r29}"
grep -q "Pkg.Revision = 29.0.14206865" "$ndk/source.properties" || { echo "NDK r29 (29.0.14206865) required" >&2; exit 1; }
command -v gperf >/dev/null || { echo "gperf required (else Fontconfig builds a host gperf into libass.a)" >&2; exit 1; }
work="${WORK:-$(mktemp -d)}"
[ -n "${WORK:-}" ] || trap 'rm -rf "$work"' EXIT
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64"
version=0.17.5-laskco-6dc26f5
abis="arm64-v8a armeabi-v7a"

# Compiler flags for libass and its dependencies and for the JNI code. -mtune changes scheduling
# only, not the instruction set, so every armv7/armv8 device still runs it.
opt="-O3 -mtune=cortex-a53 -flto=thin -fno-semantic-interposition"

src="$work/nuvio-libass"
if [ ! -d "$src" ]; then
    git clone -q https://github.com/NuvioMedia/nuvio-libass.git "$src"
fi
git -C "$src" checkout -q -B nuvio-aar 3b1aab1
git -C "$src" -c user.name=build -c user.email=build@localhost merge -q --no-edit 8abf5d3
git -C "$src" submodule update --init -q
git -C "$src/libass" fetch -q origin 6dc26f5d55be50c23ad2fac714b3cff865a1e922
git -C "$src/libass" checkout -q 6dc26f5d55be50c23ad2fac714b3cff865a1e922

# The fork's build script, with the flags above and ThinLTO. LTO archives hold LLVM bitcode, which
# has no debug info to strip and which llvm-strip can't read.
python3 -I - "$src/scripts/libass/build-android.sh" "$work/build-android.sh" "$opt" <<'PY'
import sys
src, dst, opt = sys.argv[1:]
s = open(src).read()
def rep(old, new):
    global s
    if s.count(old) != 1:
        sys.exit(f"build-android.sh changed: {old!r}")
    s = s.replace(old, new)
flags = " ".join(f'"{f}"' for f in opt.split() if f != "-O3")
rep('ABI_C_ARGS=("-O3" "-fPIC" "-DASS_EVENT_THREADS" "-DASS_FONTCONFIG_ATOMIC_REFS=1")',
    f'ABI_C_ARGS=("-O3" "-fPIC" "-DASS_EVENT_THREADS" "-DASS_FONTCONFIG_ATOMIC_REFS=1" {flags})')
rep('ABI_CPP_ARGS=("-O3" "-fPIC")', f'ABI_CPP_ARGS=("-O3" "-fPIC" {flags})')
rep("        --buildtype=release \\\n", "        --buildtype=release \\\n        -Db_lto=true \\\n        -Db_lto_mode=thin \\\n")
rep('    "$TOOLCHAIN/bin/llvm-strip" -S "$out_dir/libass.a"\n', "")
s = s.replace('SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"', f'SCRIPT_DIR="{src.rsplit("/", 1)[0]}"')
open(dst, "w").write(s)
PY
ANDROID_NDK_HOME="$ndk" BUILD_ROOT="$work/libass" DIST_DIR="$work/dist" ANDROID_ABIS="$abis" \
    bash "$work/build-android.sh" > "$work/libass.log" 2>&1 || { tail -30 "$work/libass.log" >&2; exit 1; }

# The JNI library, as nuvio-libass's Gradle build makes it but with the flags above, link-time
# optimisation across libass and its dependencies, and an export list (asskt.map).
cache="$work/prebuilt"
rm -rf "$cache" && mkdir -p "$cache"
unzip -q "$work/dist/libass-android-$version.zip" -d "$cache"
cpp="$work/cpp"
rm -rf "$cpp" && mkdir -p "$cpp"
cp "$src"/src/main/cpp/*.c "$src"/src/main/cpp/*.h "$src"/src/main/cpp/*.cmake "$cpp/"
sed "s/set(LIBASS_VERSION \".*\")/set(LIBASS_VERSION \"$version\")/" "$src/src/main/cpp/CMakeLists.txt" > "$cpp/CMakeLists.txt"
for abi in $abis; do
    cmake -S "$cpp" -B "$work/jni-$abi" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-21 -DANDROID_STL=c++_shared \
        -DCMAKE_BUILD_TYPE=Release -DLIBASS_CACHE_DIR="$cache" \
        -DCMAKE_C_FLAGS="$opt" -DCMAKE_CXX_FLAGS="$opt" \
        -DCMAKE_SHARED_LINKER_FLAGS="-flto=thin -Wl,--lto-O3 -Wl,--version-script=$here/asskt.map -Wl,-Bsymbolic -Wl,--icf=safe" \
        -DCMAKE_LIBRARY_OUTPUT_DIRECTORY="$work/out/$abi" > "$work/jni-$abi.log"
    ninja -C "$work/jni-$abi" >> "$work/jni-$abi.log"
    "$toolchain/bin/llvm-strip" --strip-unneeded "$work/out/$abi/libasskt.so"
done

python3 -I - "$aar" "$work/out" $abis <<'PY'
import io, sys, zipfile
aar, out, *abis = sys.argv[1:]
src = zipfile.ZipFile(aar)
result = io.BytesIO()
with zipfile.ZipFile(result, "w") as dst:
    for info in src.infolist():
        abi = info.filename.split("/")[1] if info.filename.startswith("jni/") and info.filename.endswith("/libasskt.so") else None
        data = open(f"{out}/{abi}/libasskt.so", "rb").read() if abi in abis else src.read(info)
        dst.writestr(info, data, compress_type=info.compress_type)
src.close()
open(aar, "wb").write(result.getvalue())
print(f"put libasskt.so for {', '.join(abis)} into {aar}")
PY
