#!/usr/bin/env node
/**
 * 根据批量校验结果生成最终书源集合。
 *
 * 用法：
 *   node tools/build-final-source-set.mjs <merged.json> <results.jsonl> <outDir> [device-report.json]
 *
 * 规则：
 *   - 只保留 verdict=USABLE 的书源；设备复验报告里 ok=true 的条目也并入
 *   - 统一启用并放入「校验通过 <日期>」分组，便于书源管理页辨认
 *   - 不修改任何规则字段
 * 输出：
 *   <outDir>/final-sources.json        可直接导入 App 的数组
 *   <outDir>/final-report.json         数量、来源、以及被排除项的原因汇总
 */

import { mkdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";

const [, , mergedPath, resultsPath, outDirArg, deviceReportPath] = process.argv;
if (!mergedPath || !resultsPath) {
  console.error("用法：node tools/build-final-source-set.mjs <merged.json> <results.jsonl> <outDir> [device-report.json]");
  process.exit(1);
}
const outDir = path.resolve(outDirArg ?? "tmp/final-sources");
await mkdir(outDir, { recursive: true });

const merged = JSON.parse(await readFile(mergedPath, "utf8"));
const byUrl = new Map();
for (const source of merged) {
  const url = String(source.bookSourceUrl ?? "").trim();
  if (url && !byUrl.has(url)) byUrl.set(url, source);
}

const results = [];
for (const line of (await readFile(resultsPath, "utf8")).split("\n")) {
  if (!line.trim()) continue;
  try {
    results.push(JSON.parse(line));
  } catch {
    // 中断时可能留下半行，忽略
  }
}
const usable = new Map();
for (const result of results) {
  if (result.verdict === "USABLE") usable.set(String(result.url).trim(), "jvm");
}

if (deviceReportPath) {
  const report = JSON.parse(await readFile(deviceReportPath, "utf8"));
  for (const row of report.verified ?? []) {
    if (row.ok) usable.set(String(row.url).trim(), "device");
  }
}

const date = new Date();
const group = `校验通过 ${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
const final = [];
const missing = [];
for (const [url, via] of usable) {
  const source = byUrl.get(url);
  if (!source) {
    missing.push(url);
    continue;
  }
  final.push({
    ...source,
    bookSourceGroup: group,
    enabled: true,
    _validation: { via },
  });
}
final.sort((a, b) => String(a.bookSourceName).localeCompare(String(b.bookSourceName), "zh-Hans-CN"));

const plain = final.map(({ _validation, ...source }) => source);
const json = JSON.stringify(plain, null, 2);
await writeFile(path.join(outDir, "final-sources.json"), json, "utf8");

const reason = {};
for (const result of results) {
  if (result.verdict === "USABLE") continue;
  const stage = (result.stages ?? []).find((item) => !item.ok);
  const key = stage ? `${stage.stage}` : "UNKNOWN";
  reason[key] = (reason[key] ?? 0) + 1;
}
const details = results
  .filter((result) => result.verdict !== "USABLE")
  .map((result) => {
    const stage = (result.stages ?? []).find((item) => !item.ok);
    return {
      name: result.name,
      url: result.url,
      verdict: result.verdict,
      stage: stage?.stage ?? "",
      detail: String(stage?.detail ?? result.verdictDetail ?? "").slice(0, 300),
    };
  });
await writeFile(
  path.join(outDir, "final-report.json"),
  JSON.stringify(
    {
      generatedAt: date.toISOString(),
      group,
      merged: merged.length,
      checked: results.length,
      usable: final.length,
      bytes: Buffer.byteLength(json),
      byStage: reason,
      missing,
      rejected: details,
    },
    null,
    2,
  ),
  "utf8",
);
console.log(
  `最终书源 ${final.length} 条（${(Buffer.byteLength(json) / 1024).toFixed(0)} KiB）→ ${path.join(outDir, "final-sources.json")}`,
);
