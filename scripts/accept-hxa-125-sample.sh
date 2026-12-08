#!/usr/bin/env bash
set -euo pipefail
if [[ $# -ne 2 || ! -f "$2" ]]; then
  echo "Usage: $0 <dedicated-serial> <supplied-zip>" >&2
  exit 2
fi
sample_serial="$1"
sample_hash="$(shasum -a 256 "$2" | cut -d ' ' -f 1)"
sample_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
sample_adb="${ANDROID_HOME:?Set ANDROID_HOME}/platform-tools/adb"
sample_out="$sample_root/app/build/outputs/hxa-125-supplied"
mkdir -p "$sample_out"
consumer_pkg="$(python3 "$sample_root/scripts/candidate_identity.py" consumer)"
consumer_runner="${consumer_pkg}.test/com.hilex.app.HelixAndroidJUnitRunner"
"$sample_adb" -s "$sample_serial" install -r "$sample_root/app/build/outputs/apk/consumer/debug/app-consumer-debug.apk"
"$sample_adb" -s "$sample_serial" install -r "$sample_root/app/build/outputs/apk/androidTest/consumer/debug/app-consumer-debug-androidTest.apk"
sample_device_dir="/sdcard/Android/data/${consumer_pkg}/files"
"$sample_adb" -s "$sample_serial" shell mkdir -p "$sample_device_dir"
"$sample_adb" -s "$sample_serial" push "$2" "$sample_device_dir/hxa125-sample.zip"
sample_log="$sample_out/${sample_serial//[^a-zA-Z0-9_-]/_}.log"
"$sample_adb" -s "$sample_serial" shell am instrument -w -r \
  -e connectorSample true -e connectorSampleSha256 "$sample_hash" -e class com.hilex.app.connector.ConnectorSuppliedArchiveDeviceTest \
  "$consumer_runner" | tee "$sample_log"
python3 "$sample_root/scripts/instrumentation_junit.py" "$sample_log"
if rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$sample_log"; then
  exit 1
fi
