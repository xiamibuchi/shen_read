#!/usr/bin/env node
/**
 * 批量书源的域名存活预筛。
 *
 * 3400 条聚合书源里大量域名已经不存在；直接逐条跑规则会把时间花在 DNS 失败上。
 * 这里只做 DNS 解析（不访问站点），可快速把死域名分离出来。
 *
 * 用法：node tools/prefilter-source-hosts.mjs <merged.json> <outDir>
 * 输出：<outDir>/alive.json、<outDir>/dead.json、<outDir>/hosts.json
 */

import { mkdir, readFile, writeFile } from "node:fs/promises";
import dns from "node:dns/promises";
import path from "node:path";

const [, , inputPath, outDirArg] = process.argv;
if (!inputPath) {
  console.error("用法：node tools/prefilter-source-hosts.mjs <merged.json> <outDir>");
  process.exit(1);
}
const outDir = path.resolve(outDirArg ?? path.dirname(inputPath));
await mkdir(outDir, { recursive: true });

const sources = JSON.parse(await readFile(inputPath, "utf8"));

function hostOf(raw) {
  const text = String(raw ?? "").trim();
  try {
    return new URL(text.replace(/#.*$/, "")).hostname.toLowerCase();
  } catch {
    return null;
  }
}

const byHost = new Map();
for (const source of sources) {
  const host = hostOf(source.bookSourceUrl);
  if (!host) continue;
  if (!byHost.has(host)) byHost.set(host, []);
  byHost.get(host).push(source);
}

const hosts = [...byHost.keys()];
console.log(`共 ${sources.length} 条书源 / ${hosts.length} 个域名`);

const results = new Map();
let next = 0;
async function worker() {
  while (true) {
    const index = next++;
    if (index >= hosts.length) return;
    const host = hosts[index];
    let ok = false;
    let detail = "";
    for (let attempt = 0; attempt < 2 && !ok; attempt++) {
      try {
        const addresses = await dns.lookup(host, { all: true });
        ok = addresses.length > 0;
        detail = addresses.map((a) => a.address).slice(0, 2).join(",");
      } catch (error) {
        detail = String(error?.code ?? error?.message ?? error);
      }
    }
    results.set(host, { host, ok, detail });
    if ((index + 1) % 200 === 0) console.log(`  ${index + 1}/${hosts.length}`);
  }
}
await Promise.all(Array.from({ length: 8 }, worker));

const alive = [];
const dead = [];
for (const [host, list] of byHost) {
  const state = results.get(host);
  for (const source of list) (state?.ok ? alive : dead).push(source);
}
await writeFile(path.join(outDir, "alive.json"), JSON.stringify(alive, null, 2), "utf8");
await writeFile(path.join(outDir, "dead.json"), JSON.stringify(dead, null, 2), "utf8");
await writeFile(
  path.join(outDir, "hosts.json"),
  JSON.stringify([...results.values()].sort((a, b) => Number(b.ok) - Number(a.ok)), null, 2),
  "utf8",
);
const aliveHosts = [...results.values()].filter((r) => r.ok).length;
console.log(`域名可解析 ${aliveHosts}/${hosts.length}；书源存活 ${alive.length}，死亡 ${dead.length}`);
console.log(`输出：${outDir}`);
