#!/usr/bin/env node
/**
 * 抓取用户指定的公开书源列表，合并去重后供批量校验使用。
 *
 * 来源（2026-11-13 用户指定）：
 *   1. yckceo 源仓库第一页（100 条）
 *   2. shuyuan.yiove.com 书源列表 page=3、page=4（各 20 条）
 *   3. github.com/aoaostar/legado 书源章节里的全部直链
 *   4. shuyuan.yiove.com 指定书源合集
 *
 * 用法：
 *   node tools/fetch-source-lists.mjs [outDir]
 *
 * 输出：
 *   <outDir>/raw/*.json     每个来源一份原始 JSON（数组）
 *   <outDir>/merged.json    去重后的书源数组（按 bookSourceUrl）
 *   <outDir>/report.json    来源统计与逐条归属
 *
 * 约束：
 *   - 只读取公开接口，并发 6，失败重试 2 次
 *   - 不修改书源内容；合并不写入任何附加字段
 */

import { mkdir, readdir, readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const OUT = path.resolve(ROOT, process.argv[2] ?? "tmp/source-import-20261113");
const RAW = path.join(OUT, "raw");

const YCKCEO_BASE = "https://www.yckceo.com";
const YIOVE_SITE = "https://shuyuan.yiove.com";
const YIOVE_API = "https://shuyuan-api.yiove.com";
const AOAO_README = "https://raw.githubusercontent.com/aoaostar/legado/master/README.md";
const AOAO_BASE = "https://legado.aoaostar.com/sources";
const YIOVE_COLLECTIONS = ["577a3024-7ac3-49e9-9c49-7f2de6d2c6a9"];

const UA = {
  "User-Agent":
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
  "Accept-Language": "zh-CN,zh;q=0.9",
};

async function get(url, init = {}, tries = 3) {
  let last;
  for (let attempt = 0; attempt < tries; attempt++) {
    try {
      const res = await fetch(url, {
        ...init,
        headers: { ...UA, ...(init.headers ?? {}) },
        signal: AbortSignal.timeout(30_000),
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      return await res.text();
    } catch (error) {
      last = error;
      await new Promise((r) => setTimeout(r, 800 * (attempt + 1)));
    }
  }
  throw new Error(`${url}: ${last?.message ?? last}`);
}

async function pool(items, limit, worker) {
  const results = new Array(items.length);
  let next = 0;
  await Promise.all(
    Array.from({ length: Math.min(limit, items.length) }, async () => {
      while (true) {
        const index = next++;
        if (index >= items.length) return;
        results[index] = await worker(items[index], index);
      }
    }),
  );
  return results;
}

function asArray(value) {
  if (Array.isArray(value)) return value;
  if (value && Array.isArray(value.bookSources)) return value.bookSources;
  return [];
}

async function fetchYckceo() {
  const html = await get(`${YCKCEO_BASE}/yuedu/shuyuan/index.html`);
  const ids = [...new Set([...html.matchAll(/\/yuedu\/shuyuan\/content\/id\/(\d+)\.html/g)].map((m) => m[1]))];
  console.log(`[yckceo] 第一页 ${ids.length} 条`);
  const sources = [];
  const failures = [];
  await pool(ids, 6, async (id) => {
    try {
      const text = await get(`${YCKCEO_BASE}/yuedu/shuyuan/json/id/${id}.json`, {
        headers: { Referer: `${YCKCEO_BASE}/yuedu/shuyuan/index.html` },
      });
      const items = asArray(JSON.parse(text));
      if (items.length === 0) throw new Error("空数组");
      sources.push(...items);
    } catch (error) {
      failures.push({ id, error: String(error.message ?? error) });
    }
  });
  return { key: "yckceo", sources, failures };
}

async function fetchYiovePages() {
  const sources = [];
  const failures = [];
  // 用户给出的链接是 page=3，取该页起的前两页（3、4）。
  for (const page of [3, 4]) {
    const list = JSON.parse(
      await get(`${YIOVE_API}/shuyuan/book-sources?page=${page}&page_size=20`, {
        headers: { Origin: YIOVE_SITE, Referer: `${YIOVE_SITE}/` },
      }),
    );
    const items = list.items ?? [];
    console.log(`[yiove] page=${page} 列表 ${items.length} 条`);
    await pool(items, 6, async (item) => {
      try {
        const text = await get(`${YIOVE_API}/import/book-source/${item.id}`, {
          headers: { Origin: YIOVE_SITE, Referer: `${YIOVE_SITE}/` },
        });
        sources.push(...asArray(JSON.parse(text)));
      } catch (error) {
        failures.push({ id: item.id, name: item.name, error: String(error.message ?? error) });
      }
    });
  }
  return { key: "yiove-pages", sources, failures };
}

async function fetchYioveCollections() {
  const sources = [];
  const failures = [];
  for (const id of YIOVE_COLLECTIONS) {
    try {
      const text = await get(`${YIOVE_API}/import/book-source-collection/${id}`, {
        headers: { Origin: YIOVE_SITE, Referer: `${YIOVE_SITE}/book-source-collection/${id}` },
      });
      const items = asArray(JSON.parse(text));
      console.log(`[yiove] 合集 ${id}：${items.length} 条`);
      sources.push(...items);
    } catch (error) {
      failures.push({ id, error: String(error.message ?? error) });
    }
  }
  return { key: "yiove-collection", sources, failures };
}

async function fetchAoaostar() {
  const readme = await get(AOAO_README);
  const start = readme.indexOf('<h2 id="id_0">');
  const end = readme.indexOf('<h2 id="id_1">');
  if (start < 0 || end <= start) throw new Error("README 中找不到书源章节");
  const section = readme.slice(start, end);
  const lists = [...new Set([...section.matchAll(/https:\/\/legado\.aoaostar\.com\/sources\/([0-9a-f]+)\.json/g)].map((m) => m[1]))];
  console.log(`[aoaostar] 书源章节 ${lists.length} 个列表`);
  const sources = [];
  const failures = [];
  for (const hash of lists) {
    const text = await get(`${AOAO_BASE}/${hash}.json`);
    const items = asArray(JSON.parse(text));
    console.log(`  - ${hash}: ${items.length} 条`);
    sources.push(...items);
  }
  return { key: "aoaostar", sources, failures };
}

function originOf(item) {
  const url = item?.bookSourceUrl;
  return typeof url === "string" && url.trim() ? url.trim() : null;
}

async function main() {
  await mkdir(RAW, { recursive: true });
  const fetched = [];
  for (const task of [fetchYckceo, fetchYiovePages, fetchAoaostar, fetchYioveCollections]) {
    try {
      fetched.push(await task());
    } catch (error) {
      console.error(`抓取失败 ${task.name}:`, error);
      fetched.push({ key: task.name, sources: [], failures: [{ error: String(error) }] });
    }
  }

  const merged = [];
  const seen = new Set();
  const index = new Map();
  const duplicates = [];
  for (const group of fetched) {
    for (const source of group.sources) {
      const url = originOf(source);
      if (!url) continue;
      if (seen.has(url)) {
        duplicates.push({ url, name: source.bookSourceName ?? "", kept: index.get(url) });
        continue;
      }
      seen.add(url);
      index.set(url, source.bookSourceName ?? "");
      merged.push(source);
    }
    await writeFile(path.join(RAW, `${group.key}.json`), JSON.stringify(group.sources, null, 2), "utf8");
  }

  const empty = merged.filter((s) => !s.bookSourceName || !s.searchUrl);
  await writeFile(path.join(OUT, "merged.json"), JSON.stringify(merged, null, 2), "utf8");
  await writeFile(
    path.join(OUT, "report.json"),
    JSON.stringify(
      {
        generatedAt: new Date().toISOString(),
        groups: fetched.map((g) => ({ key: g.key, count: g.sources.length, failures: g.failures })),
        merged: merged.length,
        duplicates: duplicates.length,
        missingNameOrSearchUrl: empty.map((s) => s.bookSourceUrl ?? s.bookSourceName ?? "(?)"),
      },
      null,
      2,
    ),
    "utf8",
  );
  console.log(`合并去重后 ${merged.length} 条 → ${path.join(OUT, "merged.json")}`);
  const files = await readdir(RAW);
  console.log(`原始文件：${files.join(", ")}`);
}

await main();
