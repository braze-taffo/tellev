"""Read-only checks shared by local runs and Tellev CI. Python 3.9+."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
import xml.etree.ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
BASELINE = "app/lint-baseline.xml"


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def require(condition, message):
    if not condition:
        raise SystemExit(f"ERROR: {message}")


def forbidden(path):
    p = PurePosixPath(path.lower())
    return (
        bool(set(p.parts) & {".keystore", "__pycache__", "node_modules", "dist", "mvu-fixtures"})
        or p.parts[0] == "build" or p.parts[:2] == ("app", "build")
        or p.name in {"local.properties", "signing.properties", "claude.local.md", ".env"}
        or (p.name.startswith(".env.") and p.name not in {".env.example", ".env.sample", ".env.template"})
        or p.suffix in {".apk", ".aab", ".pyc", ".keystore", ".jks", ".p12", ".pfx"}
    )


def check_agent_rules():
    rules = (ROOT / "AGENTS.md").read_text(encoding="utf-8")
    sections = set(re.findall(r"^## (.+)$", rules, re.MULTILINE))
    required = {"架构与界面", "数据与兼容性", "验证与审查", "渠道边界", "发布更新指南"}
    require(required <= sections, f"Missing AGENTS.md sections: {sorted(required - sections)}")
    for link in re.findall(r"\]\(([^)]+)\)", rules):
        if link.startswith("#"):
            require(link[1:] in sections, f"Missing AGENTS.md section: {link}")
        elif "://" not in link:
            require((ROOT / link.split("#")[0]).is_file(), f"Missing AGENTS.md link: {link}")


def check_repository():
    paths = git("ls-files", "-z").decode("utf-8").split("\0")
    denied = [p for p in paths if p and forbidden(p)]
    require(not denied, f"Remove local files from the Git index: {denied!r}")

    check_agent_rules()

    compat = ROOT / "app/src/main/assets/compat"
    hashes = json.loads((compat / "manifest.json").read_text(encoding="utf-8"))["files"]
    require({"globals.js", "mvu.js", "mvu-zod.js", "chat.js", "slash.js", "host.js", "template.js", "message.js", "message-host.js"}
            <= hashes.keys(), "Incomplete compatibility manifest")
    for name, digest in hashes.items():
        require(Path(name).name == name and name.endswith(".js"), f"Invalid asset name: {name!r}")
        actual = hashlib.sha256((compat / name).read_bytes()).hexdigest()
        require(actual == digest, f"Stale compatibility hash for {name}. See tools/mvu/README.md")


def lint_issues(xml):
    # Line numbers move when code above a finding changes.
    return Counter((issue.get("id"), issue.get("message"), issue.find("location").get("file"))
                   for issue in ET.fromstring(xml).findall("issue"))


def check_baseline(base):
    require(re.fullmatch(r"[0-9a-f]{40}", base), "Expected the PR base SHA")
    if not git("ls-tree", base, "--", BASELINE):
        print("No previous lint baseline. Review the initial baseline separately.")
        return
    previous = lint_issues(git("show", f"{base}:{BASELINE}"))
    added = lint_issues((ROOT / BASELINE).read_bytes()) - previous
    require(not added, f"Lint baseline adds {sum(added.values())} findings. Fix the new issues.")


def check_official_debug():
    directory = ROOT / "app/build/outputs/apk/debug"
    meta = json.loads((directory / "output-metadata.json").read_text(encoding="utf-8"))
    require(meta["applicationId"] == "app.tellev.debug", "Unexpected official debug application ID")
    require(meta["elements"], "Missing debug APK")
    for element in meta["elements"]:
        with ZipFile(directory / element["outputFile"]) as apk:
            for name in apk.namelist():
                require(not (name.startswith("assets/ldcvt/") or
                             PurePosixPath(name).name == "libstable_diffusion_core.so"),
                        f"MNN content in official APK: {name!r}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", help="PR base commit SHA to compare lint findings")
    parser.add_argument("--official-debug", action="store_true", help="also inspect the assembled official APK")
    args = parser.parse_args()
    check_repository()
    if args.base:
        check_baseline(args.base)
    if args.official_debug:
        check_official_debug()
    print("Repository checks passed.")
