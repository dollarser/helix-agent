#!/usr/bin/env bash
set -euo pipefail
creator_serial="${1:?Usage: bash scripts/accept-hxa-149-skill-installer.sh <dedicated-serial>}"
case "${HELIX_REAL_MODEL-false}" in
  true|false) ;;
  *) printf '%s\n' 'HELIX_REAL_MODEL must be true or false' >&2; exit 2 ;;
esac
creator_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
creator_adb="${ANDROID_HOME:?Set ANDROID_HOME}/platform-tools/adb"
creator_out="$creator_root/build/skill-authoring"
mkdir -p "$creator_out"
consumer_pkg="$(python3 "$creator_root/scripts/candidate_identity.py" consumer)"
consumer_runner="${consumer_pkg}.test/com.hilex.app.HelixAndroidJUnitRunner"
"$creator_adb" -s "$creator_serial" install -r "$creator_root/app/build/outputs/apk/consumer/debug/app-consumer-debug.apk"
"$creator_adb" -s "$creator_serial" install -r "$creator_root/app/build/outputs/apk/androidTest/consumer/debug/app-consumer-debug-androidTest.apk"
creator_log="$creator_out/$creator_serial-installer-native.log"
"$creator_adb" -s "$creator_serial" shell am instrument -w -r \
  -e class com.hilex.app.SkillInstallationDeviceTest \
  "$consumer_runner" | tee "$creator_log"
python3 "$creator_root/scripts/instrumentation_junit.py" "$creator_log"
! rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$creator_log"
creator_log="$creator_out/$creator_serial-installer-ui.log"
"$creator_adb" -s "$creator_serial" shell am instrument -w -r \
  -e class com.hilex.app.ui.SkillInstallationUiTest \
  "$consumer_runner" | tee "$creator_log"
python3 "$creator_root/scripts/instrumentation_junit.py" "$creator_log"
! rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$creator_log"
if [[ "${HELIX_REAL_MODEL:-false}" == true ]]; then
  creator_log="$creator_out/$creator_serial-installer-model.log"
  "$creator_adb" -s "$creator_serial" shell am instrument -w -r \
    -e class com.hilex.app.SkillInstallerModelDeviceTest -e skillInstallerModel true \
    "$consumer_runner" | tee "$creator_log"
python3 "$creator_root/scripts/instrumentation_junit.py" "$creator_log"
  ! rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$creator_log"
fi
