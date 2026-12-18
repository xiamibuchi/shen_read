#!/usr/bin/env python
"""
抓取 yckceo「源仓库」的全部书源 JSON，生成测试语料。

用途：`.corpus/` 里的旧语料（3,075 条）约 95% 已失效，需要一份新鲜的。
本脚本是语料的**唯一来源**——`.corpus/` 不入 Git，靠这个脚本重建。

数据来源结构：
    列表   https://www.yckceo.com/yuedu/shuyuan/index.html?page=N   （100 条/页）
    详情   /yuedu/shuyuan/content/id/{id}.html
    直链   /yuedu/shuyuan/json/id/{id}.json                        ← 只用这个

用法：
    py tools/fetch-yckceo.py ids          # 收集全部 id 到 .corpus/yckceo/ids.txt
    py tools/fetch-yckceo.py fetch 600    # 抓最多 600 条（可反复执行，自动续传）
    py tools/fetch-yckceo.py merge        # 合并去重，生成 merged_yckceo.json

设计约束：
- **可续传**：已下载的 id 直接跳过，中断后重跑不浪费请求
- **不删原文件**：每个 id 一个 json，便于事后排查单个书源
- **温和抓取**：并发 10，单请求超时 15s，失败重试 2 次
- 不做内容过滤，原样保留站点提供的数据
"""

import concurrent.futures
import json
import pathlib
import re
import ssl
import sys
import time
import urllib.request

BASE = "https://www.yckceo.com"
ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / ".corpus" / "yckceo"
RAW = OUT / "json"
IDS = OUT / "ids.txt"

UA = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept-Language": "zh-CN,zh;q=0.9",
    "Referer": BASE + "/yuedu/shuyuan/index.html",
}
CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE

CONCURRENCY = 10
TIMEOUT = 15
RETRY = 2


def get(url: str) -> str:
    last = None
    for attempt in range(RETRY + 1):
        try:
            req = urllib.request.Request(url, headers=UA)
            with urllib.request.urlopen(req, timeout=TIMEOUT, context=CTX) as r:
                return r.read().decode("utf-8", "ignore")
        except Exception as e:  # noqa: BLE001 - 网络错误类型太多，统一重试
            last = e
            time.sleep(1 + attempt)
    raise last


def cmd_ids() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    seen: list[str] = []
    known: set[str] = set()
    page = 1
    while True:
        try:
            html = get(f"{BASE}/yuedu/shuyuan/index.html?page={page}")
        except Exception as e:  # noqa: BLE001
            print(f"  page={page} 失败: {e}")
            break
        ids = re.findall(r"/yuedu/shuyuan/content/id/(\d+)\.html", html)
        fresh = [i for i in dict.fromkeys(ids) if i not in known]
        if not fresh:
            print(f"  page={page} 无新 id，停止")
            break
        known.update(fresh)
        seen.extend(fresh)
        print(f"  page={page}: +{len(fresh)}（累计 {len(seen)}）")
        page += 1
        if page > 500:
            print("  达到页数上限，停止")
            break

    IDS.write_text("\n".join(seen) + "\n", encoding="utf-8")
    print(f"共 {len(seen)} 个 id → {IDS}")


def fetch_one(source_id: str) -> tuple[str, bool, int]:
    """返回 (id, 成功?, 字节数)。已存在则直接跳过。"""
    dest = RAW / f"{source_id}.json"
    if dest.exists() and dest.stat().st_size > 0:
        return source_id, True, dest.stat().st_size
    try:
        text = get(f"{BASE}/yuedu/shuyuan/json/id/{source_id}.json")
        if not text.strip():
            return source_id, False, 0
        dest.write_text(text, encoding="utf-8")
        return source_id, True, len(text)
    except Exception:  # noqa: BLE001
        return source_id, False, 0


def cmd_fetch(limit: int) -> None:
    if not IDS.exists():
        print("先跑 ids 子命令")
        return
    RAW.mkdir(parents=True, exist_ok=True)
    all_ids = [line.strip() for line in IDS.read_text(encoding="utf-8").splitlines() if line.strip()]
    pending = [i for i in all_ids if not (RAW / f"{i}.json").exists()]
    print(f"总 {len(all_ids)} 个 id，待抓 {len(pending)}，本次上限 {limit}")

    batch = pending[:limit]
    done = 0
    failed = 0
    started = time.time()
    with concurrent.futures.ThreadPoolExecutor(max_workers=CONCURRENCY) as pool:
        for i, (sid, ok, size) in enumerate(pool.map(fetch_one, batch), 1):
            if ok:
                done += 1
            else:
                failed += 1
            if i % 100 == 0:
                elapsed = time.time() - started
                print(f"  {i}/{len(batch)}  成功 {done} 失败 {failed}  {elapsed:.0f}s")

    remain = len(pending) - len(batch)
    print(f"完成：成功 {done}，失败 {failed}，剩余 {max(remain, 0)}")


def load_items(text: str) -> list[dict]:
    """站点直链可能是单条对象、数组、或备份外壳，三种都吃。"""
    try:
        data = json.loads(text)
    except Exception:  # noqa: BLE001
        return []
    if isinstance(data, dict):
        for key in ("bookSources", "sources", "data"):
            inner = data.get(key)
            if isinstance(inner, list):
                return [x for x in inner if isinstance(x, dict)]
        return [data]
    if isinstance(data, list):
        return [x for x in data if isinstance(x, dict)]
    return []


def cmd_merge() -> None:
    files = sorted(RAW.glob("*.json"))
    print(f"读取 {len(files)} 个文件…")
    by_url: dict[str, dict] = {}
    total = 0
    for f in files:
        for item in load_items(f.read_text(encoding="utf-8")):
            total += 1
            url = (item.get("bookSourceUrl") or "").strip()
            name = (item.get("bookSourceName") or "").strip()
            if not url or not name:
                continue
            # 同 URL 保留字段更多的那条（更新版本通常字段也更多）
            old = by_url.get(url)
            if old is None or len(item) > len(old):
                by_url[url] = item

    merged = sorted(by_url.values(), key=lambda x: ((x.get("bookSourceName") or ""), x.get("bookSourceUrl") or ""))
    dest = ROOT / ".corpus" / "merged_yckceo.json"
    dest.write_text(json.dumps(merged, ensure_ascii=False, indent=1), encoding="utf-8")

    def blank(v):
        return not str(v or "").strip()

    def obj(v):
        if isinstance(v, dict):
            return v
        if isinstance(v, str):
            try:
                return json.loads(v)
            except Exception:  # noqa: BLE001
                return {}
        return {}

    full = [
        x for x in merged
        if not blank(x.get("searchUrl")) and obj(x.get("ruleSearch")).get("bookList")
        and obj(x.get("ruleToc")).get("chapterList") and obj(x.get("ruleContent")).get("content")
    ]
    print(f"原始条目 {total} 条 → 唯一 URL {len(merged)} 条（去重 {total - len(merged)}）")
    print(f"其中「搜索+目录+正文」完整可用：{len(full)} 条")
    print(f"写出 {dest}  ({dest.stat().st_size / 1024 / 1024:.1f} MB)")


if __name__ == "__main__":
    args = sys.argv[1:]
    if not args:
        print(__doc__)
        sys.exit(0)
    if args[0] == "ids":
        cmd_ids()
    elif args[0] == "fetch":
        cmd_fetch(int(args[1]) if len(args) > 1 else 500)
    elif args[0] == "merge":
        cmd_merge()
    else:
        print(f"未知子命令: {args[0]}")
