"""Source import guards for the currently migrated Agent boundaries.

These supplement Gradle compilation; they do not prove runtime/IPC isolation.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]


def forbidden_imports(directory, prefixes):
    violations = []
    sources = list((ROOT / directory).rglob('*.kt'))
    if not sources:
        raise AssertionError(f'No sources checked in {directory}')
    for path in sources:
        for line_number, line in enumerate(path.read_text().splitlines(), 1):
            match = re.match(r'\s*import\s+([\w.]+)', line)
            if match and any(match.group(1).startswith(prefix) for prefix in prefixes):
                violations.append(f'{path.relative_to(ROOT)}:{line_number}: {line.strip()}')
    return violations


class AgentLayerBoundariesTest(unittest.TestCase):
    def test_agent_engine_does_not_import_host_or_room(self):
        self.assertEqual([], forbidden_imports(
            'core/agent/src/main/kotlin',
            ('android.', 'androidx.', 'com.hilex.app.', 'com.hilex.core.storage.',
             'com.hilex.tools.', 'com.hilex.runtime.', 'com.hilex.extensions.'),
        ))

    def test_plugin_content_does_not_import_app_or_orchestration(self):
        self.assertEqual([], forbidden_imports(
            'extensions/plugin/src/main/kotlin',
            ('com.hilex.app.', 'com.hilex.core.agent.'),
        ))

    def test_migrated_context_mapping_does_not_import_presentation(self):
        self.assertEqual([], forbidden_imports(
            'app/src/main/kotlin/com/hilex/app/application/context',
            ('androidx.compose.', 'com.hilex.app.chat.', 'com.hilex.app.ui.',
             'com.hilex.app.infrastructure.'),
        ))
        for name in ('PromptContentContributions', 'PromptEnvironmentSections', 'SystemPromptContext'):
            self.assertFalse((ROOT / f'app/src/main/kotlin/com/hilex/app/chat/{name}.kt').exists())

    def test_application_commands_have_no_presentation_imports_or_legacy_aliases(self):
        self.assertEqual([], forbidden_imports(
            'app/src/main/kotlin/com/hilex/app/application/agent',
            ('androidx.compose.', 'com.hilex.app.chat.', 'com.hilex.app.ui.', 'com.hilex.app.R'),
        ))
        for name in ('GoalContinuationDriver', 'GoalRoundAllowance', 'GoalRunCoordinator',
                     'TurnInputFingerprint', 'TurnSessionResolver'):
            self.assertFalse((ROOT / f'app/src/main/kotlin/com/hilex/app/chat/{name}.kt').exists())

    def test_tool_application_has_no_presentation_imports(self):
        self.assertEqual([], forbidden_imports(
            'app/src/main/kotlin/com/hilex/app/application/tools',
            ('androidx.compose.', 'com.hilex.app.chat.', 'com.hilex.app.ui.',
             'com.hilex.app.R', 'com.hilex.app.approval.ApprovalCard',
             'com.hilex.app.approval.ApprovalUiMapper'),
        ))

    def test_application_facts_and_commands_do_not_reference_storage_adapters(self):
        # Check fully qualified uses as well as imports: an inline constructor must not
        # bypass the port boundary. Production adapters belong in infrastructure.
        for area in ('agent', 'tools', 'context'):
            directory = ROOT / f'app/src/main/kotlin/com/hilex/app/application/{area}'
            sources = list(directory.rglob('*.kt'))
            self.assertTrue(sources)
            for path in sources:
                with self.subTest(path=str(path.relative_to(ROOT))):
                    source = path.read_text()
                    self.assertNotRegex(source, r'com\.hilex\.core\.storage\.')
                    self.assertNotRegex(source, r'com\.hilex\.app\.infrastructure\.')

    def test_round_and_cancellation_have_no_retired_forwarding_paths(self):
        for name in ('TurnCoordinator', 'RoomTurnJournal'):
            self.assertFalse((ROOT / f'app/src/main/kotlin/com/hilex/app/agent/{name}.kt').exists())
        execution = (ROOT / 'tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolExecution.kt').read_text()
        self.assertNotIn('interface CancelSignal', execution)
        self.assertNotIn('object NoCancellation', execution)
        self.assertTrue((ROOT / 'core/model/src/main/kotlin/com/hilex/core/model/CancelSignal.kt').is_file())

    def test_lifecycle_and_stop_are_not_host_facades(self):
        for name in ('TurnEngine', 'TurnExecutionDriver', 'TurnLiveRegistry', 'TurnLaunchGate', 'TurnObservationHub'):
            self.assertFalse((ROOT / f'app/src/main/kotlin/com/hilex/app/engine/{name}.kt').exists())
            self.assertTrue((ROOT / f'core/agent/src/main/kotlin/com/hilex/core/agent/runtime/{name}.kt').exists())
        self.assertFalse((ROOT / 'app/src/main/kotlin/com/hilex/app/application/agent/StopTurnCommandHandler.kt').exists())
        self.assertTrue((ROOT / 'core/agent/src/main/kotlin/com/hilex/core/agent/runtime/StopTurnCommandHandler.kt').exists())
        admission = (ROOT / 'app/src/main/kotlin/com/hilex/app/infrastructure/agent/TurnAdmission.kt').read_text()
        self.assertNotIn('freshGuard:', admission)
        self.assertNotIn('resolveGoal:', admission)
        self.assertNotIn('typealias', admission)

    def test_live_goal_eligibility_does_not_persist_budget_state(self):
        source = (ROOT / 'app/src/main/kotlin/com/hilex/app/application/agent/GoalContinuationDriver.kt').read_text()
        self.assertNotIn('blockIfExhausted(', source)
        self.assertNotIn('withTransaction', source)

    def test_migrated_goal_and_settlement_seams_do_not_import_storage(self):
        for relative in (
            'application/agent/GoalContinuationDriver.kt',
            'application/agent/GoalContinuationFacts.kt',
            'application/tools/ToolSettlement.kt',
            'application/tools/ToolSettlementStore.kt',
        ):
            source = (ROOT / 'app/src/main/kotlin/com/hilex/app' / relative).read_text()
            self.assertNotRegex(source, r'import com\.hilex\.core\.storage\.')
            self.assertNotIn('withTransaction', source)
