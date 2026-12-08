#!/usr/bin/env bash
set -euo pipefail
creator_serial="${1:?Usage: bash scripts/accept-hxa-150-mcp-installer.sh <dedicated-serial>}"
creator_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
creator_adb="${ANDROID_HOME:?Set ANDROID_HOME}/platform-tools/adb"
creator_out="$creator_root/build/skill-authoring"
mkdir -p "$creator_out"
consumer_pkg="$(python3 "$creator_root/scripts/candidate_identity.py" consumer)"
consumer_runner="${consumer_pkg}.test/com.hilex.app.HelixAndroidJUnitRunner"
"$creator_adb" -s "$creator_serial" install -r "$creator_root/app/build/outputs/apk/consumer/debug/app-consumer-debug.apk"
"$creator_adb" -s "$creator_serial" install -r "$creator_root/app/build/outputs/apk/androidTest/consumer/debug/app-consumer-debug-androidTest.apk"
creator_log="$creator_out/$creator_serial-mcp-installer-native.log"
"$creator_adb" -s "$creator_serial" shell am instrument -w -r \
  -e class com.hilex.app.ConnectorInstallationDeviceTest \
  "$consumer_runner" | tee "$creator_log"
python3 "$creator_root/scripts/instrumentation_junit.py" "$creator_log"
! rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$creator_log"
creator_log="$creator_out/$creator_serial-mcp-installer-ui.log"
"$creator_adb" -s "$creator_serial" shell am instrument -w -r \
  -e class com.hilex.app.ui.ConnectorInstallationUiTest \
  "$consumer_runner" | tee "$creator_log"
python3 "$creator_root/scripts/instrumentation_junit.py" "$creator_log"
! rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$creator_log"
creator_log="$creator_out/$creator_serial-mcp-lifecycle.log"
"$creator_adb" -s "$creator_serial" shell am instrument -w -r \
  -e class com.hilex.app.connector.ConnectorDeviceTest,com.hilex.app.connector.ConnectorUiDeviceTest \
  "$consumer_runner" | tee "$creator_log"
python3 "$creator_root/scripts/instrumentation_junit.py" "$creator_log"
! rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$creator_log"
developer_pkg="$(python3 "$creator_root/scripts/candidate_identity.py" developer)"
developer_runner="${developer_pkg}.test/com.hilex.app.HelixAndroidJUnitRunner"
"$creator_adb" -s "$creator_serial" install -r "$creator_root/app/build/outputs/apk/developer/debug/app-developer-debug.apk"
"$creator_adb" -s "$creator_serial" install -r "$creator_root/app/build/outputs/apk/androidTest/developer/debug/app-developer-debug-androidTest.apk"
creator_log="$creator_out/$creator_serial-mcp-loopback.log"
"$creator_adb" -s "$creator_serial" shell am instrument -w -r \
  -e class com.hilex.app.mcp.McpAndroidSpikeDeviceTest \
  "$developer_runner" | tee "$creator_log"
python3 "$creator_root/scripts/instrumentation_junit.py" "$creator_log"
! rg 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_STATUS_CODE: -[234]' "$creator_log"
