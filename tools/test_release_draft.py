"""Offline release gates. Never load a keystore, contact GitHub or publish anything."""
from copy import deepcopy
import io
import json
import os
from pathlib import Path
import re
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import release_apk as apk
import release_control as rc

SHA = "a" * 40
CERT = "ab" * 32
INFO = dict(version="1.8.0", code=57, sha=SHA, built="2026-01-01T00:00:00Z",
            previous="1.7.2.3", previous_code=56, cert=CERT, previous_asset_id=13,
            digest=rc.digest(b"unsigned"))


class GateTests(unittest.TestCase):
    def setUp(self):
        self.run_info = dict(id=42, head_sha=SHA, event="push",
                             head_branch="master", status="completed", conclusion="success",
                             repository={"full_name": rc.REPO}, head_repository={"full_name": rc.REPO})
        self.responses = {
            "branches/master": {"commit": {"sha": SHA}, "protected": True},
            f"actions/workflows/ci.yml/runs?branch=master&event=push&head_sha={SHA}&per_page=1":
                dict(total_count=3, workflow_runs=[self.run_info]),
            "releases?per_page=100&page=1": [
                dict(id=4, tag_name="v9.0.0-mnn"),
                dict(id=3, tag_name="v1.7.2.3", draft=False, prerelease=False,
                     assets=[dict(state="uploaded", name="tellev-1.7.2.3.apk", id=INFO["previous_asset_id"])])],
            "tags?per_page=100&page=1": [{"name": "v9.0.0-mnn"}],
        }
        api = patch.object(rc, "api", side_effect=self.responses.__getitem__)
        api.start()
        self.addCleanup(api.stop)

    def test_ci_requires_exact_workflow_sha_repo_branch_event_and_success(self):
        self.assertEqual(rc.check_ci(SHA), 42)
        for key, value in (("repository", {"full_name": "other/repo"}), ("head_sha", "b" * 40),
                           ("head_repository", {"full_name": "fork/other"}), ("head_branch", "other"),
                           ("event", "pull_request"), ("status", "in_progress"), ("conclusion", "failure"),
                           ("conclusion", "cancelled")):
            with self.subTest(key=key), patch.dict(self.run_info, {key: value}), self.assertRaises(rc.Blocked):
                rc.check_ci(SHA)
        with patch.dict(self.run_info, workflow_id=1234567, name="Renamed CI"):
            self.assertEqual(rc.check_ci(SHA), 42)
        result = next(v for k, v in self.responses.items() if "/runs?" in k)
        result.update(total_count=0, workflow_runs=[])
        with self.assertRaisesRegex(rc.Blocked, "Missing"):
            rc.check_ci(SHA)

    def test_trusted_dispatch_and_rerun_without_other_reviewers(self):
        for actor, account in (("braze-taffo", "267008599"), ("4312311", "20901162")):
            env = dict(GITHUB_REPOSITORY=rc.REPO, GITHUB_REF="refs/heads/master", GITHUB_REF_PROTECTED="true",
                       GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_ACTOR=actor, GITHUB_ACTOR_ID=account,
                       GITHUB_TRIGGERING_ACTOR=actor)
            with patch.dict(os.environ, env):
                rc.check_dispatch()
                with patch.dict(os.environ, GITHUB_TRIGGERING_ACTOR="4312311"), patch.object(
                        rc, "gh", return_value=b'{"id":20901162}'):
                    rc.check_dispatch()
                for change in (dict(GITHUB_REF_PROTECTED="false"), dict(GITHUB_ACTOR_ID="0"),
                               dict(GITHUB_ACTOR="stranger"), dict(GITHUB_TRIGGERING_ACTOR="stranger"),
                               dict(GITHUB_REPOSITORY="fork/tellev"), dict(GITHUB_EVENT_NAME="pull_request"),
                               dict(GITHUB_REF="refs/heads/mnn-image-gen")):
                    with self.subTest(change=change), patch.dict(os.environ, change), self.assertRaises(rc.Blocked):
                        rc.check_dispatch()
        rc.api.assert_not_called()

    def test_recheck_before_signing_and_on_retry(self):
        env = dict(GITHUB_RUN_ID="7", GITHUB_RUN_ATTEMPT="1", GITHUB_REF_PROTECTED="true", GITHUB_SHA=SHA,
                   INSPECTED=json.dumps(INFO), TELLEV_CERT_SHA256=CERT)
        with patch.dict(os.environ, env), patch.object(Path, "read_bytes", return_value=b"unsigned"):
            self.assertEqual(rc.preflight(), (INFO, None))
            for change in (dict(code=55), dict(code=56), dict(digest="bad"), dict(sha="other"),
                           dict(cert="00" * 32), dict(previous_asset_id=999)):
                with patch.dict(os.environ, INSPECTED=json.dumps(dict(INFO, **change))), self.assertRaises(rc.Blocked):
                    rc.preflight()
            with patch.dict(os.environ, GITHUB_RUN_ATTEMPT="2"):
                self.assertEqual(rc.preflight(), (INFO, None))
                draft = dict(rc.pending(INFO), id=555, author={"login": "github-actions[bot]"}, assets=[])
                self.responses["releases?per_page=100&page=1"].append(draft)
                self.assertEqual(rc.preflight(), (INFO, draft))
                for change in (dict(author={"login": "other"}), dict(target_commitish="master"),
                               dict(tag_name="untagged-abc"), dict(draft=False), dict(body="edited")):
                    with patch.dict(draft, change), self.assertRaises(rc.Blocked):
                        rc.preflight()
                self.responses["releases?per_page=100&page=1"].pop()
            with patch.dict(self.responses["branches/master"], protected=False):
                with self.assertRaisesRegex(rc.Blocked, "protection"):
                    rc.preflight()
            self.responses["branches/master"]["commit"]["sha"] = "c" * 40
            with self.assertRaisesRegex(rc.Blocked, "master moved"):
                rc.preflight()

    def test_history_orders_numeric_segments_and_checks_drafts_and_tags(self):
        self.assertEqual(rc.history("1.7.2.3", False)[0], "1.7.2.3")
        self.assertEqual(rc.history("1.7.2.10", True)[0], "1.7.2.3")
        for version in ("1.7.2.3", "1.7.2", "1.6.9", "1.8-mnn", "1.8.0-debug", "1.8.0.0.1"):
            with self.subTest(version=version), self.assertRaises(rc.Blocked):
                rc.history(version, True)
        self.responses["tags?per_page=100&page=1"].append(dict(name="1.8"))
        with self.assertRaisesRegex(rc.Blocked, "tag"):
            rc.history("1.8.0", True)
        self.responses["releases?per_page=100&page=1"].append(dict(id=5, tag_name="v1.9.0", draft=True, assets=[]))
        with self.assertRaisesRegex(rc.Blocked, "draft"):
            rc.history("1.9.0", True)
        with self.assertRaisesRegex(rc.Blocked, "baseline|previous"):
            self.responses["releases?per_page=100&page=1"][1]["assets"] = []
            rc.history("2.0", True)

    def test_future_tags_drafts_prereleases_and_extra_attachments_do_not_block_updates(self):
        releases = self.responses["releases?per_page=100&page=1"]
        releases[1]["assets"].append(dict(name="other.apk"))
        releases.extend([dict(id=5, tag_name="v2.1.0", draft=True, assets=[]),
                         dict(id=6, tag_name="v3.0.0", draft=False, prerelease=True, assets=[])])
        self.responses["tags?per_page=100&page=1"].extend([dict(name="v3.0.0"), dict(name="v20261227001.2")])
        previous, asset = rc.history("2.0.0", True)
        self.assertEqual((previous, asset["id"]), ("1.7.2.3", 13))
        with self.assertRaisesRegex(rc.Blocked, "Duplicate"):
            rc.history("3.0.0", True)
        releases[-1].update(prerelease=False)
        with self.assertRaisesRegex(rc.Blocked, "increase"):
            rc.history("2.0.0", True)

    def test_no_hardcoded_baseline_version(self):
        release = self.responses["releases?per_page=100&page=1"][1]
        release.update(tag_name="v1.0", assets=[dict(id=12, name="tellev-1.0.apk", state="uploaded")])
        self.assertEqual(rc.history("1.1", True)[0], "1.0")

    def test_legacy_untagged_draft_cannot_be_replaced_or_resumed(self):
        draft = dict(id=8, tag_name="untagged-abc", target_commitish=SHA, name="Tellev v1.7.2.4",
                     draft=True, assets=[{"name": "tellev-1.7.2.4.apk"}])
        self.responses["releases?per_page=100&page=1"].append(draft)
        for change in (dict(assets=[]), dict(name="edited")):
            with patch.dict(draft, change), self.assertRaisesRegex(rc.Blocked, "untagged"):
                rc.history("1.7.2.4", True)
        self.assertEqual(rc.history("1.8.0", True)[0], "1.7.2.3")

    def test_pages(self):
        with patch.object(rc, "api", side_effect=[list(range(100)), [100]]):
            self.assertEqual(list(rc.pages("tags")), list(range(101)))


