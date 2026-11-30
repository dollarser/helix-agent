#!/usr/bin/env bash
set -euo pipefail
probe_dir=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$probe_dir/../../.." && pwd)
grep -Fxq 'zipline = "1.27.0"' "$root/gradle/libs.versions.toml" || { printf '%s\n' 'Recheck the Zipline pin first' >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/zipline" "$work/kotlin"
source "$probe_dir/native.sh"
maven=https://repo.maven.apache.org/maven2
fetch "$maven/app/cash/zipline/zipline-jvm/1.27.0/zipline-jvm-1.27.0.jar" "$work/zipline/runtime.jar" 49c6708cabac53f9a0cd3b232abd941cb056f5b9abbcb51305ab81485fb446e4
fetch "$maven/org/jetbrains/kotlin/kotlin-stdlib/2.3.20/kotlin-stdlib-2.3.20.jar" "$work/kotlin/stdlib.jar" 0ae12504a5040ebaf37703908483420d1a5624dd1d93f357665f8c77c848a01e
classes="$work/classes"
mkdir "$classes" "$work/archive" "$work/src" "$work/obj"
classpath="$classes:$work/zipline/runtime.jar:$work/kotlin/stdlib.jar"
javac -cp "$classpath" -d "$classes" "$probe_dir/QuickJsAsyncProbe.java"
run_probe() {
    # A broken native interrupt must fail even if the Java owner never regains control.
    python3 -I - "$classpath" "$@" <<'PY'
import subprocess
import sys

subprocess.run(["java", "-cp", sys.argv[1], "QuickJsAsyncProbe", *sys.argv[2:]], timeout=30, check=True)
PY
}
run_probe

# Build the experimental JNI entry in the same native library as its engine.
fetch_native
arch=$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *os.arch = //p')
lib_dir="$classes/jni/$arch"
mkdir -p "$lib_dir"
case $(uname -s) in
    Darwin) output="$lib_dir/libquickjs.dylib"; linker=(-dynamiclib) ;;
    Linux) output="$lib_dir/libquickjs.so"; linker=(-shared -lm -ldl -pthread) ;;
    *) printf '%s\n' 'The native experiment supports macOS and Linux.' >&2; exit 1 ;;
esac
jni_includes=(-I"$native/include/share" -I"$native/include/unix")
compile_native clang clang++ "$work/obj" "$output" "${linker[@]}"
run_probe pump
