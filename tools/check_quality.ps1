#requires -Version 5.1
<#
.SYNOPSIS
    tellev 本地质量门禁。
.DESCRIPTION
    依次检查：
      1. Git 跟踪文件中不含 dist/、*.apk、__pycache__/、*.pyc；
      2. i18n 源表、代码引用与生成产物一致（无缺失 key、无未引用 key）；
      3. 运行 Gradle 校验任务（verifyUpdateGuides / testDebugUnitTest / lintDebug）。
.PARAMETER SkipGradle
    跳过 Gradle 检查，仅执行快速静态校验。
.PARAMETER PythonExe
    指定 Python 解释器路径；默认自动查找可用的 Python 3。
#>
param(
    [switch]$SkipGradle,
    [string]$PythonExe = ""
)

$ErrorActionPreference = "Stop"
try { [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false) } catch { }

$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $repoRoot

$script:Failed = $false

function Write-Step([string]$Message) {
    Write-Host "`n=== $Message ===" -ForegroundColor Cyan
}

function Write-Ok([string]$Message) {
    Write-Host "[通过] $Message" -ForegroundColor Green
}

function Write-Fail([string]$Message) {
    Write-Host "[失败] $Message" -ForegroundColor Red
}

function Add-Failure([string]$Message) {
    Write-Fail $Message
    $script:Failed = $true
}

function Find-Python {
    param([string]$Requested)
    $candidates = New-Object System.Collections.Generic.List[object]
    if ($Requested) {
        $candidates.Add([pscustomobject]@{ Exe = $Requested; Args = @() })
    } else {
        foreach ($name in @("python", "python3", "py")) {
            $commands = Get-Command $name -All -ErrorAction SilentlyContinue
            foreach ($command in @($commands)) {
                if ($null -eq $command -or $command.CommandType -ne "Application") { continue }
                if ($name -eq "py") {
                    $candidates.Add([pscustomobject]@{ Exe = $command.Source; Args = @("-3") })
                } else {
                    $candidates.Add([pscustomobject]@{ Exe = $command.Source; Args = @() })
                }
            }
        }
    }
    foreach ($candidate in $candidates) {
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = "Continue"
            $output = & $candidate.Exe @($candidate.Args) -c "import sys; print(sys.version_info[0])" 2>$null
            $code = $LASTEXITCODE
            $ErrorActionPreference = $oldPreference
            if ($code -eq 0 -and (($output -join "").Trim() -eq "3")) {
                return $candidate
            }
        } catch {
            $ErrorActionPreference = $oldPreference
        }
    }
    return $null
}

# ---------------------------------------------------------------------------
# 1. Git 跟踪文件检查
# ---------------------------------------------------------------------------
Write-Step "1/3 检查 Git 跟踪文件"

$tracked = @()
try {
    $oldPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $tracked = @(& git -C $repoRoot ls-files 2>$null)
    $gitCode = $LASTEXITCODE
    $ErrorActionPreference = $oldPreference
    if ($gitCode -ne 0) {
        Add-Failure "git ls-files 执行失败（退出码 $gitCode）"
    }
} catch {
    Add-Failure "git ls-files 执行异常：$($_.Exception.Message)"
}

if (-not $script:Failed) {
    $forbiddenPatterns = @(
        '(^|/)dist/',
        '\.apk$',
        '(^|/)__pycache__/',
        '\.pyc$'
    )
    $offending = @()
    foreach ($trackedPath in $tracked) {
        if ([string]::IsNullOrWhiteSpace($trackedPath)) { continue }
        $normalized = ($trackedPath -replace '\\', '/').Trim()
        foreach ($pattern in $forbiddenPatterns) {
            if ($normalized -match $pattern) {
                $offending += $normalized
                break
            }
        }
    }
    if ($offending.Count -gt 0) {
        Add-Failure "发现被 Git 跟踪的禁入文件（dist/、*.apk、__pycache__/、*.pyc）："
        foreach ($item in $offending) { Write-Host "  - $item" -ForegroundColor Red }
    } else {
        Write-Ok "未发现被跟踪的 dist/、*.apk、__pycache__/、*.pyc"
    }
}

