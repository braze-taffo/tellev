import assert from "node:assert/strict";
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { Script } from "node:vm";
import { validatePluginDir } from "./validate-plugin.mjs";
import { validatePluginDir as validateSkill } from "../../skills/tellev-plugin-developer/scripts/validate-plugin.mjs";

const root = fileURLToPath(new URL("../../", import.meta.url));
const skill = "skills/tellev-plugin-developer";
const read = file => readFileSync(join(root, file), "utf8");
const catalog = JSON.parse(read("plugin-sdk/service-catalog.generated.json"));
const schema = JSON.parse(read("plugin-sdk/schemas/manifest.schema.json"));
const types = read("plugin-sdk/tellev-plugin-sdk.d.ts");
const values = name => catalog[name].map(entry => entry.value);

test("Kotlin catalog, TypeScript, manifest schema and Skill describe the same hooks", () => {
  const kotlin = read(catalog.generatedFrom);
  for (const [key, block, guide] of [
    ["slots", "Slots", "ui"], ["events", "Events", "events"], ["pipelineStages", "PipelineStages", "events"]
  ]) {
    const source = kotlin.split("object " + block + " {")[1].split(/\r?\n\s*}/)[0];
    const live = Array.from(source.matchAll(/const val \w+ = "([^"]+)"/g), match => match[1]);
    assert.deepEqual(live, values(key));
    const docs = read(skill + "/references/" + guide + ".md");
    for (const name of live) {
      assert.ok(types.includes('"' + name + '"'), "Missing type for " + name);
      assert.ok(docs.includes(name), "Missing guide entry for " + name);
    }
  }
  assert.deepEqual(new Set(schema.properties.uiContributions.items.properties.slot.enum), new Set(values("slots")));
  assert.equal(read("plugin-sdk/tools/validate-plugin.mjs"), read(skill + "/scripts/validate-plugin.mjs"));
});

test("every service has an SDK name and a self-contained developer reference", () => {
  const kotlin = read(catalog.generatedFrom).split("object Services {")[1].split(/\r?\n\s*}/)[0];
  const live = Array.from(kotlin.matchAll(/const val \w+ = "([^"]+)"/g), match => match[1]);
  assert.deepEqual(live, values("services"));
  const mapping = read("docs/plugin-architecture/MODULE-MAPPING.md");
  const guides = ["services", "host-api", "modules"].map(name => read(skill + "/references/" + name + ".md")).join("\n");
  for (const name of live) {
    assert.ok(types.includes('"' + name + '"'), "Missing SDK service " + name);
    assert.ok(guides.includes(name), "Missing reference " + name);
    if (!name.startsWith("host.")) {
      assert.ok(mapping.includes("`" + name + "`"), "Missing default provider in module table for " + name);
    }
  }
  assert.equal(read("docs/plugin-architecture/HOST-API.md"), read(skill + "/references/host-api.md"));
  assert.ok(schema.properties.uiContributions.items.properties.type.enum.includes("widget"));
});

test("the gallery provider keeps the manager reachable and loads a local viewer", () => {
  const path = "examples/plugins/community-pocket/";
  const handlers = new Map();
  const sandbox = {module: {exports: {}}, ctx: { provide: (name, fn) => handlers.set(name, fn) }};
  new Script(read(path + "main.js") + "\nmodule.exports.activate(ctx);").runInNewContext(sandbox, {timeout: 1000});
  const {tabs} = handlers.get("app.tabs")({available:["chat","characters","world","extensions","settings","wechat"]});
  assert.equal(tabs.at(-1), "extensions");
  const page = handlers.get("media.library.ui")().page;
  assert.ok(tabs.some(row => row.page === page));
  const html = read(path + page);
  new Script(html.split("<script>")[1].split("</script>")[0]);
});

