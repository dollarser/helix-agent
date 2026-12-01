#!/usr/bin/env bash
set -euo pipefail

readonly project_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [[ -z "${JAVA_HOME:-}" ]] && command -v brew >/dev/null 2>&1; then
    readonly homebrew_jdk="$(brew --prefix openjdk@17 2>/dev/null)/libexec/openjdk.jdk/Contents/Home"
    if [[ -x "$homebrew_jdk/bin/java" ]]; then
        export JAVA_HOME="$homebrew_jdk"
    fi
fi

readonly consumer_apk="$project_root/app/build/outputs/apk/consumer/debug/app-consumer-debug.apk"
readonly developer_apk="$project_root/app/build/outputs/apk/developer/debug/app-developer-debug.apk"
readonly sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
readonly apkanalyzer_bin="$sdk_root/cmdline-tools/latest/bin/apkanalyzer"

readonly helper_provider="com.helix.app.automation.adb.AdbHelperProvider"
if [[ "${1:-}" == "--helper-release-boundary" ]]; then
    python3 - "$apkanalyzer_bin" "$project_root" <<'PYTHON'
import subprocess, sys, xml.etree.ElementTree as ET
from pathlib import Path
analyzer, root = sys.argv[1:]
android = "{http://schemas.android.com/apk/res/android}"
provider = "com.helix.app.automation.adb.AdbHelperProvider"
main = "com.helix.app.automation.adb.AdbHelperMain"
for channel in ("consumer", "developer"):
    apk = Path(root) / f"app/build/outputs/apk/{channel}/release/app-{channel}-release-unsigned.apk"
    manifest = ET.fromstring(subprocess.check_output([analyzer, "manifest", "print", str(apk)], text=True))
    app = manifest.find("application")
    assert app is not None and app.get(android + "debuggable", "false") == "false"
    entries = [p for p in app.findall("provider") if p.get(android + "name") == provider]
    if channel == "consumer":
        assert not entries, "Standard must not expose an unavailable Advanced backend"
    else:
        assert len(entries) == 1
        entry = entries[0]
        assert entry.get(android + "authorities") == "com.helix.agent.developer.adb-helper"
        assert entry.get(android + "exported") == "true"
        assert entry.get(android + "permission") == "android.permission.INTERACT_ACROSS_USERS_FULL"
        subprocess.run([analyzer, "dex", "code", "--class", main, "--method", "main([Ljava/lang/String;)V", str(apk)],
                       check=True, stdout=subprocess.DEVNULL)
print("Advanced non-debuggable helper entry and protected Provider verified; Standard excluded.")
PYTHON
    exit 0
fi
[[ "$#" == 0 ]] || { printf 'Usage: %s [--helper-release-boundary]\n' "$0" >&2; exit 2; }

for required_file in "$consumer_apk" "$developer_apk" "$apkanalyzer_bin"; do
    if [[ ! -e "$required_file" ]]; then
        printf 'Missing required artifact: %s\n' "$required_file" >&2
        exit 1
    fi
done

assert_application_id() {
    local apk="$1"
    local expected="$2"
    local actual
    actual="$($apkanalyzer_bin manifest application-id "$apk")"
    if [[ "$actual" != "$expected" ]]; then
        printf 'Unexpected applicationId for %s: expected %s, got %s\n' "$apk" "$expected" "$actual" >&2
        exit 1
    fi
}

