import os, subprocess, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from candidate_identity import APPLICATION_IDS, instrumentation_runner

flavor=sys.argv[1]
out=f'build/r1-api36-{flavor}-{sys.argv[2]}'
classes=['ApprovalFlowDeviceTest','ExecutionEffectBoundaryDeviceTest','McpToolDiscoveryDeviceTest','SessionPermissionDeviceTest','SkillToolsDeviceTest','a2a.A2aDiscoveryDeviceTest','chat.NativeJavascriptDeviceTest','chat.GoalContinuationDeviceTest','chat.ChatSubmissionReceiptDeviceTest']
if len(sys.argv) > 3:
    classes = sys.argv[3].split(',')
env=os.environ.copy();env['ANDROID_HOME']=str(Path.home()/'Library/Android/sdk')
pkg=APPLICATION_IDS[flavor]
cmd=[sys.executable,'scripts/run-owned-emulator.py','--avd','Helix_HXA229_Closeout_API36','--port','5560','--memory-mb','4096','--cores','2','--apk',f'app/build/outputs/apk/{flavor}/debug/app-{flavor}-debug.apk','--test-apk',f'app/build/outputs/apk/androidTest/{flavor}/debug/app-{flavor}-debug-androidTest.apk','--runner',instrumentation_runner(pkg),'--classes',','.join('com.hilex.app.'+c for c in classes),'--output',out,'--raw-results']
if flavor == 'developer':
    cmd[cmd.index('--port')+1] = os.environ.get('HELIX_R1_PORT', '5562')
    cmd += ['--after-script', 'scripts/debug/2026-09-28/run-p5-sglang-suites.py']
else:
    cmd.extend(['--clear-app-data', '--timeout', '1200'])
with open(out+'.log','w') as log: result=subprocess.run(cmd,env=env,stdout=log,stderr=subprocess.STDOUT)
print(out,result.returncode)
sys.exit(result.returncode)
