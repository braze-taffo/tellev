"""Regression tests for public CI checks. All sample data stays in a temporary directory."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import check_repository as repo
import i18n_consolidate as i18n


class RepositoryChecks(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        root = patch.object(repo, "ROOT", self.root)
        root.start()
        self.addCleanup(root.stop)

    def test_local_files_and_public_examples(self):
        for path in ("debug.APK", "app/build/dump.txt", "config/.env.production",
                     "private/store.jks", "signing.properties", "dist/test.zip"):
            self.assertTrue(repo.forbidden(path), path)
        for path in ("config/.env.example", "app/build.gradle.kts", "AGENTS.md"):
            self.assertFalse(repo.forbidden(path), path)

    def test_agent_rules_are_self_contained(self):
        path = self.root / "AGENTS.md"
        rules = "## 架构与界面\n## 数据与兼容性\n## 验证与审查\n## 渠道边界\n## 发布更新指南\n"
        path.write_text(rules, encoding="utf-8")
        repo.check_agent_rules()
        for text in ("", rules + "[旧文件](.agent/verification.md)", rules + "[错误](#缺失)"):
            path.write_text(text, encoding="utf-8")
            with self.assertRaises(SystemExit):
                repo.check_agent_rules()

    def test_baseline_allows_moved_lines_but_not_extra_occurrences(self):
        issue = '<issue id="Test" message="example"><location file="a.kt" line="1"/></issue>'
        baseline = self.root / repo.BASELINE
        baseline.parent.mkdir()
        previous = f"<issues>{issue}</issues>".encode()
        with patch.object(repo, "git", return_value=previous):
            baseline.write_bytes(previous.replace(b'line="1"', b'line="2"'))
            repo.check_baseline("a" * 40)
            baseline.write_text(f"<issues>{issue}{issue}</issues>", encoding="utf-8")
            with self.assertRaisesRegex(SystemExit, "adds 1"):
                repo.check_baseline("a" * 40)

    def test_official_apk_rejects_mnn_assets_and_wrong_id(self):
        directory = self.root / "app/build/outputs/apk/debug"
        directory.mkdir(parents=True)
        meta = directory / "output-metadata.json"
        data = {"applicationId": "app.tellev.debug", "elements": [{"outputFile": "test.apk"}]}
        meta.write_text(json.dumps(data), encoding="utf-8")
        for name in ("lib/arm64-v8a/libstable_diffusion_core.so", "assets/ldcvt/test.bin"):
            with ZipFile(directory / "test.apk", "w") as apk:
                apk.writestr(name, b"")
            with self.assertRaisesRegex(SystemExit, "MNN content"):
                repo.check_official_debug()
        data["applicationId"] = "app.tellev.mnn.debug"
        meta.write_text(json.dumps(data), encoding="utf-8")
        with self.assertRaisesRegex(SystemExit, "application ID"):
            repo.check_official_debug()

    def test_duplicate_translations_do_not_silently_override(self):
        path = self.root / "translations.tsv"
        path.write_text("label\ta\tb\tc\nlabel\tx\ty\tz\n", encoding="utf-8")
        with self.assertRaises(SystemExit), patch("builtins.print") as log:
            i18n.read_translations(path)
        self.assertIn("duplicate key", log.call_args.args[0])

    def test_translation_arguments_and_missing_languages(self):
        source = {"label": "%1$s %2$d"}
        values = ["%2$d %1$s"] * 3
        i18n.check_translations(source, {"label": values})
        for bad in ("", "%1$s", "%2$s %1$s", "%2$d %1$s %"):
            with self.subTest(bad=bad), self.assertRaises(SystemExit), patch("builtins.print"):
                i18n.check_translations(source, {"label": [values[0], bad, values[2]]})
