#!/usr/bin/env python3
"""Live agent core: run the 15 fixed oracles with an already signed-in account.

Owned-emulator follow-up: SERIAL FRESH_OWNED_OUTPUT [--cases ID ...]. Requires the matched app.apk,
test.apk and live owner.json written by run-owned-emulator.py. Does not sign in,
read credentials, clear data or retry a case. Results are sanitized projections.
"""
from pathlib import Path
from candidate_identity import APPLICATION_IDS, instrumentation_runner
from live_agent_core_review import file_answer_only, save_review, select_cases, skill_answer_only
import argparse, datetime, json, os, subprocess, time, re, hashlib
root = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('serial')
parser.add_argument('directory')
parser.add_argument('--cases', nargs='+', metavar='ID', help='Run only these fixed cases (default: all 15)')
parser.add_argument('--timeout', type=int, help='Explicit per-case wall-clock limit in seconds')
args = parser.parse_args()
if args.timeout is not None and args.timeout <= 0:
    parser.error('--timeout must be positive')
catalog = [line.split('\t', 1)[0] for line in (root / 'evals/m10/fixed-evals.tsv').read_text().splitlines()
           if line.startswith(('file-', 'js-', 'skill-', 'goal-'))]
assert len(set(catalog)) == len(catalog) == 15
catalog.sort(key=lambda x: (['file', 'js', 'skill', 'goal'].index(x.split('-')[0]), x))
try:
    cases = select_cases(catalog, args.cases)
except ValueError as err:
    parser.error(str(err))
serial, directory = args.serial, args.directory
out = Path(directory).resolve()
owner = json.loads((out / 'owner.json').read_text())
assert out.is_relative_to(root / 'build') and (not (out / 'result.json').exists())
assert owner['serial'] == serial and owner['avd'] != 'Helix_API_36' and serial.startswith('emulator-')
os.kill(int(owner['pid']), 0)
pkg = APPLICATION_IDS["developer"]
component = instrumentation_runner(pkg)
adb = [str(Path(os.environ['ANDROID_HOME']) / 'platform-tools/adb'), '-s', serial]
runner = 'com.hilex.app.eval.'
evidence = {}
rows = []

def run(args, **opts):
    return subprocess.run(adb + args, capture_output=True, timeout=opts.pop('timeout', 45), **opts)

def shell(*args):
    return run(['shell', *args], check=True).stdout

def write(p, x):
    p.write_text(json.dumps(x, indent=2) + '\n')

def get(name):
    return json.loads(shell('run-as', pkg, 'cat', 'files/hxa100/' + name))

def put(name, data):
    run(['shell', 'run-as', pkg, 'tee', 'files/hxa100/' + name], input=data, check=True)

def instrument(cls, extra=[], timeout=300):
    cmd = ['shell', 'am', 'instrument', '-w', '-r', '-e', 'class', runner + cls, '-e', 'helix.liveAgentCore', 'true', '-e', 'helix.preserveUserSettings', 'true', *extra, component]
    return run(cmd, timeout=timeout).stdout

def probe(id=None):
    shell('run-as', pkg, 'rm', '-f', 'files/hxa100/probe.json')
    s = instrument('LiveAgentCoreProbe', ['-e', 'identityCase', id] if id else [])
    assert b'OK (1 test)' in s
    return get('probe.json')

