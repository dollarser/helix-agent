#!/usr/bin/env bash
set -euo pipefail
probe_dir=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$probe_dir/../../.." && pwd)
sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}
ndk="$sdk/ndk/28.2.13676358"
toolchains=("$ndk"/toolchains/llvm/prebuilt/*/bin)
llvm=${toolchains[0]}
grep -Fxq 'zipline = "1.27.0"' "$root/gradle/libs.versions.toml"
mkdir -p "$root/build/quickjs-async"
out=$(mktemp -d "$root/build/quickjs-async/android.XXXXXX")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/archive" "$work/src" "$work/aar" "$work/stdlib" "$work/java" "$work/classes"
source "$probe_dir/native.sh"
fetch_native
maven=https://repo.maven.apache.org/maven2
fetch "$maven/app/cash/zipline/zipline-android/1.27.0/zipline-android-1.27.0.aar" "$work/aar/runtime.aar" 0f61c741852e1e42cd9c30f73eabaf69f9b36e3f4f1a7b7aef7b0e15b7e9db7f
fetch "$maven/org/jetbrains/kotlin/kotlin-stdlib/2.3.20/kotlin-stdlib-2.3.20.jar" "$work/stdlib/stdlib.jar" 0ae12504a5040ebaf37703908483420d1a5624dd1d93f357665f8c77c848a01e
unzip -p "$work/aar/runtime.aar" classes.jar > "$work/aar/classes.jar"
# The AAR uses Kotlin's zipline_release module suffix for the two internal accessors.
sed 's/\$zipline(/$zipline_release(/g' "$probe_dir/QuickJsAsyncProbe.java" > "$work/java/QuickJsAsyncProbe.java"
javac --release 17 -cp "$work/aar/classes.jar:$work/stdlib/stdlib.jar" -d "$work/classes" "$work/java/QuickJsAsyncProbe.java"
# Include the actual AAR classes reachable by the probe and by Zipline's JNI FindClass calls.
python3 -I - "$work/aar/classes.jar" "$work/aar/probe-runtime.jar" <<'PY'
import fnmatch
import sys
import zipfile

patterns = ['QuickJs*.class', 'InterruptHandler.class', 'MemoryUsage.class', 'JniCallChannel.class',
            'internal/bridge/CallChannel.class', 'internal/LogAndroidKt.class']
with zipfile.ZipFile(sys.argv[1]) as source, zipfile.ZipFile(sys.argv[2], 'w') as output:
    for entry in source.namelist():
        if any(fnmatch.fnmatchcase(entry, 'app/cash/zipline/' + p) for p in patterns):
            output.writestr(entry, source.read(entry))
PY
"$sdk/build-tools/36.0.0/d8" --min-api 36 --lib "$sdk/platforms/android-36/android.jar" --output "$out/probe.jar" "$work/classes"/*.class "$work/aar/probe-runtime.jar" "$work/stdlib/stdlib.jar"
# Compile for Android API 29 with NDK headers and a static C++ runtime, as in the app.
jni_includes=(-fvisibility=hidden)
for triple in aarch64-linux-android x86_64-linux-android; do
    abi=$(python3 -I -c 'import json,sys; print(next(k for k,v in json.load(open(sys.argv[1])).items() if v["triple"] == sys.argv[2]))' "$ndk/meta/abis.json" "$triple")
    mkdir "$out/$abi" "$work/$abi"
    mkdir -p "$out/stock/$abi"
    unzip -p "$work/aar/runtime.aar" "jni/$abi/libquickjs.so" > "$out/stock/$abi/libquickjs.so"
    lib="$out/$abi/libquickjs.so"
    compile_native "$llvm/${triple}29-clang" "$llvm/${triple}29-clang++" "$work/$abi" "$lib" -shared -static-libstdc++ -Wl,-z,defs,-z,max-page-size=16384,-soname,libquickjs.so -lm
    "$llvm/llvm-readelf" -h -d -l -W "$lib" > "$out/$abi/elf.txt"
    "$llvm/llvm-nm" -D --defined-only "$lib" > "$out/$abi/exports.txt"
    grep -q ' Java_QuickJsAsyncProbe_executeOneJob$' "$out/$abi/exports.txt"
    grep -q ' Java_app_cash_zipline_QuickJs_createContext$' "$out/$abi/exports.txt"
    python3 -I - "$out/$abi/elf.txt" "$triple" <<'PY'
import pathlib
import re
import sys

text = pathlib.Path(sys.argv[1]).read_text()
machine = 'AArch64' if sys.argv[2].startswith('aarch64-') else 'Advanced Micro Devices X86-64'
assert re.search(r'Machine:\s*' + machine, text), 'unexpected machine'
deps = set(re.findall(r'Shared library: \[(.*?)\]', text))
assert 'libc.so' in deps and deps <= {'libc.so', 'libm.so', 'libdl.so'}, deps
alignments = [int(line.split()[-1], 16) for line in text.splitlines() if line.strip().startswith('LOAD ')]
assert alignments and min(alignments) >= 16384, alignments
print(machine, sorted(deps), 'minimum LOAD alignment:', min(alignments))
PY
done
(cd "$out" && shasum -a 256 probe.jar */libquickjs.so stock/*/libquickjs.so > artifacts.sha256)
printf 'Android probe built: %s\n' "$out"