test("the reference plugin demonstrates each slot once and registers all four text stages", () => {
  const plugin = "examples/plugins/community-story-markers/";
  const manifest = JSON.parse(read(plugin + "manifest.json"));
  const slots = manifest.uiContributions.map(item => item.slot);
  const stages = [];
  const sandbox = {
    module: { exports: {} },
    ctx: {
      permissions: {check: () => false},
      ui: {register: item => slots.push(item.slot), onAction() {}},
      on() {}, pipeline: {register: stage => stages.push(stage)}
    }
  };
  // Only the in-tree example is executed, never user-supplied packages.
  new Script(read(plugin + "main.js") + "\nmodule.exports.activate(ctx);").runInNewContext(sandbox, { timeout: 1000 });
  assert.deepEqual(slots.sort(), values("slots").sort());
  assert.deepEqual(stages.sort(), values("pipelineStages").filter(name => !name.startsWith("prompt.")).sort());
});

test("the SDK and standalone Skill validate every example and template", () => {
  for (const folder of ["examples/plugins", "examples/modules", skill + "/templates"]) {
    for (const entry of readdirSync(join(root, folder), { withFileTypes: true })) {
      if (!entry.isDirectory()) continue;
      const dir = join(root, folder, entry.name);
      const result = validatePluginDir(dir);
      assert.deepEqual(validateSkill(dir), result);
      assert.equal(result.valid, true, dir + JSON.stringify(result.diagnostics));
    }
  }
});

test("invalid slot, target, event and permission combinations cannot be packaged", t => {
  const dir = mkdtempSync(join(tmpdir(), "tellev-contract-"));
  t.after(() => rmSync(dir, {recursive: true, force: true}));
  const item = { id: "button", slot: "chat.header", label: "Test" };
  const manifest = { id: "example.fixture", name: "Test", version: "1.0.0", main: "main.js", permissions: ["ui.register"] };
  writeFileSync(join(dir, "main.js"), "module.exports = {activate() {}};");
  const validate = (patch, expected) => {
    writeFileSync(join(dir, "manifest.json"), JSON.stringify({ ...manifest, ...patch }));
    const result = validatePluginDir(dir);
    assert.deepEqual(validateSkill(dir), result);
    if (!expected) assert.equal(result.valid, true, JSON.stringify(result.diagnostics));
    else {
      assert.equal(result.valid, false, JSON.stringify(patch));
      assert.ok(result.diagnostics.some(d => d.severity === "error" && d.pointer === expected), JSON.stringify(result.diagnostics));
    }
  };
  for (const slot of values("slots")) validate({ uiContributions: [{ ...item, slot }] });
  for (const event of values("events")) {
    validate({ listens: [event], permissions: ["events", "chat.read", "character.read", "wechat.read", "media"] });
    if (event !== "config.changed") validate({ publishes: [event], permissions: ["events"] }, "/publishes");
    if (/^(chat|generation|character|social\.wechat|audio|media)\./.test(event)) validate({ listens: [event], permissions: ["events"] }, "/permissions");
  }
  writeFileSync(join(dir, "index.html"), "<!doctype html><p>Example</p>");
  const widget = { ...item, type: "widget", action: "open_ui", target: "index.html" };
  validate({ uiContributions: [widget] });
  validate({ uiContributions: [{...widget, action: "invoke_action"}] }, "/uiContributions/0/action");
  for (const slot of ["chat.background", "chat.message.menu"]) {
    validate({ uiContributions: [{...widget, slot}] }, "/uiContributions/0/slot");
  }
  validate({ permissions: [], uiContributions: [item] }, "/permissions");
  validate({ uiContributions: [item, item] }, "/uiContributions/1/id");
  validate({ uiContributions: null }, "/uiContributions");
  validate({ listens: 7 }, "/listens");
  validate({ publishes: ["demo.updated"] }, "/permissions");
  for (const [field, change] of [
    ["slot", {slot: "chat.missing"}], ["label", {label: " "}], ["order", {order: 1.2}],
    ["action", {action: "bad"}], ["target", {action: "open_ui", target: "missing.html"}],
    ["target", {action: "open_ui"}], ["target", {action: "emit_event", target: "chat.message.saved"}],
    ["action", {action: "emit_event", target: "example.custom"}]
  ]) validate({ uiContributions: [{ ...item, ...change }] }, "/uiContributions/0/" + field);
});