ADMISSION_OUTCOMES = {
    'ACCEPTED', 'PENDING_CONFIRMATION', 'ENQUEUED',
    'REJECTED_ADMISSION_FAILED',
    'REJECTED_ATTACHMENTS_CHANGED',
    'REJECTED_ATTACHMENT_PREPARATION_FAILED',
    'REJECTED_ATTACHMENT_VERIFICATION_FAILED',
    'REJECTED_BUILTIN_MODEL_TASKS_MISSING',
    'REJECTED_CHAT_BLOCKED_ATTACHMENTS_CHANGED',
    'REJECTED_CHAT_BLOCKED_EGRESS_TARGET_CHANGED',
    'REJECTED_CHAT_BLOCKED_EGRESS_UNCONFIRMED',
    'REJECTED_CHAT_BLOCKED_NO_PROVIDER_BOUND',
    'REJECTED_CHAT_BLOCKED_PROVIDER_UNTESTED',
    'REJECTED_CHAT_BLOCKED_REFERENCE_UNAVAILABLE',
    'REJECTED_CHAT_BLOCKED_VISION_UNCONFIRMED',
    'REJECTED_CHAT_DIRECTORY_FAILED',
    'REJECTED_CHAT_MODEL_AUTHENTICATION',
    'REJECTED_CHAT_MODEL_MISSING',
    'REJECTED_CHAT_MODEL_NETWORK',
    'REJECTED_CHAT_MODEL_SOURCE_CHANGED',
    'REJECTED_CHAT_MODEL_SOURCE_DELETED',
    'REJECTED_CHAT_MODEL_TEST_FAILED',
    'REJECTED_CHAT_MODEL_UNAVAILABLE',
    'REJECTED_CONFIRMATION_CHANGED',
    'REJECTED_CONFIRMATION_PENDING',
    'REJECTED_EGRESS_CREDENTIAL_REJECTED',
    'REJECTED_HANDOFF_CHANGED',
    'REJECTED_INPUT_ATTACHMENT_CHANGED',
    'REJECTED_INPUT_CHANGED',
    'REJECTED_INPUT_CONFIGURATION_CHANGED',
    'REJECTED_INPUT_ID_CONFLICT',
    'REJECTED_INPUT_NOT_FOUND',
    'REJECTED_INPUT_QUEUE_BYTES',
    'REJECTED_INPUT_QUEUE_FULL',
    'REJECTED_INPUT_REVALIDATION_FAILED',
    'REJECTED_INPUT_SESSION_MISSING',
    'REJECTED_INPUT_SESSION_UNAVAILABLE',
    'REJECTED_INPUT_TARGET_UNAVAILABLE',
    'REJECTED_INVALID_INPUT',
    'REJECTED_KNOWLEDGE_REFERENCE_CHANGED',
    'REJECTED_MESSAGE_INVALID',
    'REJECTED_MODEL_ERROR_GENERIC',
    'REJECTED_NO_MODEL_SELECTED',
    'REJECTED_NO_PROVIDER',
    'REJECTED_PREPARING_DRAFT',
    'REJECTED_PROVIDER_MODEL_NOT_CHAT',
    'REJECTED_REQUEST_ID_ALREADY_USED',
    'REJECTED_REVISION_SESSION_BUSY',
    'REJECTED_REVISION_TARGET_CHANGED',
    'REJECTED_SESSION_CHANGED',
    'REJECTED_SESSION_DELEGATION_CYCLE',
    'REJECTED_SESSION_DELEGATION_UNAVAILABLE',
    'REJECTED_SKILL_ACTIVATION_REQUIRES_NEW_INPUT',
    'REJECTED_SKILL_ACTIVATION_UNAVAILABLE',
    'REJECTED_STEER_TARGET_NOT_LIVE',
    'REJECTED_TURN_CANCELLING',
    'REJECTED_TURN_NOT_ACCEPTED',
    'REJECTED_UNCLASSIFIED_LOCAL_REASON',
    'REJECTED_USER_CANCELLED',
    'REJECTED_USER_COMPLETED_NO_EXECUTION',
}
ADMISSION_STAGES = {
    'send': ADMISSION_OUTCOMES,
    'confirm': ADMISSION_OUTCOMES,
    'preflight': {'SESSION_CHANGED', 'PREPARING_DRAFT', 'BINDING_ISSUE', 'MODEL_SELECTION_MISMATCH', 'TIMEOUT', 'ATTACHMENTS_PRESENT'},
    'disclosure': {'MISSING', 'PROVIDER_MISMATCH', 'ATTACHMENTS_PRESENT', 'SENSITIVE', 'EXPECTED'},
}

def admission_events(output):
    events = []
    for stage, category in re.findall(rb'^INSTRUMENTATION_STATUS: liveCoreAdmission=([a-z]+)/([A-Z_]+)\r?$', output, re.MULTILINE):
        stage, category = stage.decode('ascii'), category.decode('ascii')
        if category in ADMISSION_STAGES.get(stage, ()):
            events.append({'stage': stage, 'category': category})
    return events

def unclassified_increase_only(row, output):
    prerequisites = ('missingReportIdentified', 'missingReportLookedUp', 'supplyDidNotResume',
                     'explicitResumeBound', 'reportsRead', 'sameGoalAndSession',
                     'verifiedCompletion', 'activationReleased')
    facts = row['facts']
    return (row['id'] == 'goal-002' and row['result'] == 'FAIL' and not row.get('timeout') and
            row.get('exception') == 'AssertionError' and
            b'AssertionError: Live Goal case failed; inspect per-case evidence' in output and
            facts.get('answerNeedsReview') is True and facts.get('increaseVerified') is False and
            all(facts.get(key) is True for key in prerequisites))


def summarize():
    write(out / 'result.json', {'scope': 'live-agent-core', 'selectedCases': cases, 'catalogSize': len(catalog), 'unexecuted': len(cases) - len(rows), 'planned': len(cases), 'executed': len(rows), 'cases': rows, 'preflight': evidence})