class ApkTests(unittest.TestCase):
    def test_version_bumps_stay_outside_protected_signing_logic(self):
        with patch.object(Path, "read_text", return_value="versionCode=58\nversionName=1.8.0\n"):
            self.assertEqual(apk.project_version(), ("1.8.0", 58))
        for text in ("versionName=1.8.0", "versionName=1.8.0-mnn\nversionCode=58",
                     "versionName=1.8.0\nversionCode=0", "versionName=1.8.0\nversionCode=1\nversionCode=58"):
            with patch.object(Path, "read_text", return_value=text), self.assertRaises(rc.Blocked):
                apk.project_version()
        owners = (apk.ROOT / ".github/CODEOWNERS").read_text(encoding="utf-8")
        for pattern in ("/.github/workflows/", "/.github/CODEOWNERS", "/tools/release*.py", "*.gradle.kts"):
            self.assertIn(pattern + " @braze-taffo", owners)
        self.assertNotIn("app/version.properties", owners)

    def test_binary_manifest_checks(self):
        good = "package: name='app.tellev' versionCode='57' versionName='1.8.0'"
        app = "E: application (line=3)"
        with patch.object(apk, "dump", side_effect=[good, app]):
            self.assertEqual(apk.manifest("apk"), ("1.8.0", 57))
        for badging, tree in ((good.replace("tellev", "other"), app), (good.replace("57", "0"), app),
                              (good + "\napplication-debuggable", app), (good, app + ":testOnly(0x1)=true"),
                              (good, app + " LocalDreamEngineService"), (good, app + " :debuggable(0x1)=true")):
            with patch.object(apk, "dump", side_effect=[badging, tree]), self.assertRaises(rc.Blocked):
                apk.manifest("apk")

    @staticmethod
    def package(extra=None, version="1.8.0"):
        blob = io.BytesIO()
        with ZipFile(blob, "w") as z:
            for name in ["classes.dex", "AndroidManifest.xml", "resources.arsc"]:
                z.writestr(name, b"demo")
            for lang in ("zh-CN", "en", "ja", "ko"):
                z.writestr(f"assets/guide/update/{lang}.md", f"<!-- release-version: {version} -->")
            for name, data in (extra or {}).items():
                z.writestr(name, data)
        return blob

    def test_new_libraries_abis_and_assets_do_not_require_a_release_script_edit(self):
        apk.check_entries(self.package(), "1.8.0")
        for content in (b"first build", b"updated binary"):
            apk.check_entries(self.package({
                "lib/riscv64/libquickjs-android-wrapper.so": content,
                "lib/x86_64/libc++_shared.so": content,
                "lib/arm64-v8a/libcustom.so": content,
                "assets/fonts/new font.ttf": content,
                "assets/new/local/data.bin": content,
                "assets/trust.pem": b"-----BEGIN CERTIFICATE-----",
                "META-INF/example/service.properties": content,
                "org/example/NOTICE": content,
            }), "1.8.0")

    def test_secrets_blocked_before_artifact_upload(self):
        with ZipFile(self.package({"assets/app.keystore": b"demo"})) as z, self.assertRaises(rc.Blocked):
            apk.check_upload(z)

    def test_channel_signature_private_files_and_guides(self):
        with self.assertRaisesRegex(rc.Blocked, "guide"):
            apk.check_entries(self.package(), "0.0")
        for name in ("assets/ldcvt/model", "lib/arm64-v8a/libstable_diffusion_core.so", "assets/test.json",
                     "assets/test_assert_define.js", "assets/test_base_module1.mjs", "lib/x86/libMNN.so",
                     "META-INF/CERT.RSA", "temp.log", "assets/local.properties", "assets/signing.jks", ".env",
                     "assets/.env.prod", "assets/../invalid", "/absolute"):
            with self.subTest(name=name), self.assertRaises(rc.Blocked):
                apk.check_entries(self.package({name: b"example"}), "1.8.0")
        # Windows normalizes backslashes when ZipFile writes an entry.
        blob = self.package({"lib/x86/unsafe": b"data"})
        raw = blob.getvalue().replace(b"lib/x86/unsafe", b"lib\\x86\\unsafe")
        with self.assertRaisesRegex(rc.Blocked, "Unsafe"):
            apk.check_entries(io.BytesIO(raw), "1.8.0")
        with self.assertRaisesRegex(rc.Blocked, "Private key"):
            apk.check_entries(self.package({"key.pem": b"-----BEGIN RSA PRIVATE KEY-----"}), "1.8.0")
        with self.assertRaisesRegex(rc.Blocked, "payload"):
            rc.verify_payload(self.package(), self.package({"extra": b"example"}))

    def test_signing_magic_only_counts_at_the_signing_block(self):
        magic = b"APK Sig Block 42"
        blob = self.package({"assets/demo": magic + b"content"})
        apk.check_entries(blob, "1.8.0")
        with ZipFile(blob) as z:
            offset = z.start_dir
        blob.seek(offset - len(magic))
        blob.write(magic)
        with self.assertRaisesRegex(rc.Blocked, "unsigned"):
            apk.check_entries(blob, "1.8.0")

    def test_project_version_accepts_comments_blank_lines_and_other_properties(self):
        text = "# project settings\n\nversionName = 2.0.0\nversionCode=59\nother=x\n"
        with patch.object(Path, "read_text", return_value=text):
            self.assertEqual(apk.project_version(), ("2.0.0", 59))
        for line in ("versionCode=-1", "versionCode=0", "versionCode=xxx", "versionName=2.0-mnn"):
            with patch.object(Path, "read_text", return_value=text+line), self.assertRaises(rc.Blocked):
                apk.project_version()

    @patch.dict(os.environ, ANDROID_HOME="test-sdk")
    def test_signature_count_format_and_failures(self):
        report = f"Number of signers: 1\nSigner #1 certificate SHA-256 digest: {CERT}\n"
        result = SimpleNamespace(returncode=0, stdout=report.encode())
        with patch.object(rc.subprocess, "run", return_value=result):
            self.assertEqual(rc.verify_certificate("apk", ": \n".join(["AB"] * 32)), CERT)
            for invalid in ("", "ab", "xx" * 32, "00" * 32):
                with self.assertRaises(rc.Blocked):
                    rc.verify_certificate("apk", invalid)
            for bad in (report.replace("signers: 1", "signers: 2"),
                        report + f"Signer #2 certificate SHA-256 digest: {CERT}\n", ""):
                result.stdout = bad.encode()
                with self.assertRaises(rc.Blocked):
                    rc.verify_certificate("apk", CERT)
            result.stdout, result.returncode = report.encode(), 1
            with self.assertRaisesRegex(rc.Blocked, "signature"):
                rc.verify_certificate("apk", CERT)