# ---------------------------------------------------------------------------
# 2. i18n 只读校验
# ---------------------------------------------------------------------------
Write-Step "2/3 检查 i18n 源表与生成产物（只读校验）"

$python = Find-Python -Requested $PythonExe
if ($null -eq $python) {
    Add-Failure "未找到可用的 Python 3；可通过 -PythonExe 指定解释器路径"
} else {
    $pythonLabel = $python.Exe
    if ($python.Args.Count -gt 0) { $pythonLabel += " " + ($python.Args -join " ") }
    Write-Host "使用 Python：$pythonLabel"

    $validator = @'
import re
import sys
from pathlib import Path

root = Path(sys.argv[1]).resolve()
i18n = root / "_i18n"
errors = []

entries = {}
modules = {}
for tsv in sorted(i18n.glob("*.tsv")):
    if tsv.name == "translations.tsv" or tsv.name.startswith("_"):
        continue
    for lineno, raw in enumerate(tsv.read_text(encoding="utf-8").splitlines(), 1):
        if not raw.strip():
            continue
        parts = raw.split("\t")
        if len(parts) < 2:
            errors.append(f"{tsv.name}:{lineno}: expected key<TAB>zh")
            continue
        key = parts[0].strip()
        if not re.fullmatch(r"[a-z][a-z0-9_]*", key):
            errors.append(f"{tsv.name}:{lineno}: invalid key {key!r}")
        if key in entries:
            errors.append(f"{tsv.name}:{lineno}: duplicate key {key}")
        entries[key] = tsv.name
        modules[key] = tsv.name

translations = {}
translations_path = i18n / "translations.tsv"
if translations_path.exists():
    for lineno, raw in enumerate(translations_path.read_text(encoding="utf-8").splitlines(), 1):
        if not raw.strip() or raw.startswith("#"):
            continue
        parts = raw.split("\t")
        if len(parts) < 4:
            errors.append(f"translations.tsv:{lineno}: expected key<TAB>en<TAB>ja<TAB>ko")
            continue
        key = parts[0].strip()
        translations[key] = [p.strip() for p in parts[1:4]]

unknown = sorted(set(translations) - set(entries))
if unknown:
    errors.append("translations.tsv has keys missing from module TSVs: " + ", ".join(unknown))

missing_translations = sorted(
    k for k in entries
    if k != "nav_qq_group_name" and (k not in translations or not any(translations[k]))
)
if missing_translations:
    errors.append("keys missing en/ja/ko rows in translations.tsv: " + ", ".join(missing_translations))

pat_r = re.compile(r"(?<!android\.)R\.string\.([a-z][a-z0-9_]*)")
pat_s = re.compile(r"\bS\.([a-z][a-z0-9_]*)\b")
pat_xml = re.compile(r"@string/([a-z][a-z0-9_]*)")
refs = set()

for base in ("app/src/main", "app/src/test", "app/src/androidTest"):
    base_dir = root / base
    if not base_dir.exists():
        continue
    for f in base_dir.rglob("*"):
        if not f.is_file():
            continue
        if f.name == "S.kt" or f.name == "strings.xml":
            continue
        if f.suffix in (".kt", ".java"):
            text = f.read_text(encoding="utf-8", errors="ignore")
            refs.update(pat_r.findall(text))
            refs.update(k for k in pat_s.findall(text) if k not in ("idByName", "fallbackZh"))
        elif f.suffix == ".xml":
            text = f.read_text(encoding="utf-8", errors="ignore")
            refs.update(pat_xml.findall(text))
            if "values" in f.parts:
                refs.update(re.findall(r'<string name="([^"]+)"', text))

# Keys not referenced from code/XML may still be referenced by assets/docs; check them too.
unused = set(entries) - refs
if unused:
    noncode_suffixes = (".md", ".json", ".txt", ".js", ".html", ".yaml", ".yml", ".css")
    for f in sorted(root.glob("app/src/main/**/*")):
        if not f.is_file() or f.suffix not in noncode_suffixes:
            continue
        try:
            if f.stat().st_size > 500000:
                continue
            text = f.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        for key in list(unused):
            if re.search(r"(?<![A-Za-z0-9_])" + re.escape(key) + r"(?![A-Za-z0-9_])", text):
                unused.discard(key)
        if not unused:
            break

external = set()
res_dir = root / "app/src/main/res"
if res_dir.exists():
    for xml in res_dir.glob("values*/*.xml"):
        if xml.name == "strings.xml":
            continue
        external.update(re.findall(r'<string name="([^"]+)"', xml.read_text(encoding="utf-8")))

dangling = sorted((refs - set(entries)) - external - {"app_name"})
if dangling:
    errors.append("code references keys missing from TSVs: " + ", ".join(dangling))

dead = sorted(unused)
if dead:
    errors.append("TSV keys not referenced anywhere (dead entries): " + ", ".join(dead))

# Check generated outputs stay in sync with the TSV sources.
expected_keys = set(entries)
locales = ("values", "values-en", "values-ja", "values-ko")
for locale in locales:
    strings_xml = res_dir / locale / "strings.xml"
    if not strings_xml.is_file():
        errors.append(f"missing generated resource: app/src/main/res/{locale}/strings.xml")
        continue
    names = set(re.findall(r'<string name="([^"]+)"', strings_xml.read_text(encoding="utf-8")))
    names.discard("app_name")
    diff = sorted(expected_keys ^ names)
    if diff:
        errors.append(f"{locale}/strings.xml out of sync with TSVs: " + ", ".join(diff[:20]))

s_kt = root / "app/src/main/java/app/tellev/core/i18n/S.kt"
if not s_kt.is_file():
    errors.append("missing generated S.kt")
else:
    const_names = set(re.findall(r'^\s*const val ([a-z][a-z0-9_]*) = "', s_kt.read_text(encoding="utf-8"), re.M))
    diff = sorted(expected_keys ^ const_names)
    if diff:
        errors.append("S.kt out of sync with TSVs: " + ", ".join(diff[:20]))

if errors:
    for item in errors:
        print("ERROR: " + item)
    sys.exit(1)

print(f"OK: {len(entries)} keys, translations={len(translations)}, dangling=0, unused=0, generated in sync")
'@

    $oldPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = "Continue"
        $validator | & $python.Exe @($python.Args) - $repoRoot
        $validatorCode = $LASTEXITCODE
        $ErrorActionPreference = $oldPreference
        if ($validatorCode -ne 0) {
            Add-Failure "i18n 校验未通过（退出码 $validatorCode）"
        } else {
            Write-Ok "i18n 源表与生成产物一致，无缺失 key、无未引用 key"
        }
    } catch {
        $ErrorActionPreference = $oldPreference
        Add-Failure "i18n 校验执行异常：$($_.Exception.Message)"
    }
}