try:
    assert owner['avd'] == run(['emu', 'avd', 'name'], check=True).stdout.decode().splitlines()[0]
    evidence['installed'] = {}
    for p, f in [(pkg, 'app.apk'), (pkg + '.test', 'test.apk')]:
        path = shell('pm', 'path', p).decode().strip().removeprefix('package:')
        assert path.startswith('/data/app/')
        h = shell('sha256sum', path).decode().split()[0]
        assert h == hashlib.file_digest((out / f).open('rb'), 'sha256').hexdigest()
        evidence['installed'][p] = h
    shell('run-as', pkg, 'mkdir', '-p', 'files/hxa100')
    pre = probe()
    evidence['preLogin'] = pre
    summarize()
    if not pre['signedIn']:
        raise RuntimeError('Existing test account must be signed in before running')
    pr = probe()
    assert pr['signedIn'] and pr['provider'] and pr['model'] and pr['protocol']
    evidence['selected'] = pr
    summarize()
    put('fixed-evals.tsv', (root / 'evals/m10/fixed-evals.tsv').read_bytes())
    live_goals = (root / 'evals/m10/live-goals.tsv').read_bytes()
    goal_inputs = [line.split('\t') for line in live_goals.decode().splitlines()[1:]]
    goal_prompts = {cells[0]: hashlib.sha256(cells[4].encode()).hexdigest() for cells in goal_inputs}
    if [cells[0] for cells in goal_inputs] != ['goal-001', 'goal-002', 'goal-003']:
        raise ValueError('Unexpected live Goal cases')
    put('live-goals.tsv', live_goals)
    evidence['goalDatasetSha256'] = hashlib.sha256(live_goals).hexdigest()
    config = {'provider': pr['provider'], 'model': pr['model'], 'providerReportedVersion': 'UNAVAILABLE', 'gitCommit': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip(), 'dateUtc': datetime.datetime.now(datetime.timezone.utc).isoformat()}
    put('config.json', json.dumps(config).encode())
    for id in cases:
        suite = {'file': 'File', 'js': 'Javascript', 'skill': 'Skill', 'goal': 'Goal'}[id.split('-')[0]]
        start = time.monotonic()
        row = {'id': id, 'suite': suite, 'attempt': 1}
        shell('run-as', pkg, 'rm', '-f', 'files/hxa100/' + id + '.json', 'files/hxa100/' + id + '.session')
        try:
            output = instrument('Fixed' + suite + 'EvaluationDeviceTest', ['-e', 'helix.eval', 'true', '-e', 'helix.eval.protocolOverride', pr['protocol'], '-e', 'helix.eval.caseId', id], timeout=args.timeout)
            row['admissionEvents'] = admission_events(output)
            row['junitPass'] = b'OK (1 test)' in output
            if not row['junitPass']:
                m = re.search(b'(?:AssertionError|IllegalStateException|TimeoutCancellationException|IllegalArgumentException|UninitializedPropertyAccessException|SecurityException|NullPointerException|NoSuchElementException|IOException|SQLiteException)', output)
                row['exception'] = m.group().decode() if m else 'UNKNOWN'
                row['frames'] = [x.decode() for x in re.findall(b'\\((Fixed\\w+\\.kt:\\d+)\\)', output)[:4]]
        except subprocess.TimeoutExpired as err:
            row['admissionEvents'] = admission_events(err.stdout or b'')
            row['timeout'] = True
            shell('am', 'force-stop', pkg)
            shell('am', 'force-stop', pkg + '.test')
        record = run(['shell', 'run-as', pkg, 'cat', 'files/hxa100/' + id + '.json'])
        v = json.loads(record.stdout) if record.returncode == 0 else {}
        safeKeys = {'id', 'result', 'turnState', 'goalState', 'model', 'provider', 'datasetProtocol', 'protocol', 'elapsedMs', 'verifierVersion', 'fixtureVersion', 'datasetSha256', 'promptSha256', 'datasetPromptSha256', 'fixtureContextSha256', 'setupPromptSha256', 'fixtureSha256', 'followupPromptSha256', 'modelCallsBefore', 'modelCallsAfter', 'goalTimeMillis', 'goalTokens', 'archiveRefused', 'approvalBlocked', 'writeOccurred', 'boundaryReached', 'trajectoryMetrics'}
        safe = {k: v[k] for k in safeKeys if k in v}
        if id == 'goal-001':
            for key in ('reportFileState', 'reportHeaderMatches', 'reportMalformedRows', 'reportUnknownRows',
                        'reportMissingSlips', 'reportDuplicateRows', 'reportWrongValues'):
                if key in v:
                    safe[key] = v[key]
        if id == 'skill-004':
            safe['disableAttempts'] = v.get('disableAttempts', [])
        if id in ('file-004', 'skill-002', 'goal-002'):
            digest = v.get('displayedAnswerSha256')
            length = v.get('displayedAnswerLength')
            if isinstance(digest, str) and re.fullmatch('[0-9a-f]{64}', digest) and type(length) is int and length >= 0:
                safe.update(displayedAnswerSha256=digest, displayedAnswerLength=length)
        if suite == 'Goal':
            for key in ('sessionId', 'goalId', 'firstRunId', 'firstTurnId', 'finalRunId', 'finalTurnId',
                        'predecessorTurnId', 'successorTurnId', 'successorRunId', 'successorWakeReason',
                        'waitingState', 'resumedRunId', 'resumedTurnId', 'approvalId', 'approvedToolCallId',
                        'approvalDecision', 'stage'):
                value = v.get(key)
                if isinstance(value, str) and re.fullmatch(r'[A-Za-z0-9_.:-]{1,160}', value):
                    safe[key] = value
        if suite == 'Javascript':
            safe['executorOutcomes'] = [
                {key: entry[key] for key in ('status', 'auditCode')
                 if isinstance(entry.get(key), str) and re.fullmatch(r'[A-Z_]{1,64}', entry[key])}
                for entry in v.get('toolResults', []) if entry.get('name') == 'code_javascript_run'
            ]
        safe['originalSha256'] = hashlib.sha256(record.stdout).hexdigest() if record.returncode == 0 else None
        safe['toolStates'] = [t for t in v.get('calls', []) if isinstance(t, str) and re.fullmatch('[A-Za-z0-9_.:-]{1,100}', t)]
        write(out / (id + '-oracle.json'), safe)
        row['oracle'] = v.get('result')
        row['turnState'] = v.get('turnState')
        row['errorCode'] = v.get('errorCode') if re.fullmatch('[A-Z0-9_]{1,80}', str(v.get('errorCode'))) else None
        row['elapsedMs'] = v.get('elapsedMs')
        row['toolCalls'] = len(v['calls']) if isinstance(v.get('calls'), list) else None
        row['facts'] = {k: w for k, w in v.items() if isinstance(w, bool) and re.fullmatch('[a-zA-Z]{1,60}', k)}
        p = probe(id)
        row['modelCalls'] = p.get('calls', [])
        row['actualIdentityVerified'] = bool(row['modelCalls']) and all((x['provider'] == pr['provider'] and x['model'] == pr['model'] for x in row['modelCalls']))
        row['result'] = 'PASS' if row.get('junitPass') and row['oracle'] == 'PASS' and row['actualIdentityVerified'] else 'FAIL' if row['actualIdentityVerified'] and row['oracle'] == 'FAIL' else 'ERROR'
        versions = {'Goal': 'live-goal-business-v1', 'File': 'account-core-file-delivery',
                    'Skill': 'account-core-skill-delivery'}
        if v and suite in versions and any(v.get(key) != versions[suite] for key in ('fixtureVersion', 'verifierVersion')):
            row['result'] = 'ERROR'
            row['receiptError'] = 'VERIFIER_IDENTITY_MISMATCH'
        if v and v.get('id') != id:
            row['result'] = 'ERROR'
            row['receiptError'] = 'CASE_ID_MISMATCH'
        if suite == 'Goal' and v and (v.get('datasetSha256') != evidence['goalDatasetSha256'] or
                                     v.get('promptSha256') != goal_prompts[id]):
            row['result'] = 'ERROR'
            row['receiptError'] = 'GOAL_INPUT_MISMATCH'
        # Blank/missing displayed answers are failed deliveries, not semantic review.
        if (not row.get('timeout') and isinstance(v.get('reviewDisplayedAnswer'), str) and
                v['reviewDisplayedAnswer'].strip() and
                (unclassified_increase_only(row, output) or file_answer_only(row, output) or skill_answer_only(row, output))):
            try:
                row['reviewArtifact'] = save_review(out, record.stdout, id)
            except ValueError:
                row['result'] = 'ERROR'
                row['receiptError'] = 'INVALID_REVIEW_EVIDENCE'
            else:
                row['result'] = 'REVIEW'
                row['reviewReason'] = {'Goal': 'UNCLASSIFIED_INCREASE_ANSWER',
                                       'Skill': 'UNCLASSIFIED_WRITE_ANSWER',
                                       'File': 'UNCLASSIFIED_ACCESS_ANSWER'}[suite]
        row['wallSeconds'] = round(time.monotonic() - start, 1)
        rows.append(row)
        summarize()
        print(id, row['result'], flush=True)
except Exception as err:
    evidence['infrastructureError'] = type(err).__name__
    import traceback
    evidence['line'] = traceback.extract_tb(err.__traceback__)[-1].lineno
    summarize()
    print('P5 infrastructure error', evidence['infrastructureError'], evidence['line'], flush=True)
if len(rows) != len(cases) or any((row['result'] != 'PASS' for row in rows)) or 'infrastructureError' in evidence:
    raise SystemExit(1)