assert_application_id "$consumer_apk" "com.helix.agent"
assert_application_id "$developer_apk" "com.helix.agent.developer"
# Both installed channels must be able to request the same platform grant. Check the
# packaged manifests, not permission-name strings (the latter also occur in tool code).
python3 - "$apkanalyzer_bin" "$consumer_apk" "$developer_apk" <<'PYTHON'
import subprocess, sys, xml.etree.ElementTree as ET
android = "{http://schemas.android.com/apk/res/android}"
for apk in sys.argv[2:]:
    manifest = ET.fromstring(subprocess.check_output([sys.argv[1], "manifest", "print", apk], text=True))
    permissions = manifest.findall("uses-permission")
    for name, limit in (("MANAGE_EXTERNAL_STORAGE", None), ("READ_EXTERNAL_STORAGE", "29"), ("WRITE_EXTERNAL_STORAGE", "29")):
        entries = [p for p in permissions if p.get(android + "name") == "android.permission." + name]
        assert len(entries) == 1 and entries[0].get(android + "maxSdkVersion") == limit, (apk, name, limit)
    assert manifest.find("application").get(android + "requestLegacyExternalStorage") == "true", apk
PYTHON
python3 "$project_root/scripts/prepare-asr-download-assets.py" --apk "$consumer_apk" --apk "$developer_apk"

readonly developer_markers=(
    HELIX_DEVELOPER_ONLY_APP
    HELIX_DEVELOPER_ONLY_AUTOMATION
    HELIX_DEVELOPER_ONLY_ROOT
    HELIX_DEVELOPER_ONLY_PROOT_CLIENT
    HELIX_DEVELOPER_ONLY_CLI_CLIENT
)

consumer_strings="$(
    {
        unzip -p "$consumer_apk" 'classes*.dex' 2>/dev/null
        # resources.arsc is scanned symmetrically with the developer APK: a marker smuggled
        # into consumer resources (not just dex) must also fail this gate.
        unzip -p "$consumer_apk" resources.arsc 2>/dev/null
        "$apkanalyzer_bin" manifest print "$consumer_apk"
    } | strings
)"
developer_strings="$(
    {
        unzip -p "$developer_apk" 'classes*.dex' 2>/dev/null
        unzip -p "$developer_apk" resources.arsc 2>/dev/null
        "$apkanalyzer_bin" manifest print "$developer_apk"
    } | strings
)"

if grep -Fq "$helper_provider" <<<"$consumer_strings" || ! grep -Fq "$helper_provider" <<<"$developer_strings"; then
    printf 'Computer helper provider must exist only in Advanced.\n' >&2
    exit 1
fi

for marker in "${developer_markers[@]}"; do
    if grep -Fq "$marker" <<<"$consumer_strings"; then
        printf 'Consumer APK contains developer-only marker: %s\n' "$marker" >&2
        exit 1
    fi
    if ! grep -Fq "$marker" <<<"$developer_strings"; then
        printf 'Developer APK is missing marker: %s\n' "$marker" >&2
        exit 1
    fi
done

# HXA-096: the developer APK may expose the five high-level Root reads, but arbitrary
# root.exec is intentionally not implemented and must not silently enter the model registry.
if grep -Fq 'root.exec' <<<"$developer_strings"; then
    printf 'Developer APK unexpectedly contains root.exec\n' >&2
    exit 1
fi

consumer_dependencies="$("$project_root/gradlew" -q :app:dependencies --configuration consumerDebugRuntimeClasspath)"
developer_dependencies="$("$project_root/gradlew" -q :app:dependencies --configuration developerDebugRuntimeClasspath)"

readonly developer_projects=(
    tools:device-access
    extensions:mobile-use
    tools:root
    runtime:proot-client
    runtime:cli-client
    runtime:cli-app
    runtime:proot-app
    runtime:terminal-renderer
)

for dependency in "${developer_projects[@]}"; do
    if grep -Fq "project :$dependency" <<<"$consumer_dependencies"; then
        printf 'Consumer dependency graph contains developer-only project: %s\n' "$dependency" >&2
        exit 1
    fi
    if ! grep -Fq "project :$dependency" <<<"$developer_dependencies"; then
        printf 'Developer dependency graph is missing project: %s\n' "$dependency" >&2
        exit 1
    fi
done

python3 "$project_root/scripts/verify-integrated-runtime-apks.py"

printf 'Variant boundary verification passed.\n'
