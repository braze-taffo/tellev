#!/usr/bin/env node
/**
 * Tellev Plugin 零依赖离线校验器（与 Kotlin PluginManifestValidator 规则保持同源对齐）
 * 用法：node plugin-sdk/tools/validate-plugin.mjs <plugin-dir> [--json]
 */
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";

const ID_RE = /^[a-z0-9][a-z0-9._-]{1,63}$/;
const SERVICE_RE = /^[a-zA-Z0-9][a-zA-Z0-9._-]{1,79}$/;
const SEMVER_RE = /^\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$/;
const VALID_PERMS = new Set([
  "character.read", "chat.read", "chat.write", "prompt.modify", "llm.invoke",
  "network", "files", "media", "clipboard", "microphone",
  "storage", "events", "service.call", "ui.register", "settings.read", "settings.write", "character.write", "worldbook.read", "worldbook.write", "preset.read", "preset.write", "creation.read", "creation.write", "wechat.read", "wechat.write", "settings.manage", "provider.manage", "media.manage", "persona.manage", "secrets.manage", "backup.manage", "compat.invoke", "service.replace",
]);
const VALID_UI_TYPES = new Set([
  "button", "menu_item", "nav_item", "setting", "status_bar", "banner", "page_entry",
]);

function checkRelPath(rootDir, rel, pointer, diagnostics) {
  if (rel == null) return;
  if (typeof rel !== "string" || !rel.trim()) {
    diagnostics.push({ pointer, severity: "error", message: "路径不能为空白" });
    return;
  }
  if (rel.startsWith("/") || rel.startsWith("\\") || rel.includes(":")) {
    diagnostics.push({ pointer, severity: "error", message: `路径 '${rel}' 必须为相对路径` });
    return;
  }
  const segs = rel.replace(/\\/g, "/").split("/");
  if (segs.some((s) => s === ".." || s === ".")) {
    diagnostics.push({ pointer, severity: "error", message: `路径 '${rel}' 禁止包含 '..' 或 '.'` });
    return;
  }
  const full = path.resolve(rootDir, rel);
  if (!full.startsWith(path.resolve(rootDir))) {
    diagnostics.push({ pointer, severity: "error", message: `路径越界: ${rel}` });
    return;
  }
  if (!fs.existsSync(full) || !fs.statSync(full).isFile()) {
    diagnostics.push({ pointer, severity: "error", message: `声明的入口文件不存在: ${rel}` });
  }
}

