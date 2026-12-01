#!/usr/bin/env bash
# New owned emulator per API; setup kills its own main process, verify checks the new PID.
set -euo pipefail
cd "$(dirname "$0")/../../.."
prefix="${1:?new evidence prefix}"
port="${2:-5678}"
phase="${3:-setup}"
case "$phase" in
  setup) stages=(--recovery-setup-class com.helix.app.proot.DetachedGoalRecoveryDeviceTest --instrument-arg recoveryPhase=verify) ;;
  prepare-running)
    export HELIX_HOST_JOB_MODE=goal
    stages=(--instrument-arg recoveryPhase=prepare-running --after-script scripts/debug/2026-09-20/run-ordinary-host-job.py) ;;
  *) printf 'Expected setup or prepare-running\n' >&2; exit 2 ;;
esac
case "${4:-all}" in
  all) ./scripts/check-all.sh --all; ./gradlew :app:assembleDeveloperDebugAndroidTest ;;
  --devices-only) ;; # Requires a successful host gate and unchanged APKs.
  *) exit 2 ;;
esac
for api in 29 36; do
  python3 scripts/run-owned-emulator.py --raw-results \
    --avd "HelixApkUpgrade_API${api}_20260918" --port "$port" --memory-mb 4096 --cores 4 \
    --apk app/build/outputs/apk/developer/debug/app-developer-debug.apk \
    --test-apk app/build/outputs/apk/androidTest/developer/debug/app-developer-debug-androidTest.apk \
    --runner com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner \
    "${stages[@]}" \
    --classes com.helix.app.proot.DetachedGoalRecoveryDeviceTest \
    --output "build/${prefix}-api${api}" --timeout 600
  port=$((port + 2))
done
python3 scripts/summarize-owned-runs.py "build/${prefix}-api29" "build/${prefix}-api36" --output "build/${prefix}-summary.json"
