#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: $0 <adb-serial>" >&2
  exit 2
fi

cd "$(dirname "$0")/.."
serial="$1"
package_name="com.helix.extensions.mobileuse.test"
runner="$package_name/androidx.test.runner.AndroidJUnitRunner"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$(dirname "$(dirname "$(command -v adb)")")}}"
./gradlew :extensions:mobile-use:assembleDebugAndroidTest
apk="$(python3 - "$sdk" "$package_name" <<'PYTHON'
import json, subprocess, sys
import xml.etree.ElementTree as ET
from pathlib import Path

sdk, expected = sys.argv[1:]
folder = Path('extensions/mobile-use/build/outputs/apk/androidTest/debug')
metadata = json.loads((folder / 'output-metadata.json').read_text())
if metadata['applicationId'] != expected or metadata['variantName'] != 'debugAndroidTest':
    sys.exit('Unexpected mobile-use build identity')
entry, = metadata['elements']
name = entry['outputFile']
if Path(name).name != name or entry['type'] != 'SINGLE':
    sys.exit('Expected one local mobile-use APK')
apk = folder / name
manifest = ET.fromstring(subprocess.check_output([
    Path(sdk) / 'cmdline-tools/latest/bin/apkanalyzer', 'manifest', 'print', apk]))
android = '{http://schemas.android.com/apk/res/android}'
test, = manifest.findall('instrumentation')
if (manifest.get('package'), test.get(android + 'targetPackage'), test.get(android + 'name')) != (
        expected, expected, 'androidx.test.runner.AndroidJUnitRunner'):
    sys.exit('Unexpected mobile-use instrumentation manifest')
print(apk)
PYTHON
)"
setup_class="com.helix.extensions.mobileuse.automation.AutomationForceStopSetupDeviceTest"
recovery_class="com.helix.extensions.mobileuse.automation.AutomationForceStopRecoveryDeviceTest"
original_services="$(adb -s "$serial" shell settings get secure enabled_accessibility_services | tr -d '\r')"
original_accessibility_enabled="$(
  adb -s "$serial" shell settings get secure accessibility_enabled | tr -d '\r'
)"
setup_pid=""

run_test() {
  local test_class="$1"
  local phase="$2"
  local output
  output="$(
    adb -s "$serial" shell am instrument -w -r \
      -e class "$test_class" \
      -e hxa093ForceStopPhase "$phase" \
      "$runner"
  )"
  printf '%s\n' "$output"
  printf '%s\n' "$output" | PYTHONPATH=scripts python3 -c '
import sys
from instrumentation_junit import require_passed
records = require_passed(sys.stdin.read(), classes=[sys.argv[1]])
if set(records) != {(sys.argv[1], "processRestartCannotRestoreSessionTokenOrNotification")}:
    sys.exit("Missing expected recovery method")' "$test_class"
}

adb -s "$serial" install -r -t "$apk" >/dev/null
installed_path="$(adb -s "$serial" shell pm path "$package_name" | tr -d '\r')"
expected_hash="$(shasum -a 256 "$apk" | cut -d' ' -f1)"
setup_output="$(mktemp)"

cleanup() {
  if [[ -n "$setup_pid" ]]; then
    kill "$setup_pid" >/dev/null 2>&1 || true
    wait "$setup_pid" >/dev/null 2>&1 || true
  fi
  rm -f "$setup_output"
  if [[ "$original_services" == "null" ]]; then
    adb -s "$serial" shell settings delete secure enabled_accessibility_services >/dev/null 2>&1 || true
  else
    adb -s "$serial" shell settings put secure enabled_accessibility_services "$original_services" >/dev/null 2>&1 || true
  fi
  adb -s "$serial" shell settings put secure accessibility_enabled \
    "$original_accessibility_enabled" >/dev/null 2>&1 || true
  adb -s "$serial" uninstall "$package_name" >/dev/null 2>&1 || true
}
trap cleanup EXIT
[[ "$installed_path" == package:/* ]]
installed_hash="$(adb -s "$serial" shell sha256sum "${installed_path#package:}" | cut -d' ' -f1)"
[[ "$expected_hash" == "$installed_hash" ]] || { echo "Installed APK digest mismatch" >&2; exit 1; }
printf 'Verified installed %s sha256=%s\n' "$runner" "$installed_hash"

adb -s "$serial" shell am instrument -w -r \
  -e class "$setup_class" -e hxa093ForceStopPhase setup \
  "$runner" >"$setup_output" 2>&1 &
setup_pid=$!
ready=false
for ((attempt=0; attempt<45; attempt++)); do
  if rg -Fq 'INSTRUMENTATION_STATUS: hxa093ReadyForHostKill=1' "$setup_output"; then
    ready=true
    break
  fi
  if ! kill -0 "$setup_pid" 2>/dev/null; then break; fi
  sleep 1
done
if [[ "$ready" != true ]]; then
  cat "$setup_output"
  echo "setup did not establish a live session for host force-stop" >&2
  exit 1
fi
live_pid="$(adb -s "$serial" shell pidof "$package_name" | tr -d '\r')"
if [[ -z "$live_pid" ]]; then
  echo "setup process already exited before host force-stop" >&2
  exit 1
fi
active_notifications() {
  adb -s "$serial" shell dumpsys notification |
    awk '/Notification List:/{seen=1; active=1} /mArchive=/{active=0} active; END {if (!seen) exit 1}'
}
notifications="$(active_notifications)"
if [[ "$notifications" != *"|$package_name|4900|"* ]]; then
  echo "live session notification absent before host force-stop" >&2
  exit 1
fi
echo "host force-stop targets live session pid=$live_pid with active notification"
adb -s "$serial" shell am force-stop "$package_name"
wait "$setup_pid" || true
setup_pid=""
cat "$setup_output"

processes="$(adb -s "$serial" shell ps -A -o NAME | tr -d '\r')"
if ! grep -Fx 'system_server' <<<"$processes" >/dev/null; then
  echo "incomplete process list after force-stop" >&2
  exit 1
fi
if grep -Fx "$package_name" <<<"$processes" >/dev/null; then
  echo "force-stop left the automation process alive" >&2
  exit 1
fi
notifications="$(active_notifications)"
if [[ "$notifications" == *"|$package_name|4900|"* ]]; then
  echo "force-stop left the automation foreground notification visible" >&2
  exit 1
fi

run_test "$recovery_class" recovery
echo "HXA-093 force-stop matrix passed on $serial"
