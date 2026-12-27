"""Inspect an untrusted unsigned build on a clean, read-only runner before signing."""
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
ASSETS = ROOT / "app/src/main/assets"
MNN = re.compile(r"ldream|localdream|stable_diffusion|ldcvt|libmnn|mnnengine|\.mnn\b", re.I)
# The plugin runtime ships all four JNI libraries from wang.harlon.quickjs:wrapper-android:3.2.3.
# Review the published AAR's jni/<abi>/ payload on upgrades. Never accept a library by name alone.
QUICKJS_SHA256 = {
    "lib/arm64-v8a/libquickjs-android-wrapper.so": "6d7b491080e5c0b6e5f49ff0aced21f120b08c1d1994392ed2f9ef46c0ef6aa7",
    "lib/armeabi-v7a/libquickjs-android-wrapper.so": "01947841e8d888f8713e22b4e12a31e11220e98e8c6fa915cdef390950ea1d76",
    "lib/x86/libquickjs-android-wrapper.so": "854eafd5d4de30b9cf950e5cedb2b3422b2cfea373869884301820e0c910f59e",
    "lib/x86_64/libquickjs-android-wrapper.so": "3728422a3a48450372e0e528da3c75da74e7e86825eeb766b2d814e54e5015d1",
}
# Review additions to the packaged file types and native dependencies, including SDK changes.
PACKAGED = re.compile(
    r"AndroidManifest\.xml|resources\.arsc|classes[0-9]*\.dex|DebugProbesKt\.bin|kotlin-tooling-metadata\.json"
    r"|res/[\w./-]+\.(?:xml|png|webp)|lib/(?:arm64-v8a|armeabi-v7a|x86|x86_64)/libandroidx\.graphics\.path\.so"
    r"|META-INF/(?:[\w.-]+\.version|services/[\w.$]+|version-control-info\.textproto"
    r"|com/android/build/gradle/app-metadata\.properties|versions/9/OSGI-INF/MANIFEST\.MF)"
    r"|kotlin/[\w/]+\.kotlin_builtins|okhttp3/internal/publicsuffix/(?:NOTICE|publicsuffixes\.gz)"
    r"|org/commonmark/internal/util/entities\.properties|assets/dexopt/baseline\.profm?"
)


def sdk(name, *args):
    suffix = (".bat" if name == "apksigner" else ".exe") if os.name == "nt" else ""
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


def check_entries(apk, version):
    sources = {"assets/" + p.relative_to(ASSETS).as_posix(): p
               for p in ASSETS.rglob("*") if p.is_file()}
    with ZipFile(apk) as z:
        names = z.namelist()
        require(len(names) == len(set(names)) and sum(f.file_size for f in z.infolist()) < 256 * 1024**2,
                "Duplicate entries or oversized APK")
        require({"classes.dex", "resources.arsc", "AndroidManifest.xml"} | sources.keys() <= set(names),
                "Missing official APK files")
        require(QUICKJS_SHA256.keys() <= set(names), "Missing QuickJS runtime for a supported ABI")
        for name in names:
            require(not MNN.search(name) and not re.search(
                r"(^|[/._-])(debug|tests?|androidtest|fixtures?|dev|tmp|temp|secrets?|local|signing)([/._-]|$)"
                r"|(?:\.jks|\.keystore|\.env|\.pem|\.p12|\.pfx|\.bak|\.log|~)$|\\|(^|/)\.", name, re.I),
                "MNN, development or sensitive file in APK")
            if name in sources:
                require(re.fullmatch(r"assets/(compat|guide|showdown|fontawesome)/[\w./-]+\.(js|css|txt|woff2|md|json)", name)
                        and z.read(name) == sources[name].read_bytes(), "Unexpected or changed APK asset")
            elif name in QUICKJS_SHA256:
                require(digest(z.read(name)) == QUICKJS_SHA256[name], "QuickJS library SHA-256 mismatch")
            else:
                require(PACKAGED.fullmatch(name), "Unexpected APK entry. Review the release allowlist.")
                if name.endswith(".dex"):
                    require(not re.search(rb"ldream|localdream|stable_diffusion|libmnn|mnnengine", z.read(name), re.I),
                            "MNN code in APK")
        for lang in ("zh-CN", "en", "ja", "ko"):
            lines = z.read(f"assets/guide/update/{lang}.md").decode("utf-8").splitlines()
            markers = [line for line in lines if "release-version:" in line]
            title = next((line for line in lines if line.startswith("## ")), "")
            require(markers == [f"<!-- release-version: {version} -->"] and
                    re.search(rf"(?<![\d.]){re.escape(version)}(?![\d.])", title), "Stale update guide")
        require(z.testzip() is None, "APK CRC mismatch")


