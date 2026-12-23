"""Trusted draft control. Stdlib only, run with python3 -I, never receives signing secrets."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

REPO = "braze-taffo/tellev"
ROOT = f"repos/{REPO}"
CI_ID = 454620174
CI_PATH = ".github/workflows/ci.yml"
VERSION = r"[0-9]+(?:\.[0-9]+){1,3}"
CI_STEPS = {
    "Check repository files, compatibility assets and translations",
    "Verify update guides", "Run JVM tests and export the compatibility host",
    "Summarize JVM tests", "Run JavaScript compatibility tests",
    "Run Android Lint and compile instrumentation tests", "Build debug APK",
    "Verify official application ID and APK contents",
}


class Blocked(Exception):
    pass


def require(ok, reason):
    if not ok:
        raise Blocked(reason)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def gh(*args, data=None):
    result = subprocess.run(["gh", "api", *args], input=data, capture_output=True)
    require(result.returncode == 0, "GitHub API failed. Check permissions and any incomplete draft.")
    return result.stdout


def api(path, method="GET", body=None):
    args = ["-X", method, f"{ROOT}/{path}"]
    if body is None:
        return json.loads(gh(*args))
    return json.loads(gh(*args, "--input", "-", data=json.dumps(body).encode()))


def pages(path):
    page = 1
    while True:
        items = api(f"{path}?per_page=100&page={page}")
        require(isinstance(items, list), "Invalid GitHub list")
        yield from items
        if len(items) < 100:
            return
        page += 1


def check_master(sha):
    require(api("git/ref/heads/master")["object"]["sha"] == sha, "master moved. Start a new build.")


def check_ci(sha):
    require(re.fullmatch("[a-f0-9]{40}", sha), "Invalid SHA")
    check_master(sha)
    workflow = api("actions/workflows/ci.yml")
    require(workflow["id"] == CI_ID and workflow["path"] == CI_PATH and workflow["state"] == "active",
            "Unexpected CI identity or disabled workflow")
    result = api(f"actions/workflows/{CI_ID}/runs?branch=master&event=push&head_sha={sha}&per_page=100")
    runs = result["workflow_runs"]
    require(len(runs) == result["total_count"] and runs, "Missing or ambiguous CI history")
    for run in runs:
        require(run["workflow_id"] == CI_ID and run["path"] == CI_PATH and
                run["repository"]["full_name"] == run["head_repository"]["full_name"] == REPO and
                run["event"] == "push" and run["head_branch"] == "master" and run["head_sha"] == sha and
                run["status"] == "completed" and run["conclusion"] == "success",
                "Expected successful master push CI for this exact SHA")
        jobs = api(f"actions/runs/{int(run['id'])}/jobs?filter=latest&per_page=100")["jobs"]
        builds = [j for j in jobs if j["name"] == "Android Build & Tests"]
        require(len(builds) == 1 and builds[0]["conclusion"] == "success" and
                CI_STEPS <= {s["name"] for s in builds[0]["steps"] if s["conclusion"] == "success"},
                "Missing, failed or skipped Android CI steps")
    return runs[0]["id"]


def check_approval():
    require(os.environ["GITHUB_RUN_ATTEMPT"] == "1" and os.environ.get("GITHUB_REF_PROTECTED") == "true",
            "Use a fresh dispatch from protected master")
    approvals = api(f"actions/runs/{int(os.environ['GITHUB_RUN_ID'])}/approvals")
    require(any(r["state"] == "approved" and r["user"]["login"] == "braze-taffo" and
                any(e["name"] == "production" for e in r["environments"]) for r in approvals),
            "Missing repository owner approval for production")


def version_key(version):
    require(re.fullmatch(VERSION, version) and len(version) <= 43, "Invalid official version")
    numbers = tuple(map(int, version.split(".")))
    require(max(numbers) <= 2147483647, "Version segment overflows Android Int")
    return numbers + (0,) * (4 - len(numbers))


def history(version, strict, own_id=None):
    """Only a contents:write token can reliably see drafts. Repeat before signing and writing."""
    candidate = version_key(version)
    published = []
    for release in pages("releases"):
        if release["id"] == own_id:
            continue
        tag = release["tag_name"]
        if not re.fullmatch("v?" + VERSION, tag):
            continue  # includes -mnn
        key = version_key(tag.removeprefix("v"))
        if strict:
            require(key < candidate, "Duplicate or newer release/draft exists")
        if not release["draft"] and not release["prerelease"]:
            published.append((key, release))
    for tag in pages("tags"):
        if strict and re.fullmatch("v?" + VERSION, tag["name"]):
            require(version_key(tag["name"].removeprefix("v")) < candidate,
                    "Duplicate or newer tag exists")
    require(published, "Missing previous official release")
    latest, release = max(published, key=lambda pair: pair[0])
    require(latest >= version_key("1.7.2.3") and sum(k == latest for k, _ in published) == 1,
            "Missing or ambiguous official baseline")
    previous = release["tag_name"].removeprefix("v")
    assets = [a for a in release["assets"] if a["name"].lower().endswith(".apk")
              and "-mnn" not in a["name"].lower()]
    require(len(assets) == 1 and assets[0]["name"] == f"tellev-{previous}.apk" and
            assets[0]["state"] == "uploaded" and re.fullmatch(r"sha256:[a-f0-9]{64}", assets[0]["digest"] or ""),
            "Expected one previous official APK with a GitHub SHA-256")
    return previous, assets[0]


def fingerprint(value):
    normalized = re.sub(r"[:\s]", "", value).lower()
    require(re.fullmatch("[0-9a-f]{64}", normalized), "Missing or invalid TELLEV_CERT_SHA256")
    return normalized


def verify_certificate(apk, expected=None):
    signer = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0" / (
        "apksigner.bat" if os.name == "nt" else "apksigner")
    result = subprocess.run([str(signer), "verify", "--verbose", "--print-certs", str(apk)],
                            capture_output=True)
    require(result.returncode == 0, "APK signature verification failed")
    report = result.stdout.decode("utf-8", errors="replace").splitlines()
    certs = [line for line in report if re.match(r"Signer #\d+ certificate SHA-256 digest:", line)]
    require([s for s in report if s.startswith("Number of signers:")] == ["Number of signers: 1"]
            and len(certs) == 1 and certs[0].startswith("Signer #1 "), "Expected a single APK signer")
    actual = fingerprint(certs[0].split(":", 1)[1])
    if expected is not None:
        require(actual == fingerprint(expected), "Unexpected APK signing certificate")
    return actual


def preflight():
    sha = os.environ["GITHUB_SHA"]
    check_approval()
    info = json.loads(os.environ["INSPECTED"])
    require(info["sha"] == sha and info["ci"] == check_ci(sha), "CI or inspected commit changed")
    require(info["cert"] == fingerprint(os.environ["TELLEV_CERT_SHA256"]),
            "Historical signing certificate does not match production")
    require(info["digest"] == digest(Path("input/app-release-unsigned.apk").read_bytes()),
            "Unsigned APK changed after inspection")
    previous, asset = history(info["version"], True)
    require(info["previous"] == previous and info["baseline"] == asset["digest"]
            and 56 <= info["previous_code"] < info["code"] <= 2100000000,
            "Previous APK changed or versionCode did not increase")
    check_master(sha)
    return info


def verify_payload(unsigned, signed):
    # APK Signature Scheme v2+ leaves every ZIP member intact.
    with ZipFile(unsigned) as original, ZipFile(signed) as result:
        require(original.namelist() == result.namelist() and
                all(original.read(n) == result.read(n) for n in original.namelist()),
                "APK payload changed during signing")


def files_for(version, apk):
    name = f"tellev-{version}.apk"
    return {name: apk, name + ".sha256": f"{digest(apk)}  {name}\n".encode("ascii")}


def upload(release_id, name, data):
    mime = "application/vnd.android.package-archive" if name.endswith(".apk") else "text/plain"
    url = f"https://uploads.github.com/{ROOT}/releases/{release_id}/assets?name={name}"
    # gh cannot infer the length of stdin. Release uploads require an exact byte count.
    return json.loads(gh("-X", "POST", url, "-H", f"Content-Type: {mime}",
                         "-H", f"Content-Length: {len(data)}", "--input", "-", data=data))


def check_assets(assets, files):
    require(len(assets) == len(files) and {a["name"] for a in assets} == files.keys(),
            "Unexpected draft assets")
    for asset in assets:
        data = files[asset["name"]]
        require(asset["state"] == "uploaded" and asset["size"] == len(data) and
                asset["digest"] == "sha256:" + digest(data), "Remote size or SHA-256 mismatch")


def check_draft(release, release_id, expected):
    require(release["id"] == release_id and release["draft"] is True and release["prerelease"] is False
            and all(release[k] == expected[k] for k in ("name", "tag_name", "target_commitish")),
            "Draft state, title, tag or target changed. Stop and inspect manually.")


def create_draft(info, apk):
    version, code, sha = info["version"], info["code"], info["sha"]
    title = f"Tellev v{version}"
    body = (f"## {title}\n\n- versionCode {code}\n- 构建时间 {info['built']}\n"
            f"- 提交 `{sha}`\n- APK SHA-256 `{digest(apk)}`\n- 大小 {len(apk)} 字节\n\n"
            "## 更新日志\n\n请在发布前填写，并与四语更新指引核对。\n\n"
            "## 升级说明\n\n仅适用于 app.tellev 正式版。备份后直接覆盖安装，勿卸载或与 MNN 版混用。")
    # Start blocked. Even a hard cancellation during upload leaves a conspicuous warning.
    request = dict(tag_name=f"v{version}", target_commitish=sha, draft=True, prerelease=False,
                   name=f"[不完整 · 禁止发布] {title}", body="附件尚未通过校验，禁止发布。")
    release = api("releases", "POST", request)
    rid = int(release["id"])
    path = f"releases/{rid}"
    check_draft(release, rid, request)
    require(release["assets"] == [], "New draft unexpectedly has assets")
    files = files_for(version, apk)
    for name, data in files.items():
        check_draft(api(path), rid, request)
        check_assets([upload(rid, name, data)], {name: data})
    check_assets(list(pages(path + "/assets")), files)
    history(version, True, own_id=rid)
    check_ci(sha)
    check_draft(api(path), rid, request)
    # Only edit our own verified draft. No publish, tag, delete or overwrite operation.
    api(path, "PATCH", {"name": title, "body": body})
    final = api(path)
    check_draft(final, rid, dict(request, name=title))
    check_assets(final["assets"], files)
    url = final["html_url"]
    require(re.fullmatch(rf"https://github.com/{REPO}/releases/[A-Za-z0-9_./-]+", url),
            "Unexpected release URL")
    return f"## [{title} · Draft]({url})\n\n{body}\n"


def main(command):
    require(os.environ["GITHUB_REPOSITORY"] == REPO and os.environ["GITHUB_REF"] == "refs/heads/master"
            and os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch", "Only dispatch on upstream master")
    if command == "ci":
        print("Successful CI run", check_ci(os.environ["GITHUB_SHA"]))
    elif command == "preflight":
        preflight()
    elif command == "draft":
        signed = Path("signed.apk")
        verify_certificate(signed, os.environ["TELLEV_CERT_SHA256"])
        verify_payload("input/app-release-unsigned.apk", signed)
        info = preflight()
        summary = create_draft(info, signed.read_bytes())
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as out:
            out.write(summary)
    else:
        raise Blocked("Invalid command")


if __name__ == "__main__":
    try:
        main(sys.argv[1])
    except Blocked as error:
        sys.exit(str(error))
