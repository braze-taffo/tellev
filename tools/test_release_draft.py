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
            previous="1.7.2.3", previous_code=56, cert=CERT, baseline="sha256:" + "b" * 64,
            ci=42, digest=rc.digest(b"unsigned"))


class GateTests(unittest.TestCase):
    def setUp(self):
        self.run_info = dict(id=42, workflow_id=rc.CI_ID, path=rc.CI_PATH, head_sha=SHA, event="push",
                             head_branch="master", status="completed", conclusion="success",
                             repository={"full_name": rc.REPO}, head_repository={"full_name": rc.REPO})
        self.job = dict(name="Android Build & Tests", conclusion="success",
                        steps=[dict(name=n, conclusion="success") for n in rc.CI_STEPS])
        self.responses = {
            "git/ref/heads/master": {"object": {"sha": SHA}},
            "actions/workflows/ci.yml": dict(id=rc.CI_ID, path=rc.CI_PATH, state="active"),
            f"actions/workflows/{rc.CI_ID}/runs?branch=master&event=push&head_sha={SHA}&per_page=100":
                dict(total_count=1, workflow_runs=[self.run_info]),
            "actions/runs/42/jobs?filter=latest&per_page=100": dict(jobs=[self.job]),
            "actions/runs/7/approvals": [dict(state="approved", user={"login": "braze-taffo"},
                                             environments=[{"name": "production"}])],
            "releases?per_page=100&page=1": [
                dict(id=4, tag_name="v9.0.0-mnn"),
                dict(id=3, tag_name="v1.7.2.3", draft=False, prerelease=False,
                     assets=[dict(state="uploaded", name="tellev-1.7.2.3.apk", digest=INFO["baseline"])])],
            "tags?per_page=100&page=1": [{"name": "v9.0.0-mnn"}],
        }
        api = patch.object(rc, "api", side_effect=self.responses.__getitem__)
        api.start()
        self.addCleanup(api.stop)

    def test_ci_requires_exact_workflow_sha_repo_branch_event_and_success(self):
        self.assertEqual(rc.check_ci(SHA), 42)
        for key, value in (("workflow_id", 1), ("path", "fake.yml"), ("head_sha", "b" * 40),
                           ("head_repository", {"full_name": "fork/other"}), ("head_branch", "other"),
                           ("event", "pull_request"), ("status", "in_progress"), ("conclusion", "failure"),
                           ("conclusion", "cancelled")):
            with self.subTest(key=key), patch.dict(self.run_info, {key: value}), self.assertRaises(rc.Blocked):
                rc.check_ci(SHA)
        self.job["steps"][0]["conclusion"] = "skipped"
        with self.assertRaises(rc.Blocked):
            rc.check_ci(SHA)
        result = next(v for k, v in self.responses.items() if "/runs?" in k)
        result.update(total_count=0, workflow_runs=[])
        with self.assertRaisesRegex(rc.Blocked, "Missing"):
            rc.check_ci(SHA)

    def test_recheck_after_approval(self):
        env = dict(GITHUB_RUN_ID="7", GITHUB_RUN_ATTEMPT="1", GITHUB_REF_PROTECTED="true", GITHUB_SHA=SHA,
                   INSPECTED=json.dumps(INFO), TELLEV_CERT_SHA256=CERT)
        with patch.dict(os.environ, env), patch.object(Path, "read_bytes", return_value=b"unsigned"):
            self.assertEqual(rc.preflight(), INFO)
            for change in (dict(code=55), dict(code=56), dict(digest="bad"), dict(sha="other"),
                           dict(cert="00" * 32), dict(baseline="changed")):
                with patch.dict(os.environ, INSPECTED=json.dumps(dict(INFO, **change))), self.assertRaises(rc.Blocked):
                    rc.preflight()
            for change in (dict(GITHUB_REF_PROTECTED="false"), dict(GITHUB_RUN_ATTEMPT="2")):
                with patch.dict(os.environ, change), self.assertRaises(rc.Blocked):
                    rc.preflight()
            approval = self.responses["actions/runs/7/approvals"][0]
            for change in (dict(state="rejected"), dict(environments=[{"name": "other"}]),
                           dict(user={"login": "other"})):
                with patch.dict(approval, change), self.assertRaises(rc.Blocked):
                    rc.preflight()
            self.responses["git/ref/heads/master"]["object"]["sha"] = "c" * 40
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
        self.responses["releases?per_page=100&page=1"].append(dict(id=5, tag_name="v1.9.0", draft=True))
        with self.assertRaisesRegex(rc.Blocked, "draft"):
            rc.history("1.9.0", True)
        with self.assertRaisesRegex(rc.Blocked, "baseline|previous"):
            self.responses["releases?per_page=100&page=1"][1]["assets"] = []
            rc.history("2.0", True)

    def test_pages(self):
        with patch.object(rc, "api", side_effect=[list(range(100)), [100]]):
            self.assertEqual(list(rc.pages("tags")), list(range(101)))