export function validatePluginDir(pluginDir) {
  const diagnostics = [];
  const absDir = path.resolve(pluginDir);
  if (!fs.existsSync(absDir) || !fs.statSync(absDir).isDirectory()) {
    return { valid: false, diagnostics: [{ pointer: "/", severity: "error", message: `目录不存在: ${pluginDir}` }] };
  }

  const manifestPath = path.join(absDir, "manifest.json");
  if (!fs.existsSync(manifestPath)) {
    return { valid: false, diagnostics: [{ pointer: "/", severity: "error", message: "缺少 manifest.json" }] };
  }

  let manifest;
  try {
    manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));
  } catch (err) {
    return { valid: false, diagnostics: [{ pointer: "/", severity: "error", message: `manifest.json 解析失败: ${err.message}` }] };
  }

  if (!ID_RE.test(String(manifest.id || ""))) {
    diagnostics.push({ pointer: "/id", severity: "error", message: `插件 ID '${manifest.id}' 格式不合法` });
  }
  if (manifest.official === true) {
    diagnostics.push({ pointer: "/official", severity: "warning", message: "第三方插件安装时宿主会强制忽略 official=true" });
  }
  if (!manifest.name || String(manifest.name).length > 64) {
    diagnostics.push({ pointer: "/name", severity: "error", message: "插件名称不能为空且不超过 64 字" });
  }
  if (!SEMVER_RE.test(String(manifest.version || ""))) {
    diagnostics.push({ pointer: "/version", severity: "error", message: `版本号 '${manifest.version}' 必须遵循 SemVer` });
  }
  if (manifest.minHostVersion && !SEMVER_RE.test(String(manifest.minHostVersion))) {
    diagnostics.push({ pointer: "/minHostVersion", severity: "error", message: "minHostVersion 必须遵循 SemVer" });
  }

  checkRelPath(absDir, manifest.main, "/main", diagnostics);
  checkRelPath(absDir, manifest.ui, "/ui", diagnostics);

  if (manifest.main) {
    const mainFull = path.resolve(absDir, manifest.main);
    if (fs.existsSync(mainFull)) {
      try {
        const code = fs.readFileSync(mainFull, "utf8");
        new vm.Script(`(function(module, exports, ctx) {\n${code}\n})`, { filename: manifest.main });
      } catch (err) {
        diagnostics.push({ pointer: "/main", severity: "error", message: `JS 语法检查失败: ${err.message}` });
      }
    }
  }

  for (const field of ["provides", "requires", "optional"]) {
    const arr = manifest[field] || [];
    if (!Array.isArray(arr)) {
      diagnostics.push({ pointer: `/${field}`, severity: "error", message: `${field} 必须为数组` });
      continue;
    }
    arr.forEach((svc, i) => {
      if (typeof svc !== "string" || !SERVICE_RE.test(svc) || (field === "provides" && svc.startsWith("host."))) {
        diagnostics.push({ pointer: `/${field}/${i}`, severity: "error", message: `服务名 '${svc}' 格式不合法` });
      }
    });
  }

  if (manifest.serviceSpecs !== undefined && !Array.isArray(manifest.serviceSpecs)) {
    diagnostics.push({ pointer: "/serviceSpecs", severity: "error", message: "serviceSpecs 必须为数组" });
  } else {
    (manifest.serviceSpecs || []).forEach((spec, i) => {
      if (typeof spec?.name !== "string" || !SERVICE_RE.test(spec.name) || spec.name.startsWith("host.")) {
        diagnostics.push({ pointer: `/serviceSpecs/${i}/name`, severity: "error", message: "服务名不合法或属于宿主保留空间" });
      }
    });
  }

  const perms = Array.isArray(manifest.permissions) ? manifest.permissions : [];
  if (manifest.permissions !== undefined && !Array.isArray(manifest.permissions)) {
    diagnostics.push({ pointer: "/permissions", severity: "error", message: "permissions 必须为数组" });
  }
  if (Array.isArray(perms)) {
    perms.forEach((p, i) => {
      if (!VALID_PERMS.has(p)) {
        diagnostics.push({ pointer: `/permissions/${i}`, severity: "error", message: `未知权限名 '${p}'` });
      }
    });
  }

  const seenUiIds = new Set();
  (manifest.uiContributions || []).forEach((ui, i) => {
    if (!ui.id || seenUiIds.has(ui.id)) {
      diagnostics.push({ pointer: `/uiContributions/${i}/id`, severity: "error", message: `UI 贡献 ID 重复或为空: '${ui.id}'` });
    }
    seenUiIds.add(ui.id);
    if (!ui.slot) diagnostics.push({ pointer: `/uiContributions/${i}/slot`, severity: "error", message: "slot 不能为空" });
    if (!ui.label) diagnostics.push({ pointer: `/uiContributions/${i}/label`, severity: "error", message: "label 不能为空" });
    if (ui.type && !VALID_UI_TYPES.has(ui.type)) {
      diagnostics.push({ pointer: `/uiContributions/${i}/type`, severity: "warning", message: `未知 UI 类型 '${ui.type}'` });
    }
  });

  if ((manifest.uiContributions || []).length > 0 && !perms.includes("ui.register")) {
    diagnostics.push({ pointer: "/permissions", severity: "warning", message: "声明了 uiContributions，建议同时声明 ui.register 权限" });
  }

  // 检查包内不允许符号链接
  const stack = [absDir];
  while (stack.length) {
    const cur = stack.pop();
    for (const entry of fs.readdirSync(cur, { withFileTypes: true })) {
      if (entry.isSymbolicLink()) {
        diagnostics.push({ pointer: "/", severity: "error", message: `插件目录禁止包含符号链接: ${entry.name}` });
      } else if (entry.isDirectory()) {
        stack.push(path.join(cur, entry.name));
      }
    }
  }

  return {
    valid: diagnostics.every((d) => d.severity !== "error"),
    manifest,
    diagnostics,
  };
}

if (import.meta.url === `file:///${process.argv[1].replace(/\\/g, "/")}` || process.argv[1]?.endsWith("validate-plugin.mjs")) {
  const target = process.argv[2];
  const asJson = process.argv.includes("--json");
  if (!target) {
    console.error("Usage: node validate-plugin.mjs <plugin-dir> [--json]");
    process.exit(2);
  }
  const result = validatePluginDir(target);
  if (asJson) {
    console.log(JSON.stringify(result, null, 2));
  } else {
    if (result.valid) {
      console.log(`PASS: ${result.manifest.id}@${result.manifest.version} (${result.manifest.name})`);
    } else {
      console.error(`FAIL: ${target}`);
    }
    for (const d of result.diagnostics) {
      console.log(`  [${d.severity.toUpperCase()}] ${d.pointer} - ${d.message}`);
    }
  }
  process.exit(result.valid ? 0 : 1);
}
