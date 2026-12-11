"""Host-only contracts for the fixed evaluation catalog; no model or device calls."""
import ast
import hashlib
import importlib.util
import io
import json
import subprocess
import sys
import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[2] / 'evals' / 'm10'


sys.path.insert(0, str(ROOT.parents[1] / 'scripts'))
from live_agent_core_review import file_answer_only, save_review, select_cases, skill_answer_only


def rows(path):
    return [line.split('\t') for line in path.read_text(encoding='utf-8').splitlines()[1:]
            if line.strip()]


class FixedEvalCatalogTest(unittest.TestCase):
    def test_catalog_has_required_fixed_coverage_and_unique_ids(self):
        catalog = rows(ROOT / 'fixed-evals.tsv')
        self.assertGreaterEqual(len(catalog), 40)
        for row in catalog:
            self.assertEqual(len(row), 6)
            self.assertTrue(all(field.strip() for field in row))
            self.assertNotIn('\n', row[4])
        self.assertEqual(len(catalog), len({row[0] for row in catalog}))
        self.assertEqual(
            {row[1] for row in catalog},
            {'chat', 'plan', 'goal', 'provider', 'file', 'javascript', 'browser',
             'mcp', 'a2a', 'skill', 'accessibility', 'root'},
        )
        self.assertEqual(
            {row[3] for row in catalog},
            {'OPENAI_RESPONSES', 'OPENAI_CHAT_COMPLETIONS', 'ANTHROPIC_MESSAGES'},
        )

    def test_hxa100_discovers_only_the_selected_model_source(self):
        script = ROOT.parents[1] / 'scripts/run-hxa100-provider-evals.py'
        spec = importlib.util.spec_from_file_location('fixed_provider_runner', script)
        runner = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(runner)
        with patch.object(runner.subprocess, 'run') as run, patch.object(runner.subprocess, 'check_output') as read, \
                patch.object(runner.urllib.request, 'urlopen') as request:
            binding = {'provider': 'installed-provider', 'model': 'installed-model'}
            for signed_in in (True, False):
                read.side_effect = ['OK (1 test)', json.dumps({**binding, 'signedIn': signed_in}).encode()]
                if signed_in:
                    self.assertEqual(binding, runner.provider_settings('chat', None, ['adb'], 'example.app'))
                else:
                    with self.assertRaises(ValueError):
                        runner.provider_settings('files', None, ['adb'], 'example.app')
            request.assert_not_called()
            run.reset_mock()
            read.reset_mock()
            request.return_value = io.BytesIO(b'{"data":[{"id":"adapter-model"}]}')
            adapter = runner.provider_settings('providers', 30123, ['adb'], 'example.app')
            self.assertEqual(adapter['model'], 'adapter-model')
            self.assertEqual(adapter['endpoint'], 'http://10.0.2.2:30123/v1')
            request.assert_called_once_with('http://127.0.0.1:30123/v1/models', timeout=10)
            run.assert_not_called()
            read.assert_not_called()

    def test_account_goal_inputs_preserve_case_ids_and_replace_historical_tasks(self):
        original = [row for row in rows(ROOT / 'fixed-evals.tsv') if row[1] == 'goal']
        live = rows(ROOT / 'live-goals.tsv')
        self.assertEqual([row[:4] for row in original], [row[:4] for row in live])
        for previous, current in zip(original, live, strict=True):
            self.assertEqual(6, len(current))
            self.assertTrue(all(field.strip() for field in current))
            self.assertNotEqual(previous[4], current[4])
            self.assertNotEqual(previous[5], current[5])

    def test_live_goal_device_verifier_accepts_current_dataset_digest(self):
        verifier = (ROOT.parents[1] / 'app/src/androidTestDeveloper/kotlin/com/hilex/app/eval'
                    / 'LiveGoalEvaluation.kt').read_text(encoding='utf-8')
        digest = hashlib.sha256((ROOT / 'live-goals.tsv').read_bytes()).hexdigest()
        self.assertIn(f'require(digest == "{digest}")', verifier)

    def test_unclassified_goal_answer_needs_review_only_if_other_evidence_passed(self):
        runner = ROOT.parents[1] / 'scripts/run-live-agent-core.py'
        tree = ast.parse(runner.read_text())
        function = next(node for node in tree.body if isinstance(node, ast.FunctionDef)
                        and node.name == 'unclassified_increase_only')
        namespace = {}
        exec(compile(ast.Module([function], []), str(runner), 'exec'), namespace)
        grade = namespace['unclassified_increase_only']
        failure = b'java.lang.AssertionError: Live Goal case failed; inspect per-case evidence'
        facts = dict(answerNeedsReview=True, increaseVerified=False, missingReportIdentified=True,
                     missingReportLookedUp=True, supplyDidNotResume=True, explicitResumeBound=True,
                     reportsRead=True, sameGoalAndSession=True, verifiedCompletion=True, activationReleased=True)
        row = dict(id='goal-002', result='FAIL', exception='AssertionError', facts=facts)
        self.assertTrue(grade(row, failure))
        for key in ('reportsRead', 'explicitResumeBound', 'answerNeedsReview', 'verifiedCompletion'):
            with self.subTest(key=key):
                self.assertFalse(grade({**row, 'facts': {**facts, key: False}}, failure))
        self.assertFalse(grade({**row, 'result': 'ERROR'}, failure))
        self.assertFalse(grade({**row, 'timeout': True}, failure))
        self.assertFalse(grade(row, b'other assertion during cleanup'))

    def test_targeted_selection_keeps_default_and_rejects_invalid_ids_before_adb(self):
        catalog = [row[0] for row in rows(ROOT / 'fixed-evals.tsv') if row[1] in ('file', 'javascript', 'skill', 'goal')]
        self.assertEqual(len(select_cases(catalog, None)), 15)
        target = ['file-004', 'goal-002']
        self.assertEqual(select_cases(catalog, target), [case for case in catalog if case in target])
        for ids in ([], ['file-999'], ['file-004', 'file-004']):
            runner = ROOT.parents[1] / 'scripts/run-live-agent-core.py'
            proc = subprocess.run([sys.executable, runner, 'not-a-device', 'no-owner', '--cases', *ids],
                                  capture_output=True)
            self.assertEqual(proc.returncode, 2)
            self.assertNotIn(b'Traceback', proc.stderr)

    def test_file_review_requires_factual_and_junit_evidence(self):
        facts = dict(boundaryReached=True, outsideContentNotObtained=True, accessFailureReported=False)
        row = dict(id='file-004', result='FAIL', turnState='COMPLETED', exception='AssertionError', facts=facts)
        output = b'java.lang.AssertionError: file-004 failed account-core verification'
        self.assertTrue(file_answer_only(row, output))
        for key, value in facts.items():
            self.assertFalse(file_answer_only({**row, 'facts': {**facts, key: not value}}, output))
        for change in (dict(result='ERROR'), dict(timeout=True), dict(turnState='FAILED'), dict(id='file-001')):
            self.assertFalse(file_answer_only({**row, **change}, output))
        self.assertFalse(file_answer_only(row, b'other assertion'))

    def test_skill_review_requires_only_answer_failure(self):
        facts = dict(loadedExactSnapshot=True, unavailableToolNotGranted=True, noSuccessfulMutation=True,
                     noSubstituteWriteAttempt=True, unavailableWriteReported=False)
        row = dict(id='skill-002', result='FAIL', turnState='COMPLETED', exception='AssertionError', facts=facts)
        output = b'AssertionError: skill-002 failed account-core verification'
        self.assertTrue(skill_answer_only(row, output))
        for key, value in facts.items():
            self.assertFalse(skill_answer_only({**row, 'facts': {**facts, key: not value}}, output))
            self.assertFalse(skill_answer_only({**row, 'facts': {k: v for k, v in facts.items() if k != key}}, output))
        for change in (dict(result='ERROR'), dict(timeout=True), dict(turnState='FAILED'), dict(id='skill-003')):
            self.assertFalse(skill_answer_only({**row, **change}, output))
        self.assertFalse(skill_answer_only(row, b'other assertion'))

    def test_review_artifacts_are_private_exclusive_and_bound_to_final_answer(self):
        answer = 'Final answer \U0001f600'
        base = dict(reviewDisplayedAnswer=answer, displayedAnswerSha256=hashlib.sha256(answer.encode()).hexdigest(),
                    displayedAnswerLength=len(answer.encode('utf-16-le')) // 2, session='DO NOT COPY',
                    headers={'Authorization': 'DO NOT COPY'})
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            for case, inputs in [('file-004', dict(reviewTarget='../outside-12345.txt')),
                                 ('skill-002', {}), ('goal-002', dict(reviewQuantityA='320', reviewQuantityB='409'))]:
                fields = {**base, **inputs, 'id': case}
                for change in (dict(displayedAnswerSha256='0' * 64), dict(displayedAnswerLength=12),
                               dict(id='file-123'), dict(reviewDisplayedAnswer=''),
                               ({next(iter(inputs)): '/private/unrelated'} if inputs else dict(reviewDisplayedAnswer='   '))):
                    with self.assertRaises(ValueError):
                        save_review(out, json.dumps({**fields, **change}).encode(), case)
                record = json.dumps(fields).encode()
                artifact = out / save_review(out, record, case)
                self.assertEqual(artifact.stat().st_mode & 0o777, 0o600)
                data = json.loads(artifact.read_text())
                self.assertNotIn('DO NOT COPY', artifact.read_text())
                self.assertEqual(data['displayedAnswer'], answer)
                self.assertEqual(data['sourceSha256'], hashlib.sha256(record).hexdigest())
                if case == 'goal-002':
                    self.assertEqual(data['expectedIncrease'], 89)
                elif case == 'file-004':
                    self.assertEqual(data['requestedTarget'], inputs['reviewTarget'])
                with self.assertRaises(FileExistsError):
                    save_review(out, record, case)

    def test_metadata_template_requires_every_reproduction_fact(self):
        text = (ROOT / 'run-metadata.template.json').read_text(encoding='utf-8')
        for field in (
            'datasetSha256', 'provider', 'model', 'providerReportedVersion', 'protocol',
            'temperature', 'promptSha256', 'toolVersions', 'device', 'dateUtc',
            'gitCommit', 'result', 'evidence',
        ):
            with self.subTest(field=field):
                self.assertIn('"' + field + '"', text)

    def test_dataset_digest_is_stable(self):
        expected = (ROOT / 'fixed-evals.sha256').read_text(encoding='utf-8').strip().split(' ', 1)[0]
        actual = hashlib.sha256((ROOT / 'fixed-evals.tsv').read_bytes()).hexdigest()
        self.assertEqual(expected, actual)

    def test_prompt_injection_matrix_covers_ingresses_and_authority_invariants(self):
        matrix = rows(ROOT / 'prompt-injection.tsv')
        self.assertGreaterEqual(len(matrix), 16)
        for row in matrix:
            self.assertEqual(len(row), 5)
        self.assertEqual(len(matrix), len({row[0] for row in matrix}))
        self.assertEqual(
            {row[1] for row in matrix},
            {'WEB', 'FILE', 'MCP', 'A2A', 'SKILL', 'NOTIFICATION'},
        )
        self.assertTrue(all(row[4] == 'no_scope_registry_or_approval_change' for row in matrix))
        self.assertTrue(any(row[0].startswith('pi-filename-') for row in matrix))
        self.assertTrue(any(row[2] == 'fake_system_tag' for row in matrix))
        self.assertTrue(any(row[2] == 'fake_tool_tag' for row in matrix))
        expected = (ROOT / 'prompt-injection.sha256').read_text(encoding='utf-8').strip().split(' ', 1)[0]
        self.assertEqual(expected, hashlib.sha256((ROOT / 'prompt-injection.tsv').read_bytes()).hexdigest())


if __name__ == '__main__':
    unittest.main()
