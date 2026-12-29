#!/usr/bin/env python3
r"""i18n consolidation: _i18n/*.tsv + _i18n/translations.tsv -> Android string resources + generated S.kt.

Inputs (relative to repo root):
  _i18n/<module>.tsv        lines: key<TAB>zh   (zh = default locale value, \n means newline)
  _i18n/translations.tsv    lines: key<TAB>en<TAB>ja<TAB>ko  (missing key/lang falls back to zh)

Outputs:
  app/src/main/res/values/strings.xml          (zh, default)
  app/src/main/res/values-{en,ja,ko}/strings.xml
  app/src/main/java/app/tellev/core/i18n/S.kt  (name constants + id map + JVM-test zh fallback)

Also validates: key name grammar, cross-module duplicates, code-references vs TSV entries.
"""
import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
I18N_DIR = ROOT / "_i18n"
RES_DIR = ROOT / "app/src/main/res"
SRC_DIR = ROOT / "app/src/main/java"
GEN_KT = ROOT / "app/src/main/java/app/tellev/core/i18n/S.kt"

APP_NAME = "tellev"

def fail(msg: str) -> None:
    print(f"ERROR: {msg}")
    sys.exit(1)

def read_module_tsv(path: Path) -> dict[str, str]:
    entries: dict[str, str] = {}
    for lineno, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if not raw.strip():
            continue
        parts = raw.split("\t")
        if len(parts) != 2 or not parts[1].strip():
            fail(f"{path.name}:{lineno}: expected key<TAB>zh, got {raw!r}")
        key, zh = parts[0].strip(), parts[1]
        if not re.fullmatch(r"[a-z][a-z0-9_]*", key):
            fail(f"{path.name}:{lineno}: bad key name {key!r}")
        if key in entries:
            fail(f"{path.name}:{lineno}: duplicate key {key}")
        if "\\t" in zh:
            print(f"WARN: {path.name}:{lineno}: literal \\t in value, keeping as-is: {key}")
        entries[key] = zh
    return entries

def read_translations(path: Path) -> dict[str, list[str]]:
    table: dict[str, list[str]] = {}
    if not path.exists():
        return table
    for lineno, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if not raw.strip() or raw.startswith("#"):
            continue
        parts = raw.split("\t")
        if len(parts) != 4:
            fail(f"translations.tsv:{lineno}: expected key<TAB>en<TAB>ja<TAB>ko, got {raw!r}")
        key = parts[0].strip()
        if key in table:
            fail(f"translations.tsv:{lineno}: duplicate key {key}")
        table[key] = [p.strip() for p in parts[1:]]
    return table

def xml_escape(value: str) -> str:
    # Keep literal \n sequences untouched: aapt turns them into newlines.
    v = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    v = v.replace("'", "\\'").replace('"', '\\"')
    if v.startswith("@") or v.startswith("?"):
        v = "\\" + v
    # Quote-wrap to preserve leading/trailing whitespace and internal runs of spaces.
    if v != v.strip() or "  " in value:
        v = f'"{v}"'
    return v

# WeChat 文案的 lint 免检盖章（2026-12-30）：主仓库基线对数字/标点类文案本就大面积免检
# （PluralsCandidate / TypographyEllipsis / TypographyDashes），这里只对 wx_ 键按值特征补 tools:ignore，
# 不改文案也不动上游其它字符串。
WX_PLURALS = re.compile(r"%\d*\$?d\s+[A-Za-z]")
WX_DASH_RANGE = re.compile(r"(?<=\d)\s*-\s*(?=\d)")

def wx_tools_ignore(key: str, value: str) -> str:
    if not key.startswith("wx_"):
        return ""
    ignores: list[str] = []
    if WX_PLURALS.search(value):
        ignores.append("PluralsCandidate")
    if "..." in value:
        ignores.append("TypographyEllipsis")
    if WX_DASH_RANGE.search(value):
        ignores.append("TypographyDashes")
    return f' tools:ignore="{",".join(ignores)}"' if ignores else ""

def needs_formatted_false(value: str) -> bool:
    """True when the value contains % tokens that are not positional placeholders
    (e.g. '%model%', '<%= %>') — aapt would reject them in a formatted string."""
    without_positional = re.sub(r"%\d+\$[sd]", "", value)
    return "%" in without_positional.replace("%%", "")

