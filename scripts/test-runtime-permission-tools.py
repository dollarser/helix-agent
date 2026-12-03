"""Run the three permission tool tests twice on the installed Helix_API_36 Developer Debug fixture."""
from candidate_identity import ADVANCED, instrumentation_runner
import argparse
import os
import subprocess

from instrumentation_junit import require_passed


PACKAGE = ADVANCED
CLASS = 'com.hilex.app.deviceaccess.RuntimePermissionToolsDeviceTest'
METHODS = {
    'queriesReadLiveStateWithoutLaunchingAndroidUi',
    'runtimeGrantIsObservedThroughTheStatusTool',
    'repeatedCalendarDenialOpensSettingsOnlyWhenUserTaps',
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--adb', default=os.environ.get('ADB', 'adb'))
    args = parser.parse_args()

    def adb(*command, timeout=15):
        return subprocess.run([args.adb, '-s', args.serial, *command], check=True,
                              stdout=subprocess.PIPE, text=True, timeout=timeout).stdout.strip()

    if (adb('emu', 'avd', 'name').splitlines()[:1] != ['Helix_API_36'] or
            adb('shell', 'getprop', 'ro.build.version.sdk') != '36'):
        parser.error('The selected serial must be Helix_API_36 running Android API 36')
    adb('shell', 'run-as', PACKAGE, 'id')

    def rearm_permissions():
        for permission in ('android.permission.WRITE_CALENDAR', 'android.permission.RECORD_AUDIO'):
            adb('shell', 'pm', 'revoke', PACKAGE, permission)
            adb('shell', 'pm', 'clear-permission-flags', PACKAGE, permission, 'user-set', 'user-fixed')

    try:
        for attempt in range(1, 3):
            rearm_permissions()
            raw = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'runtimePermissionFixture', 'true',
                      '-e', 'helix.preserveUserSettings', 'true', '-e', 'class', CLASS,
                      instrumentation_runner(PACKAGE), timeout=240)
            print(raw, flush=True)
            if set(require_passed(raw)) != {(CLASS, method) for method in METHODS}:
                raise ValueError('Unexpected instrumentation methods')
            print(f'Round {attempt}: all three permission methods passed', flush=True)
    finally:
        rearm_permissions()


if __name__ == '__main__':
    main()
