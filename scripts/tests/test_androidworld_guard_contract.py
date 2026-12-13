"""Host source invariants; not a substitute for emulator behavior acceptance."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
EVAL = ROOT / 'app/src/androidTestDeveloper/kotlin/com/hilex/app/eval'


class AndroidWorldGuardContract(unittest.TestCase):
    def source(self, name):
        return (EVAL / name).read_text()

    def test_real_model_sessions_use_the_built_in_provider(self):
        for name in ('AndroidWorldPilot', 'AndroidWorldRemaining', 'AndroidWorldGuardRetest',
                     'AndroidWorldApprovalRetest', 'AndroidWorldApi33Browser',
                     'AndroidWorldApi33BrowserSafeEvidence', 'BfclPilot', 'BfclFullAccess'):
            with self.subTest(name=name):
                source = self.source(name + 'DeviceTest.kt')
                if name.startswith('AndroidWorld'):
                    self.assertIn('fun executeOfficialGoal() = runAndroidWorldGoal()', source)
                    source = self.source('AndroidWorldApi33BrowserSafeEvidenceDeviceTest.kt')
                self.assertIn('val provider = builtInEvaluationProvider()', source)
                self.assertIn('private val model = BuiltInModel.MODEL_ID', source)
                self.assertRegex(source, r'chatService\.createSession\([^\n]+, provider, model\)')
                self.assertNotIn('providerService.delete(', source)
                self.assertNotIn('providerService.create(', source)

    def test_existing_grant_binds_before_scoped_reconnect(self):
        source = self.source('AndroidWorldApi33BrowserSafeEvidenceDeviceTest.kt')
        self.assertLess(source.index('Helix Accessibility was not already granted'),
                        source.index('val initialBindDeadline'))
        self.assertLess(source.index('val initialBindDeadline'), source.index('serviceRestarted = true'))
        self.assertIn('FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES', source)
        self.assertIn('GrantedAccessibilityReconnect.awaitRemoved(', source)
        self.assertIn('settings put secure accessibility_enabled 1', source)
        self.assertRegex(source, r'finally\s*\{\s*writeServices\(ui, services\)')

    def test_pending_framework_binding_is_not_mistaken_for_absent_bound_service(self):
        source = self.source('GrantedAccessibilityReconnect.kt')
        self.assertIn('frameworkBindingCleared(frameworkState(), component)', source)
        self.assertIn('Binding services:', source)
        self.assertIn('bindings.isNotEmpty()', source)
        self.assertIn('host recovery and non-restarting instrumentation required', source)


if __name__ == '__main__':
    unittest.main()
