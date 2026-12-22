#!/usr/bin/env node
/**
 * Tellev 插件打包工具（零外部依赖，校验通过后产出可安装的 .tvplugin / .zip 包）
 * 用法：node plugin-sdk/tools/package-plugin.mjs <plugin-dir> [output-file]
 */
import fs from "node:fs";
import path from "node:path";
import zlib from "node:zlib";
import { validatePluginDir } from "./validate-plugin.mjs";

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    c ^= buf[i];
    for (let k = 0; k < 8; k++) c = (c >>> 1) ^ (0xedb88320 & -(c & 1));
  }
  return (c ^ 0xffffffff) >>> 0;
}

function collectFiles(rootDir) {
  const out = [];
  function walk(dir) {
    for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
      if (ent.name === ".DS_Store" || ent.name === "node_modules" || ent.name.startsWith(".git")) continue;
      const full = path.join(dir, ent.name);
      if (ent.isDirectory()) walk(full);
      else if (ent.isFile()) {
        const rel = path.relative(rootDir, full).replace(/\\/g, "/");
        out.push({ rel, data: fs.readFileSync(full) });
      }
    }
  }
  walk(rootDir);
  return out;
}

function buildZipBuffer(files) {
  const locals = [];
  const centrals = [];
  let offset = 0;

  for (const file of files) {
    const nameBuf = Buffer.from(file.rel, "utf8");
    const raw = file.data;
    const compressed = zlib.deflateRawSync(raw);
    const crc = crc32(raw);

    const local = Buffer.alloc(30 + nameBuf.length);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(0x0800, 6); // UTF-8 flag
    local.writeUInt16LE(8, 8); // deflate
    local.writeUInt16LE(0, 10);
    local.writeUInt16LE(0, 12);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(compressed.length, 18);
    local.writeUInt32LE(raw.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    local.writeUInt16LE(0, 28);
    nameBuf.copy(local, 30);

    locals.push(local, compressed);

    const central = Buffer.alloc(46 + nameBuf.length);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(0x0800, 8);
    central.writeUInt16LE(8, 10);
    central.writeUInt16LE(0, 12);
    central.writeUInt16LE(0, 14);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(compressed.length, 20);
    central.writeUInt32LE(raw.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt16LE(0, 30);
    central.writeUInt16LE(0, 32);
    central.writeUInt16LE(0, 34);
    central.writeUInt16LE(0, 36);
    central.writeUInt32LE(0, 38);
    central.writeUInt32LE(offset, 42);
    nameBuf.copy(central, 46);
    centrals.push(central);

    offset += local.length + compressed.length;
  }

  const centralBuf = Buffer.concat(centrals);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(files.length, 8);
  eocd.writeUInt16LE(files.length, 10);
  eocd.writeUInt32LE(centralBuf.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([...locals, centralBuf, eocd]);
}

const pluginDir = process.argv[2];
if (!pluginDir) {
  console.error("Usage: node package-plugin.mjs <plugin-dir> [output.tvplugin]");
  process.exit(2);
}

const validation = validatePluginDir(pluginDir);
if (!validation.valid) {
  console.error("插件校验未通过，中止打包：");
  for (const d of validation.diagnostics) console.error(`  [${d.severity}] ${d.pointer}: ${d.message}`);
  process.exit(1);
}

const { id, version } = validation.manifest;
const outFile = process.argv[3] || path.resolve(process.cwd(), `${id}-${version}.tvplugin`);
fs.mkdirSync(path.dirname(path.resolve(outFile)), { recursive: true });
const files = collectFiles(path.resolve(pluginDir));
const zipBuf = buildZipBuffer(files);
fs.writeFileSync(outFile, zipBuf);
console.log(`PACKAGED: ${outFile} (${files.length} files, ${zipBuf.length} bytes)`);