def project_version():
    lines = (ROOT / "app/version.properties").read_text(encoding="utf-8").splitlines()
    fields = [line.partition("=") for line in lines]
    require(len(fields) == 2 and {f[0] for f in fields} == {"versionName", "versionCode"},
            "Expected exactly versionName and versionCode in app/version.properties")
    values = {key: value for key, _, value in fields}
    control.version_key(values["versionName"])
    require(re.fullmatch("[1-9][0-9]{0,9}", values["versionCode"]), "Invalid project versionCode")
    return values["versionName"], int(values["versionCode"])


def inspect(apk):
    require(apk.is_file() and not apk.is_symlink() and 0 < apk.stat().st_size < 128 * 1024**2,
            "Expected one regular APK")
    version, code = manifest(apk)
    require((version, code) == project_version(), "Manifest disagrees with the project's version")
    check_entries(apk, version)
    require(sdk("zipalign", "-c", "-P", "16", "4", apk).returncode == 0, "APK alignment failed")
    result = sdk("apksigner", "verify", "--verbose", "--print-certs", apk)
    require(result.returncode == 1 and b"Missing META-INF/MANIFEST.MF" in result.stderr
            and b"APK Sig Block 42" not in apk.read_bytes(), "Expected an unsigned release APK")
    return version, code


def baseline(previous, asset):
    with TemporaryDirectory() as tmp:
        path = Path(tmp) / "previous.apk"
        data = control.gh(f"{control.ROOT}/releases/assets/{int(asset['id'])}",
                          "-H", "Accept: application/octet-stream")
        require(len(data) == asset["size"] and "sha256:" + digest(data) == asset["digest"],
                "Previous APK download mismatch")
        path.write_bytes(data)
        cert = control.verify_certificate(path)
        name, code = manifest(path)
        require(name == previous and code >= 56, "Unexpected previous official version")
        return code, cert


def main(apk, strict):
    sha = os.environ["GITHUB_SHA"]
    require(subprocess.check_output(["git", "rev-parse", "HEAD"]).decode().strip() == sha, "Wrong checkout")
    ci = control.check_ci(sha)
    version, code = inspect(apk)
    previous, asset = control.history(version, strict)
    old_code, cert = baseline(previous, asset)
    newer = code > old_code and control.version_key(version) > control.version_key(previous)
    require(newer or not strict, "versionName and versionCode must both increase")
    info = dict(version=version, code=code, sha=sha, ci=ci, digest=digest(apk.read_bytes()),
                previous=previous, previous_code=old_code, cert=cert, baseline=asset["digest"],
                built=os.environ["BUILD_TIME"])
    datetime.strptime(info["built"], "%Y-%m-%dT%H:%M:%SZ")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as out:
        print("inspected=" + json.dumps(info, separators=(",", ":")), file=out)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as out:
        print(f"## app.tellev {version} ({code})\n\n- Commit `{sha}`\n"
              f"- [master push CI](https://github.com/{control.REPO}/actions/runs/{ci})\n"
              f"- Unsigned SHA-256 `{info['digest']}`\n- Previous {previous} ({old_code})\n"
              f"- Previous signer `{cert}`", file=out)
        if not strict:
            print("- Dry run only. No signing or release. Draft visibility is limited.", file=out)
        if not newer:
            print("- **Blocked for release**. Increase both versionName and versionCode.", file=out)


if __name__ == "__main__":
    try:
        if sys.argv[2] == "local":
            print("Verified unsigned release", inspect(Path(sys.argv[1])))
        else:
            require(sys.argv[2] in ("true", "false"), "Invalid mode")
            main(Path(sys.argv[1]), sys.argv[2] == "true")
    except Blocked as error:
        sys.exit(str(error))
