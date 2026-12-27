"""Inspect an untrusted unsigned build on a clean, read-only runner before signing."""
from contextlib import nullcontext
from datetime import datetime
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

import release_control as control
from release_control import Blocked, digest, require

ROOT = Path(__file__).resolve().parents[1]
# Keep channel boundaries without prescribing which dependencies or resources can ship.
MNN = re.compile(r"localdream|ldream|mnnengine|stable_diffusion", re.I)
MNN_FILE = re.compile(r"^assets/ldcvt/|\.mnn$|^lib/[^/]+/lib(?:MNN\w*|stable_diffusion_core)\.so$", re.I)
PRIVATE_FILE = re.compile(r"(?:^|/)(?:local\.properties|\.env(?:\..*)?)$|\.(?:jks|keystore|p12|pfx)$", re.I)
TEST_FILE = re.compile(r"^assets/test(?:_[^/]*)?\.(?:json|m?js)$|^temp\.log$", re.I)
SIGNATURE = re.compile(r"^META-INF/[^/]+\.(?:RSA|DSA|EC|SF)$", re.I)


def sdk(name, *args):
    suffix = ".exe" if os.name == "nt" else ""
    tool = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0" / (name + suffix)
    return subprocess.run([str(tool), *map(str, args)], capture_output=True)


def dump(apk, kind, *extra):
    result = sdk("aapt2", "dump", kind, apk, *extra)
    require(result.returncode == 0, "Cannot read binary AndroidManifest")
    return result.stdout.decode("utf-8", errors="replace")


def manifest(apk):
    badging = dump(apk, "badging")
    package = re.match(r"package: name='app\.tellev' versionCode='([0-9]+)' versionName='([^']+)'", badging)
    require(package, "Expected app.tellev and numeric versionCode")
    code, version = int(package[1]), package[2]
    control.version_key(version)
    require(1 <= code <= 2100000000, "Invalid versionCode")
    tree = dump(apk, "xmltree", "--file", "AndroidManifest.xml")
    require("E: application " in tree and "application-debuggable" not in badging and
            not re.search(r":(?:debuggable|testOnly|versionCodeMajor)\(|E: instrumentation |A: split=", tree),
            "Debug, test, split or unsupported manifest")
    require(not MNN.search(tree), "MNN component in official manifest")
    return version, code


def check_upload(z):
    # Actions artifacts may be public, so keep credentials out before the first upload.
    for name in z.namelist():
        require(not PRIVATE_FILE.search(name) and not TEST_FILE.search(name),
                "Private or test file in APK")
        if name.lower().endswith((".pem", ".key")):
            require(b"PRIVATE KEY-----" not in z.read(name), "Private key in APK")


def check_entries(apk, version):
    source = nullcontext(apk) if hasattr(apk, "read") else open(apk, "rb")
    with source as stream, ZipFile(stream) as z:
        check_upload(z)
        names = z.namelist()
        require(len(names) == len(set(names)), "Duplicate APK entries")
        require({"classes.dex", "resources.arsc", "AndroidManifest.xml"} <= set(names),
                "Missing official APK files")
        for entry in z.infolist():
            name = entry.orig_filename
            require(name == entry.filename and not name.startswith("/") and "\\" not in name and ".." not in name.split("/"),
                    "Unsafe APK entry")
            require(not MNN_FILE.search(name), "MNN content in official APK")
            require(not SIGNATURE.match(name), "Expected an unsigned APK")
        # The v2/v3 block ends immediately before the central directory.
        stream.seek(z.start_dir - 16)
        require(stream.read(16) != b"APK Sig Block 42", "Expected an unsigned APK")
        for lang in ("zh-CN", "en", "ja", "ko"):
            guide = f"assets/guide/update/{lang}.md"
            require(guide in names and f"<!-- release-version: {version} -->".encode() in z.read(guide),
                    "Missing or stale update guide")
        require(z.testzip() is None, "APK CRC mismatch")


def project_version():
    lines = (ROOT / "app/version.properties").read_text(encoding="utf-8").splitlines()
    values = {}
    for line in lines:
        key, _, value = line.partition("=")
        key = key.strip()
        if key in ("versionName", "versionCode"):
            require(key not in values, "Duplicate project version field")
            values[key] = value.strip()
    version, code = values.get("versionName", ""), values.get("versionCode", "")
    control.version_key(version)
    require(re.fullmatch("[0-9]+", code) and 1 <= int(code) <= 2100000000, "Invalid project versionCode")
    return version, int(code)


def inspect(apk):
    require(apk.is_file() and not apk.is_symlink() and apk.stat().st_size > 0,
            "Expected one regular APK")
    version, code = manifest(apk)
    require((version, code) == project_version(), "Manifest disagrees with the project's version")
    check_entries(apk, version)
    require(sdk("zipalign", "-c", "-P", "16", "4", apk).returncode == 0, "APK alignment failed")
    return version, code


def baseline(previous, asset):
    with TemporaryDirectory() as tmp:
        path = Path(tmp) / "previous.apk"
        data = control.gh(f"{control.ROOT}/releases/assets/{int(asset['id'])}",
                          "-H", "Accept: application/octet-stream")
        require(len(data) == asset["size"] and
                (not asset.get("digest") or "sha256:" + digest(data) == asset["digest"]),
                "Previous APK download mismatch")
        path.write_bytes(data)
        cert = control.verify_certificate(path)
        name, code = manifest(path)
        require(name == previous, "Unexpected previous official version")
        return code, cert


def main(apk, strict):
    sha = os.environ["GITHUB_SHA"]
    require(subprocess.check_output(["git", "rev-parse", "HEAD"]).decode().strip() == sha, "Wrong checkout")
    version, code = inspect(apk)
    previous, asset = control.history(version, False)
    old_code, cert = baseline(previous, asset)
    newer = code > old_code and control.version_key(version) > control.version_key(previous)
    require(newer or not strict, "versionName and versionCode must both increase")
    info = dict(version=version, code=code, sha=sha, digest=digest(apk.read_bytes()),
                previous=previous, previous_code=old_code, cert=cert, previous_asset_id=asset["id"],
                built=os.environ["BUILD_TIME"])
    datetime.strptime(info["built"], "%Y-%m-%dT%H:%M:%SZ")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
        print("inspected=" + json.dumps(info, separators=(",", ":")), file=out)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as out:
        print(f"## app.tellev {version} ({code})\n\n- Commit `{sha}`\n"
              f"- Unsigned SHA-256 `{info['digest']}`\n- Previous {previous} ({old_code})\n"
              f"- Previous signer `{cert}`", file=out)
        if not strict:
            print("- Dry run only. No signing or release. Draft visibility is limited.", file=out)
        if not newer:
            print("- **Blocked for release**. Increase both versionName and versionCode.", file=out)


if __name__ == "__main__":
    try:
        if sys.argv[2] == "upload":
            with ZipFile(sys.argv[1]) as package:
                check_upload(package)
        elif sys.argv[2] == "local":
            print("Verified unsigned release", inspect(Path(sys.argv[1])))
        else:
            require(sys.argv[2] in ("true", "false"), "Invalid mode")
            main(Path(sys.argv[1]), sys.argv[2] == "true")
    except Blocked as error:
        sys.exit(str(error))