class UploadTests(unittest.TestCase):
    def test_binary_and_checksum_uploads_declare_exact_stdin_length(self):
        for name, data in rc.files_for(INFO["version"], b"PK\x00\xff\r\n").items():
            with self.subTest(name=name), patch.object(rc, "gh", return_value=b'{"state":"uploaded"}') as gh:
                self.assertEqual(rc.upload(7, name, data)["state"], "uploaded")
                mime = "application/vnd.android.package-archive" if name.endswith(".apk") else "text/plain"
                url = f"https://uploads.github.com/{rc.ROOT}/releases/7/assets?name={name}"
                gh.assert_called_once_with("-X", "POST", url, "-H", f"Content-Type: {mime}",
                                           "-H", f"Content-Length: {len(data)}", "--input", "-", data=data)


class DraftTests(unittest.TestCase):
    def setUp(self):
        self.writes = []
        self.draft = {}
        for mock in (patch.dict(os.environ, GITHUB_RUN_ID="1234"),
                     patch.object(rc.subprocess, "run", side_effect=self.cli),
                     patch.object(rc, "api", side_effect=self.request), patch.object(rc, "history"),
                     patch.object(rc, "check_master"), patch.object(rc, "upload", side_effect=self.upload)):
            mock.start()
            self.addCleanup(mock.stop)

    def cli(self, args, **kwargs):
        self.assertEqual(args[:4], ["gh", "release", "create", "v1.8.0"])
        self.assertIn("--draft", args)
        self.assertIn("--prerelease=false", args)
        self.assertNotIn("--clobber", args)
        self.assertEqual(args[args.index("--repo") + 1], rc.REPO)
        self.assertEqual(args[args.index("--target") + 1], SHA)
        self.draft = dict(id=123, assets=[], author={"login": "github-actions[bot]"}, tag_name=args[3],
                          draft=True, prerelease=False, target_commitish=SHA, name=args[args.index("--title") + 1],
                          body=args[args.index("--notes") + 1], html_url=f"https://github.com/{rc.REPO}/releases/edit/v1.8.0")
        self.writes.append(("releases", "POST", deepcopy(self.draft)))
        self.assertEqual([Path(path).name for path in args[4:6]], ["tellev-1.8.0.apk", "tellev-1.8.0.apk.sha256"])
        for path in map(Path, args[4:6]):
            self.upload(123, path.name, path.read_bytes())
        return SimpleNamespace(returncode=0)

    def request(self, path, method="GET", body=None):
        if method != "GET":
            self.writes.append((path, method, body))
        if path == "releases?per_page=100&page=1":
            return [deepcopy(self.draft)]
        elif path == "releases/123/assets?per_page=100&page=1":
            return deepcopy(self.draft["assets"])
        else:
            self.assertEqual(path, "releases/123")
            if method == "PATCH":
                self.assertEqual(set(body), {"name", "body", "tag_name", "target_commitish", "draft", "prerelease"})
                self.assertEqual(body["tag_name"], "v1.8.0")
                self.assertEqual(body["target_commitish"], SHA)
                self.assertIs(body["draft"], True)
                self.assertIs(body["prerelease"], False)
                self.draft.update(body)
            else:
                self.assertEqual(method, "GET")
        return deepcopy(self.draft)

    def upload(self, rid, name, data):
        self.assertEqual(rid, 123)
        asset = dict(id=42, name=name, size=len(data), digest="sha256:" + rc.digest(data), state="uploaded")
        self.draft["assets"].append(asset)
        return asset

    def test_draft_only_and_checksum(self):
        files = rc.files_for("1.8.0", b"signed")
        self.assertEqual(files["tellev-1.8.0.apk.sha256"],
                         (rc.digest(b"signed") + "  tellev-1.8.0.apk\n").encode())
        summary = rc.create_draft(INFO, b"signed")
        self.assertIn(self.draft["html_url"], summary)
        self.assertEqual(self.draft["name"], "Tellev v1.8.0")
        self.assertEqual(self.draft["target_commitish"], SHA)
        self.assertEqual(self.draft["tag_name"], "v1.8.0")
        self.assertTrue(self.draft["draft"])
        self.assertEqual(len(self.writes), 2)
        for field in ("digest", "name", "size", "state"):
            with patch.dict(self.draft["assets"][0], {field: "wrong"}), self.assertRaises(rc.Blocked):
                rc.check_assets(self.draft["assets"], files)

    def test_failed_upload_stays_blocked_without_changing_other_releases(self):
        def fail_second(*args, **kwargs):
            self.cli(*args, **kwargs)
            self.draft["assets"].pop()
            return SimpleNamespace(returncode=1)

        rc.subprocess.run.side_effect = fail_second
        with self.assertRaisesRegex(rc.Blocked, "upload failed"):
            rc.create_draft(INFO, b"signed")
        self.assertEqual(len(self.writes), 1)
        self.assertTrue(self.draft["draft"])
        self.assertIn("禁止发布", self.draft["name"])
        with patch.object(rc, "gh", return_value=b"signed"), patch.object(Path, "write_bytes") as write:
            self.assertTrue(rc.restore_apk(INFO, self.draft))
            write.assert_called_once_with(b"signed")
        rc.create_draft(INFO, b"signed", self.draft)
        rc.subprocess.run.assert_called_once()
        rc.upload.assert_called_once_with(123, "tellev-1.8.0.apk.sha256",
                                          rc.files_for("1.8.0", b"signed")["tellev-1.8.0.apk.sha256"])
        self.assertTrue(self.draft["draft"])

    def test_retry_after_patch_failure_never_reuploads_or_overwrites(self):
        def broken_patch(path, method="GET", body=None):
            if method == "PATCH":
                raise rc.Blocked("patch failed")
            return self.request(path, method, body)

        with patch.object(rc, "api", side_effect=broken_patch), self.assertRaisesRegex(rc.Blocked, "patch failed"):
            rc.create_draft(INFO, b"signed")
        self.assertIn("禁止发布", self.draft["name"])
        with patch.object(rc, "gh", return_value=b"tampered"), self.assertRaises(rc.Blocked):
            rc.restore_apk(INFO, self.draft)
        with self.assertRaisesRegex(rc.Blocked, "mismatch"):
            rc.create_draft(INFO, b"other", self.draft)
        rc.create_draft(INFO, b"signed", self.draft)
        rc.upload.assert_not_called()
        rc.subprocess.run.assert_called_once()
        self.assertEqual(len(self.writes), 2)

    def test_no_mutation_if_draft_state_or_target_changed(self):
        for change in (dict(draft=False), dict(prerelease=True), dict(id=7), dict(target_commitish="master"),
                       dict(tag_name="untagged-123"), dict(body="manual notes")):
            def changed(path, method="GET", body=None):
                result = self.request(path, method, body)
                if path == "releases?per_page=100&page=1":
                    self.draft.update(change)
                return result

            rc.api.side_effect = changed
            with self.assertRaisesRegex(rc.Blocked, "Draft state"):
                rc.create_draft(INFO, b"signed")
            self.assertTrue(all(method == "POST" for _, method, _ in self.writes))


