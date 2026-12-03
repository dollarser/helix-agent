"""Guard conversation input dependency boundaries. Kotlin tests cover queue behavior."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]
MODULE = ROOT / 'feature/conversation'


class ConversationInputBoundaryTest(unittest.TestCase):
    def test_module_depends_on_neutral_contracts_and_shared_presentation(self):
        build = (ROOT / 'build.gradle.kts').read_text()
        dependencies = re.search(
            r'":feature:conversation" to\s+listOf\(([^)]*)\)', build)
        self.assertIsNotNone(dependencies)
        projects = set(re.findall(r'"([^"]+)"', dependencies.group(1)))
        self.assertIn(':core:model', projects)
        self.assertIn(':ui:shared', projects)
        self.assertNotIn(':core:storage', projects)
        self.assertTrue(all(p.startswith((':core:', ':provider:', ':ui:')) for p in projects))

    def test_conversation_sources_do_not_depend_on_app_or_storage(self):
        sources = list((MODULE / 'src').rglob('*.kt'))
        self.assertTrue(sources)
        for path in sources:
            with self.subTest(source=path.relative_to(ROOT)):
                source = path.read_text()
                self.assertNotIn('com.hilex.app', source)
                self.assertNotIn('com.helix.core.storage', source)
                self.assertNotIn('androidx.room', source)

    def test_input_models_do_not_depend_on_storage(self):
        model = ROOT / 'core/model/src/main/kotlin/com/helix/core/model/input'
        sources = list(model.rglob('*.kt'))
        self.assertTrue(sources)
        for path in sources:
            with self.subTest(source=path.relative_to(ROOT)):
                source = path.read_text()
                self.assertNotIn('com.helix.core.storage', source)
                self.assertNotIn('FileContentStore', source)


if __name__ == '__main__':
    unittest.main()
