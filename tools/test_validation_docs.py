import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]


class ValidationDocumentationTest(unittest.TestCase):
    def test_task6_record_has_a_status_matrix_and_separate_evidence(self):
        text = (ROOT / "docs" / "VALIDATION.md").read_text()
        self.assertIn("## Verifikasi Task 6 — runtime, Node, dan browser — 13 Desember 2026", text)
        self.assertIn("| Fixture/tooling | lulus |", text)
        self.assertIn("| UID APK/perangkat | belum terverifikasi |", text)
        self.assertIn("| Provider dan website publik | belum terverifikasi |", text)
        self.assertIn("| x86_64 runtime execution | tidak tersedia |", text)
        self.assertIn("Bukti fixture, Termux, assembly, UID APK, dan layanan nyata dipisahkan", text)
        self.assertIn("`thread/start` dan `thread/resume`", text)
        self.assertIn("`NotExposed`", text)
        self.assertIn("task6-capability/report/capabilities.json", text)
        readme = (ROOT / "README.md").read_text()
        self.assertIn("Runtime mempin Node.js `v24.24.0`, npm/npx `11.21.3`", readme)
        self.assertIn("Preview membaca output `dist/`", readme)
        self.assertNotIn("Tidak ada terminal interaktif, editor penuh, preview web", readme)

    def test_task6_record_identifies_the_shared_bundle_and_artifact_checks(self):
        text = (ROOT / "docs" / "VALIDATION.md").read_text()
        for value in (
            "596c450af36102024aff07c94fd64de4acfa257a5322d39ac1b2fb85da773cca",
            "cf5347aa9d438bdf353c4672dd7f1bfd37ee2fd5c95729c92084b51c4ffad6d6",
            "tools/verify_apk.py",
            "app-minimal-arm64-v8a-debug.apk",
            "app-standalone-arm64-v8a-debug.apk",
        ):
            self.assertIn(value, text)


if __name__ == "__main__":
    unittest.main()