class WorkflowTests(unittest.TestCase):
    def test_reviewed_control_pin_and_privilege_boundary(self):
        workflow = (apk.ROOT / ".github/workflows/release-draft.yml").read_text("utf-8")
        self.assertIn("CONTROL_SHA256: " + rc.digest(Path(rc.__file__).read_bytes()), workflow)
        self.assertIn("default: false", workflow)
        self.assertEqual(workflow.count("contents: write"), 1)
        self.assertNotIn("pull_request", workflow)
        before, signing = workflow.split("\n  sign:\n")
        self.assertNotIn("secrets.", before)
        self.assertNotIn("contents: write", before)
        self.assertIn("environment: production", signing)
        self.assertIn("inputs.create_draft &&", signing)
        self.assertIn("github.ref == 'refs/heads/master'", signing)
        self.assertIn("github.ref_protected", signing)
        self.assertIn("github.triggering_actor", signing)
        self.assertIn("steps.gate.outputs.sign == 'true'", signing)
        self.assertNotIn("github.run_attempt == '1'", workflow)
        self.assertEqual(workflow.count(":app:assembleRelease"), 1)
        self.assertEqual(workflow.count("artifact-ids: ${{ needs.build.outputs.artifact }}"), 2)
        self.assertIn("--build-cache", before)
        self.assertIn("~/.gradle/caches/modules-2", before)
        self.assertIn("~/.gradle/caches/build-cache-1", before)
        self.assertLess(before.index("app-release-unsigned.apk upload"), before.index("uses: actions/upload-artifact"))
        self.assertNotIn("testDebugUnitTest", before)
        self.assertNotIn("lintDebug", before)
        for forbidden in ("checkout@", "gradlew", "upload-artifact", "actions/cache"):
            self.assertNotIn(forbidden, signing)
        for action in re.findall(r"uses: (\S+)", workflow):
            self.assertRegex(action, r"^actions/[a-z-]+@[a-f0-9]{40}$")
