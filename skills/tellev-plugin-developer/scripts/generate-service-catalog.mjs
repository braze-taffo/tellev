#!/usr/bin/env node
/**
 * 自动从 Kotlin 源码 PluginModels.kt 中提取标准服务、事件、插槽与管线常量，
 * 生成最新的 JSON 接口目录，避免文档与实现脱节。
 */
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../../..");
const modelsPath = path.join(repoRoot, "app/src/main/java/app/tellev/core/plugin/PluginModels.kt");
const src = fs.readFileSync(modelsPath, "utf8");

function extractObjectConstants(objectName) {
  const blockRe = new RegExp(`object\\s+${objectName}\\s*\\{([\\s\\S]*?)\\n\\s*\\}`);
  const match = src.match(blockRe);
  if (!match) return [];
  const items = [];
  const constRe = /const\s+val\s+([A-Z0-9_]+)\s*=\s*"([^"]+)"/g;
  let m;
  while ((m = constRe.exec(match[1])) !== null) {
    items.push({ key: m[1], value: m[2] });
  }
  return items;
}

const catalog = {
  generatedFrom: "app/src/main/java/app/tellev/core/plugin/PluginModels.kt",
  services: extractObjectConstants("Services"),
  events: extractObjectConstants("Events"),
  slots: extractObjectConstants("Slots"),
  pipelineStages: extractObjectConstants("PipelineStages"),
};

const outPath = path.join(repoRoot, "plugin-sdk/service-catalog.generated.json");
fs.writeFileSync(outPath, JSON.stringify(catalog, null, 2) + "\n", "utf8");
console.log(`GENERATED: ${outPath} (services=${catalog.services.length}, events=${catalog.events.length}, slots=${catalog.slots.length}, stages=${catalog.pipelineStages.length})`);

// Keep the skill usable on its own when it is distributed separately from this checkout.
fs.copyFileSync(
  path.join(repoRoot, "docs/plugin-architecture/HOST-API.md"),
  path.join(repoRoot, "skills/tellev-plugin-developer/references/host-api.md"),
);
