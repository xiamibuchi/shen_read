"""Fetch three public search scripts serially to understand how results load."""
import hashlib
import json
import re
import urllib.robotparser
from pathlib import Path

import dictionary_sources as sources
import zdic_dictionary as zdic

workspace = Path("build/dictionary-sources/zdic-public-search-probe")
report = Path("build/dictionary-reports/zdic-public-search-assets.json")
client = zdic.Client(workspace, allow_search_assets=True)
robots = urllib.robotparser.RobotFileParser()
robots.parse(Path("build/dictionary-sources/zdic/policy-history/8cb94bbf73502f574dd92da281469f689b6cb633fa5df679fdbfe577d2d81e9c.robots.txt").read_text(encoding="utf8").splitlines())
items = []
with zdic.single_process(zdic.CONTROL):
    for path in ("/assets/js/search-auth-bridge.js",):
        url = zdic.ROOT + path
        if not robots.can_fetch(zdic.USER_AGENT, url):
            raise ValueError("robots.txt 禁止公开脚本：" + url)
        body, meta = client._fetch_one(url, refresh=True)
        if meta["status"] != 200:
            if meta["status"] in (403, 429, 503):
                zdic.protective_backoff(client, meta)
            raise ValueError(f"公开脚本返回 HTTP {meta['status']}，停止")
        text = body.decode("utf8")
        snippets = [text[max(0, m.start()-120):min(len(text), m.end()+180)] for m in re.finditer(r"/api/|fetch\(|XMLHttpRequest|无结果|没有找到|未找到|暂无", text)]
        items.append({"url": url, "status": meta["status"], "sha256": meta["sha256"], "snippets": snippets[:30]})
        print(json.dumps(items[-1], ensure_ascii=False), flush=True)
sources.write_json(report, {"items": items})
