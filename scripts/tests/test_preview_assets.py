import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

spec = importlib.util.spec_from_file_location("preview_assets", Path(__file__).parents[1] / "verify-preview-assets.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class PreviewAssetsTest(unittest.TestCase):
    def test_mermaid_rebuild_rejects_unverified_archive_before_execution(self):
        builder_spec = importlib.util.spec_from_file_location(
            "mermaid_builder", Path(__file__).parents[1] / "build-mermaid-preview.py"
        )
        builder = importlib.util.module_from_spec(builder_spec)
        builder_spec.loader.exec_module(builder)
        with tempfile.TemporaryDirectory() as temp:
            archive = Path(temp) / "untrusted.tgz"
            archive.write_bytes(b"not the reviewed package")
            output = Path(temp) / "output.js"
            with self.assertRaisesRegex(ValueError, "Archive integrity mismatch"):
                builder.build(archive, archive, output)
            self.assertFalse(output.exists())

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.asset = self.root / "ui/shared/src/main/assets/math/katex.min.js"
        self.license = self.root / "ui/shared/src/main/assets/licenses/KaTeX-MIT.txt"
        self.asset.parent.mkdir(parents=True)
        self.license.parent.mkdir(parents=True)
        self.asset.write_bytes(b"synthetic renderer")
        self.license.write_bytes(b"synthetic license")
        lock = self.root / "config/math/katex.lock.json"
        lock.parent.mkdir(parents=True)
        lock.write_text(json.dumps({"files": {"katex.min.js": hashlib.sha256(self.asset.read_bytes()).hexdigest()},
                                   "licenseSha256": hashlib.sha256(self.license.read_bytes()).hexdigest()}))

        diagram = self.root / "ui/shared/src/main/assets/mermaid/mermaid.tiny.js"
        diagram.parent.mkdir(parents=True)
        diagram.write_bytes(b'/*! @license DOMPurify 1.2.3 | synthetic */ p.version="1.2.3"')
        notice = self.root / "ui/shared/src/main/assets/licenses/Mermaid-dependencies.txt"
        notice.write_bytes(b"synthetic notices")
        diagram_lock = self.root / "config/mermaid/mermaid.lock.json"
        diagram_lock.parent.mkdir(parents=True)
        diagram_lock.write_text(json.dumps({"files": {
            p.relative_to(self.root).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in [diagram, notice]}}))

        svg = self.root / "ui/shared/src/main/assets/svg/purify.min.js"
        svg.parent.mkdir(parents=True)
        svg.write_bytes(b"/*! @license DOMPurify 1.2.3 | synthetic sanitizer */")
        self.svg_license = self.license.parent / "DOMPurify-LICENSE.txt"
        self.svg_license.write_bytes(b"synthetic Apache license")
        (svg.parent / "sanitize.js").write_bytes(b"owned policy")
        svg_lock = self.root / "config/svg/dompurify.lock.json"
        svg_lock.parent.mkdir(parents=True)
        svg_lock.write_text(json.dumps({"version": "1.2.3", "files": {
            p.relative_to(self.root).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
            for p in (svg, self.svg_license)}}))

    def test_integrity_and_license_are_checked(self):
        module.verify(self.root)
        self.asset.write_bytes(b"damaged renderer")
        with self.assertRaisesRegex(ValueError, "hash mismatch"):
            module.verify(self.root)

    def test_unreviewed_missing_assets_and_changed_license_fail(self):
        extra = self.asset.parent / "extra.js"
        extra.write_bytes(b"unreviewed")
        with self.assertRaisesRegex(ValueError, "inventory"):
            module.verify(self.root)
        extra.unlink()
        self.license.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "license"):
            module.verify(self.root)
        self.asset.unlink()
        with self.assertRaisesRegex(ValueError, "inventory"):
            module.verify(self.root)

    def test_diagram_code_notices_and_inventory_are_checked(self):
        module.verify(self.root)
        diagram = self.root / "ui/shared/src/main/assets/mermaid/mermaid.tiny.js"
        extra = diagram.parent / "unreviewed.js"
        extra.write_bytes(b"unreviewed")
        with self.assertRaisesRegex(ValueError, "Diagram.*inventory"):
            module.verify(self.root)
        extra.unlink()
        original = diagram.read_bytes()
        diagram.write_bytes(b"damaged")
        with self.assertRaisesRegex(ValueError, "Diagram.*hash mismatch"):
            module.verify(self.root)
        diagram.write_bytes(original)
        notice = self.root / "ui/shared/src/main/assets/licenses/Mermaid-dependencies.txt"
        notice.write_bytes(b"missing notice")
        with self.assertRaisesRegex(ValueError, "license hash mismatch"):
            module.verify(self.root)

    def test_packaged_tiny_must_match_reviewed_bytes(self):
        apk = self.root / "test.apk"
        assets = self.root / "ui/shared/src/main/assets"
        for stale in (False, True):
            with ZipFile(apk, "w") as archive:
                for path in assets.rglob("*"):
                    if path.is_file():
                        data = b"stale" if stale and path.name == "mermaid.tiny.js" else path.read_bytes()
                        archive.writestr(path.relative_to(assets.parent).as_posix(), data)
            if stale:
                with self.assertRaisesRegex(ValueError, "mermaid.tiny.js"):
                    module.verify_apk(self.root, apk)
            else:
                module.verify_apk(self.root, apk)

    def test_relocking_old_embedded_purifier_still_fails(self):
        relative = "ui/shared/src/main/assets/mermaid/mermaid.tiny.js"
        bundle = (self.root / relative).read_bytes().replace(b"1.2.3", b"1.2.2")
        (self.root / relative).write_bytes(bundle)
        path = self.root / "config/mermaid/mermaid.lock.json"
        lock = json.loads(path.read_text())
        lock["files"][relative] = hashlib.sha256(bundle).hexdigest()
        path.write_text(json.dumps(lock))
        with self.assertRaisesRegex(ValueError, "Embedded DOMPurify version"):
            module.verify_mermaid(self.root)

    def test_svg_third_party_sanitizer_and_owned_inventory_are_checked(self):
        module.verify(self.root)
        svg = self.root / "ui/shared/src/main/assets/svg/purify.min.js"
        original = svg.read_bytes()
        svg.write_bytes(b"tampered")
        with self.assertRaisesRegex(ValueError, "SVG.*hash mismatch"):
            module.verify(self.root)
        svg.write_bytes(original)
        (svg.parent / "remote.js").write_bytes(b"unreviewed")
        with self.assertRaisesRegex(ValueError, "SVG.*inventory"):
            module.verify(self.root)

    def test_svg_lock_version_and_license_are_checked(self):
        path = self.root / "config/svg/dompurify.lock.json"
        lock = json.loads(path.read_text())
        self.svg_license.write_bytes(b"changed license")
        with self.assertRaisesRegex(ValueError, "license hash mismatch"):
            module.verify_svg(self.root)
        self.svg_license.write_bytes(b"synthetic Apache license")
        lock["version"] = "1.2.4"
        path.write_text(json.dumps(lock))
        with self.assertRaisesRegex(ValueError, "DOMPurify version"):
            module.verify_svg(self.root)
        del lock["files"][self.svg_license.relative_to(self.root).as_posix()]
        path.write_text(json.dumps(lock))
        with self.assertRaisesRegex(ValueError, "lock inventory"):
            module.verify_svg(self.root)