class ApkTests(unittest.TestCase):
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

    def test_packaged_guides_mnn_and_unexpected_files(self):
        version = re.search('versionName = "([^"]+)"', (apk.ROOT / "app/build.gradle.kts").read_text("utf-8"))[1]

        def package(extra=None):
            blob = io.BytesIO()
            with ZipFile(blob, "w") as z:
                for name in ["classes.dex", "AndroidManifest.xml", "resources.arsc"]:
                    z.writestr(name, b"demo")
                for path in apk.ASSETS.rglob("*"):
                    if path.is_file():
                        z.write(path, "assets/" + path.relative_to(apk.ASSETS).as_posix())
                if extra:
                    z.writestr(extra, b"demo")
            return blob

        apk.check_entries(package(), version)
        with self.assertRaisesRegex(rc.Blocked, "guide"):
            apk.check_entries(package(), "0.0")
        for name in ("assets/ldcvt/model", "lib/arm64-v8a/libstable_diffusion_core.so", "assets/test.json",
                     "lib/x86/libMNN.so", "META-INF/CERT.RSA", "temp.log", "assets/local.properties"):
            with self.subTest(name=name), self.assertRaises(rc.Blocked):
                apk.check_entries(package(name), version)
        with self.assertRaisesRegex(rc.Blocked, "payload"):
            rc.verify_payload(package(), package("extra"))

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
        for mock in (patch.object(rc, "api", side_effect=self.request), patch.object(rc, "history"),
                     patch.object(rc, "check_ci"), patch.object(rc, "upload", side_effect=self.upload)):
            mock.start()
            self.addCleanup(mock.stop)

    def request(self, path, method="GET", body=None):
        if method != "GET":
            self.writes.append((path, method, body))
        if method == "POST":
            self.assertEqual(path, "releases")
            self.assertIs(body["draft"], True)
            self.assertIs(body["prerelease"], False)
            self.draft = dict(body, id=123, assets=[], html_url=f"https://github.com/{rc.REPO}/releases/edit/v1.8.0")
        elif path == "releases/123/assets?per_page=100&page=1":
            return deepcopy(self.draft["assets"])
        else:
            self.assertEqual(path, "releases/123")
            if method == "PATCH":
                self.assertEqual(set(body), {"name", "body"})
                self.draft.update(body)
            else:
                self.assertEqual(method, "GET")
        return deepcopy(self.draft)

    def upload(self, rid, name, data):
        self.assertEqual(rid, 123)
        asset = dict(name=name, size=len(data), digest="sha256:" + rc.digest(data), state="uploaded")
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
        def fail_second(*args):
            if self.draft["assets"]:
                raise rc.Blocked("upload failed")
            return self.upload(*args)

        rc.upload.side_effect = fail_second
        with self.assertRaisesRegex(rc.Blocked, "upload failed"):
            rc.create_draft(INFO, b"signed")
        self.assertEqual(len(self.writes), 1)
        self.assertTrue(self.draft["draft"])
        self.assertIn("禁止发布", self.draft["name"])

    def test_no_mutation_if_draft_state_or_target_changed(self):
        for change in (dict(draft=False), dict(prerelease=True), dict(id=7), dict(target_commitish="master")):
            def changed(*args):
                self.draft.update(change)
                return self.upload(*args)

            rc.upload.side_effect = changed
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
        for forbidden in ("checkout@", "gradlew", "upload-artifact", "actions/cache"):
            self.assertNotIn(forbidden, signing)
        for action in re.findall(r"uses: (\S+)", workflow):
            self.assertRegex(action, r"^actions/[a-z-]+@[a-f0-9]{40}$")
