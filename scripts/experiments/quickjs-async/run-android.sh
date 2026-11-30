#!/usr/bin/env bash
set -euo pipefail
if [[ $# != 3 ]]; then
    printf '%s\n' 'Usage: run-android.sh EMULATOR_SERIAL EXPECTED_AVD PROBE_BUILD_DIR' >&2
    exit 2
fi
serial=$1
expected_avd=$2
out=$(cd "$3" && pwd)
[[ $serial =~ ^emulator-[0-9]+$ ]]
adb=("${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}/platform-tools/adb" -s "$serial")
actual_avd=$("${adb[@]}" emu avd name | tr -d '\r' | sed -n '1p')
[[ $expected_avd == "$actual_avd" ]]
api=$("${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
abi=$("${adb[@]}" shell getprop ro.product.cpu.abi | tr -d '\r')
[[ $api =~ ^[0-9]+$ && $api -ge 36 && $abi =~ ^[[:alnum:]_-]+$ && -f "$out/$abi/libquickjs.so" ]]
(cd "$out" && shasum -a 256 -c artifacts.sha256)
remote=$("${adb[@]}" shell mktemp -d /data/local/tmp/helix-js-probe.XXXXXX | tr -d '\r')
[[ $remote =~ ^/data/local/tmp/helix-js-probe\.[[:alnum:]]+$ ]]
trap '"${adb[@]}" shell rm -rf "$remote"' EXIT
push_verified() {
    local file=$1 destination=$2 local_sum remote_sum
    "${adb[@]}" push "$file" "$destination"
    "${adb[@]}" shell chmod 0444 "$destination"
    local_sum=$(shasum -a 256 "$file" | cut -d' ' -f1)
    remote_sum=$("${adb[@]}" shell sha256sum "$destination" | cut -d' ' -f1)
    [[ $remote_sum == "$local_sum" ]]
}
push_verified "$out/probe.jar" "$remote/probe.jar"
printf 'Running on %s (%s), API %s, ABI %s\n' "$serial" "$actual_avd" "$api" "$abi"
for mode in stock pump; do
    dir="$remote/$mode"
    "${adb[@]}" shell mkdir "$dir"
    lib="$out/$abi/libquickjs.so"
    if [[ $mode == stock ]]; then lib="$out/stock/$abi/libquickjs.so"; fi
    push_verified "$lib" "$dir/libquickjs.so"
    "${adb[@]}" shell "CLASSPATH=$remote/probe.jar LD_LIBRARY_PATH=$dir timeout -k 2 30 app_process64 -Djava.library.path=$dir /system/bin QuickJsAsyncProbe $mode"
done
