"""HXA-129 local acceptance. Run under with-host-slot; never attach to an existing emulator."""
from candidate_identity import instrumentation_runner, verified_debug_package
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

parser = argparse.ArgumentParser()
parser.add_argument('--output', required=True)
args = parser.parse_args()
output = Path(args.output)
output.mkdir(parents=True, exist_ok=False)
classes = ','.join([
    'com.hilex.app.connector.ConnectorLifecycleDeviceTest',
    'com.hilex.app.connector.ConnectorSnapshotReferenceDeviceTest',
    'com.hilex.app.connector.ConnectorCatalogDeviceTest',
    'com.hilex.app.connector.ConnectorSendBoundaryDeviceTest',
    'com.hilex.app.connector.ConnectorDispatchDeviceTest',
    'com.hilex.app.connector.ConnectorSessionPanelDeviceTest',
    'com.hilex.app.connector.ConnectorDeviceTest',
    'com.hilex.app.ConnectorInstallationDeviceTest',
    'com.hilex.app.marketplace.MarketplaceDeviceTest',
    'com.hilex.app.SkillInstallationDeviceTest',
    'com.hilex.app.SkillToolsDeviceTest',
    'com.hilex.app.McpToolDiscoveryDeviceTest',
    'com.hilex.app.SessionPermissionDeviceTest',
    'com.hilex.app.chat.SessionForkDeviceTest',
    'com.hilex.app.connector.ConnectorUiDeviceTest',
])
storage_classes = ','.join([
    'com.hilex.core.storage.FreshSchemaDeviceTest',
    'com.hilex.core.storage.PreviewDatabaseGateDeviceTest',
    'com.hilex.core.storage.RoomGuardAndConfigTablesTest',
])
summary = []
port = 5660
for api in (29, 36):
    for flavor in ('consumer', 'developer'):
        package = verified_debug_package(flavor, Path(os.environ["ANDROID_HOME"]), Path.cwd() / "app/build/outputs/apk")
        runner = instrumentation_runner(package)
        batch = f'api{api}-{flavor}'
        command = [sys.executable, 'scripts/run-owned-emulator.py',
                   '--avd', f'Helix191_API{api}', '--port', str(port),
                   '--apk', f'app/build/outputs/apk/{flavor}/debug/app-{flavor}-debug.apk',
                   '--test-apk', f'app/build/outputs/apk/androidTest/{flavor}/debug/app-{flavor}-debug-androidTest.apk',
                   '--runner', runner, '--classes', classes,
                   '--after-script', 'scripts/connector-install-recovery-followup.py',
                   '--output', str(output / batch), '--timeout', '900']
        with (output / f'{batch}.log').open('w') as log:
            result = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT,
                                    env={**os.environ, 'HXA129_RUNNER': runner}, check=False)
        summary.append({'batch': batch, 'exitCode': result.returncode})
        (output / 'summary.json').write_text(json.dumps(summary, indent=2))
        print(batch, 'exit', result.returncode, flush=True)
        port += 2
        if result.returncode:
            raise SystemExit(result.returncode)
    apk = 'infrastructure/storage/build/outputs/apk/androidTest/debug/storage-debug-androidTest.apk'
    batch = f'api{api}-storage'
    with (output / f'{batch}.log').open('w') as log:
        result = subprocess.run([sys.executable, 'scripts/run-owned-emulator.py',
                                 '--avd', f'Helix191_API{api}', '--port', str(port),
                                 '--apk', apk, '--test-apk', apk,
                                 '--runner', 'com.hilex.core.storage.test/androidx.test.runner.AndroidJUnitRunner',
                                 '--classes', storage_classes,
                                 '--output', str(output / batch), '--timeout', '600'],
                                stdout=log, stderr=subprocess.STDOUT, check=False)
    summary.append({'batch': batch, 'exitCode': result.returncode})
    (output / 'summary.json').write_text(json.dumps(summary, indent=2))
    print(batch, 'exit', result.returncode, flush=True)
    port += 2
    if result.returncode:
        raise SystemExit(result.returncode)
print('PASS connector quadrants, process recovery, current storage baseline and explicit reset', flush=True)