# ---------------------------------------------------------------------------
# 3. Gradle 质量门禁
# ---------------------------------------------------------------------------
if ($SkipGradle) {
    Write-Step "3/3 Gradle 质量门禁"
    Write-Host "[跳过] 已指定 -SkipGradle，跳过 Gradle 校验任务" -ForegroundColor Yellow
} else {
    Write-Step "3/3 运行 Gradle 质量门禁"
    $gradlew = Join-Path $repoRoot "gradlew.bat"
    if (-not (Test-Path -LiteralPath $gradlew)) {
        Add-Failure "未找到 gradlew.bat：$gradlew"
    } else {
        $oldPreference = $ErrorActionPreference
        try {
            $ErrorActionPreference = "Continue"
            & $gradlew ":app:verifyUpdateGuides" ":app:testDebugUnitTest" ":app:lintDebug" --console=plain
            $gradleCode = $LASTEXITCODE
            $ErrorActionPreference = $oldPreference
            if ($gradleCode -ne 0) {
                Add-Failure "Gradle 质量门禁未通过（退出码 $gradleCode）"
            } else {
                Write-Ok "Gradle 质量门禁全部通过"
            }
        } catch {
            $ErrorActionPreference = $oldPreference
            Add-Failure "Gradle 质量门禁执行异常：$($_.Exception.Message)"
        }
    }
}

if ($script:Failed) {
    Write-Host "`n质量门禁未通过，请修复以上失败项。" -ForegroundColor Red
    exit 1
}

Write-Host "`n全部质量门禁通过。" -ForegroundColor Green
exit 0