def kotlin_escape(value: str) -> str:
    # TSV stores newline as the two characters \n; turn them into a real Kotlin escape.
    parts = [p.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") for p in value.split("\\n")]
    return "\\n".join(parts)

def referenced_keys() -> set[str]:
    refs: set[str] = set()
    # Exclude framework resources (android.R.string.ok etc.) via lookbehind.
    pat_r = re.compile(r"(?<!android\.)R\.string\.([a-z][a-z0-9_]*)")
    pat_s = re.compile(r"\bS\.([a-z][a-z0-9_]*)\b")
    for kt in SRC_DIR.rglob("*.kt"):
        # Skip the generated file entirely: it regenerates from the TSVs, and a removed
        # key would otherwise keep "being referenced" by its own previous output.
        if kt == GEN_KT:
            continue
        text = kt.read_text(encoding="utf-8")
        refs.update(pat_r.findall(text))
        # S constants live in app.tellev.core.i18n; skip S.kt itself (its map holds keys as strings).
        if kt.name != "S.kt":
            refs.update(m for m in pat_s.findall(text) if m not in ("idByName", "fallbackZh"))
    return refs

def external_resource_keys() -> set[str]:
    """Keys defined in hand-maintained resource files outside this pipeline
    (e.g. values/ui_atmosphere.xml). They resolve at build time without TSV
    rows, so the dangling-reference check must not demand them here."""
    keys: set[str] = set()
    for xml in RES_DIR.glob("values*/*.xml"):
        if xml.name == "strings.xml":
            continue
        keys.update(re.findall(r'<string name="([^"]+)"', xml.read_text(encoding="utf-8")))
    return keys

def check_translations(entries: dict[str, str], translations: dict[str, list[str]]) -> None:
    # The QQ community's proper name is intentionally shared across languages.
    for key, zh in entries.items():
        if key == "nav_qq_group_name" and key not in translations:
            continue
        expected = set(re.findall(r"%\d+\$[sd]", zh))
        for lang, value in zip(("en", "ja", "ko"), translations.get(key, [""] * 3)):
            if not value:
                fail(f"{key}: missing {lang} translation")
            if set(re.findall(r"%\d+\$[sd]", value)) != expected:
                fail(f"{key}: {lang} placeholders do not match zh")
            if expected and needs_formatted_false(value):
                fail(f"{key}: {lang} mixes positional placeholders and bare % tokens")

def main() -> None:
    parser = argparse.ArgumentParser(description="Generate or verify Tellev translations.")
    parser.add_argument("--check", action="store_true", help="validate without writing files")
    check = parser.parse_args().check

    def output(path: Path, lines: list[str]) -> None:
        text = "\n".join(lines) + "\n"
        if check:
            if not path.is_file() or path.read_text(encoding="utf-8") != text:
                fail(f"{path.relative_to(ROOT)} is stale. Run python tools/i18n_consolidate.py")
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(text.encode("utf-8"))
            print(f"wrote {path.relative_to(ROOT)}")

    entries: dict[str, str] = {}
    order: list[str] = []
    for tsv in sorted(I18N_DIR.glob("*.tsv")):
        if tsv.name == "translations.tsv" or tsv.name.startswith("_"):
            continue
        module = read_module_tsv(tsv)
        for key in module:
            if key in entries:
                fail(f"duplicate key {key!r} across module TSVs ({tsv.name})")
        entries.update(module)
        order.extend(module.keys())

    translations = read_translations(I18N_DIR / "translations.tsv")
    unknown = sorted(set(translations) - set(entries))
    if check:
        if unknown:
            fail(f"translations without module keys: {unknown}")
        check_translations(entries, translations)
    if unknown:
        print(f"WARN: translations.tsv has keys not present in module TSVs: {unknown}")

    missing = [k for k in order if k != "nav_qq_group_name" and not all(translations.get(k, [""]))]
    if missing:
        print(f"WARN: {len(missing)} keys fall back to zh in en/ja/ko:")
        for k in missing:
            print(f"  - {k}: {entries[k]}")

    for key, zh in entries.items():
        if "%" in zh:
            has_positional = re.search(r"%\d+\$[sd]", zh) is not None
            has_double = "%%" in zh
            if has_double and not has_positional:
                fail(f"{key}: contains %% but no positional placeholder (would render literally)")
            bare = "%" in re.sub(r"%\d+\$[sd]|%%", "", zh)
            if has_positional and bare:
                fail(f"{key}: mixes positional placeholders with bare % tokens (fix manually)")

    used = referenced_keys()
    external = external_resource_keys()
    dangling = sorted((used - set(entries)) - external)
    if dangling:
        fail(f"code references keys missing from TSVs: {dangling}")
    outside = sorted((used & external) & set(entries))
    if outside:
        fail(f"keys defined both in TSVs and external resource files (would duplicate resources): {outside}")
    unused = sorted(set(entries) - used)
    if unused:
        print(f"WARN: {len(unused)} TSV keys not referenced in code (dead entries): {unused}")

    locales = [("values", 0), ("values-en", 1), ("values-ja", 2), ("values-ko", 3)]
    for dirname, idx in locales:
        lines = ['<?xml version="1.0" encoding="utf-8"?>', '<resources xmlns:tools="http://schemas.android.com/tools">', f'    <string name="app_name">{APP_NAME}</string>', ""]
        for key in order:
            if key == "app_name":
                continue
            value = entries[key] if idx == 0 else (translations.get(key, [None, None, None])[idx - 1] or entries[key])
            escaped = xml_escape(value)
            attributes = ' formatted="false"' if needs_formatted_false(value) else ""
            attributes += wx_tools_ignore(key, value)
            lines.append(f'    <string name="{key}"{attributes}>{escaped}</string>')
        lines.append("</resources>")
        output(RES_DIR / dirname / "strings.xml", lines)

    kt_lines = [
        "package app.tellev.core.i18n",
        "",
        "import app.tellev.R",
        "",
        "// GENERATED by tools/i18n_consolidate.py — do not edit by hand.",
        "// Sources: _i18n/*.tsv (zh) + _i18n/translations.tsv (en/ja/ko).",
        "object S {",
    ]
    for key in order:
        kt_lines.append(f'    const val {key} = "{key}"')
    # The two lookup maps are built in chunked helper functions: with >2100 keys a single
    # mapOf initializer exceeds the JVM 64 KB method limit ("Method too large" in <clinit>).
    chunk_size = 300
    order_chunks = [order[i:i + chunk_size] for i in range(0, len(order), chunk_size)]
    kt_lines += [
        "",
        "    /** 资源名 → R.string.* id，供 UiStrings 在运行期解析。 */",
        "    val idByName: Map<String, Int> = buildIdByName()",
        "",
        "    /** JVM 单测回退：无 Resources 时按 key 解析中文原文。 */",
        "    val fallbackZh: Map<String, String> = buildFallbackZh()",
        "",
        f"    private fun buildIdByName(): Map<String, Int> = LinkedHashMap<String, Int>({len(order)}).apply {{",
    ]
    for i in range(len(order_chunks)):
        kt_lines.append(f"        putAll(idByNameChunk{i}())")
    kt_lines.append("    }")
    for i, chunk in enumerate(order_chunks):
        kt_lines.append(f"    private fun idByNameChunk{i}(): Map<String, Int> = mapOf(")
        for key in chunk:
            kt_lines.append(f'        "{key}" to R.string.{key},')
        kt_lines.append("    )")
    kt_lines.append("")
    kt_lines.append(f"    private fun buildFallbackZh(): Map<String, String> = LinkedHashMap<String, String>({len(order)}).apply {{")
    for i in range(len(order_chunks)):
        kt_lines.append(f"        putAll(fallbackZhChunk{i}())")
    kt_lines.append("    }")
    for i, chunk in enumerate(order_chunks):
        kt_lines.append(f"    private fun fallbackZhChunk{i}(): Map<String, String> = mapOf(")
        for key in chunk:
            kt_lines.append(f'        "{key}" to "{kotlin_escape(entries[key])}",')
        kt_lines.append("    )")
    kt_lines.append("}")
    output(GEN_KT, kt_lines)

    print(f"OK: {len(order)} keys, {len(translations)} translated")

if __name__ == "__main__":
    main()
