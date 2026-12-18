"""Serial, restart-safe HanDian requests. All network access passes one rate gate.

Only verified common-reference targets are collected. HanDian values win conflicts
in the exported Chinese package; old values remain in provenance for auditing.
No parallel requests, browser assets or automatic retries.
"""

from __future__ import annotations

import argparse
import hashlib
import gzip
import json
import os
import posixpath
import re
import sqlite3
import sys
import time
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import urllib.robotparser
import unicodedata
import zipfile
from collections import Counter
from contextlib import closing
from html.parser import HTMLParser
from dataclasses import dataclass, field
from contextlib import contextmanager
from pathlib import Path

import dictionary_sources as sources
import dictionary_catalog as catalog
import dictionary_pack as pack
from dictionary_stats import single_character_kind

ROOT = "https://zdic.net"
USER_AGENT = "ShenReadDictionaryResearch/1.0"
MIN_INTERVAL = 5.0
ACTIVE_SECONDS = 10 * 60
REST_SECONDS = 60
MAX_PAGE_BYTES = 2 * 1024 * 1024
CONTROL = Path(__file__).resolve().parents[1] / "build/dictionary-sources/zdic-control"
ADAPTER_VERSION = 2
DEFAULT_REFERENCES = Path(__file__).resolve().parents[1] / "dictionaries/maintenance/common-references/manifest.json"
SELECTION = "common-only"
CONFLICT_POLICY = "zdic-preferred"
COMMON_CATEGORIES = tuple(catalog.KINDS.values())


class StopRequested(ValueError):
    pass


def stable_id(kind, *values):
    digest = hashlib.sha256(pack.json_bytes(["zdic-v1", kind, *values])).hexdigest()
    if kind == "reading":
        import base64
        return "r_" + base64.b32encode(bytes.fromhex(digest)).decode().lower()[:12]
    return kind + "." + digest[:32]


class VisibleText(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts, self.hidden = [], 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self.hidden += 1

    def handle_endtag(self, tag):
        if tag in ("script", "style") and self.hidden:
            self.hidden -= 1

    def handle_data(self, data):
        if not self.hidden and data.strip():
            self.parts.append(" ".join(data.split()))


def visible_text(data):
    parser = VisibleText()
    parser.feed(data.decode("utf-8-sig"))
    return "\n".join(parser.parts)


@dataclass
class Node:
    tag: str
    attrs: dict = field(default_factory=dict)
    children: list = field(default_factory=list)

    def nodes(self):
        for child in self.children:
            if isinstance(child, Node):
                yield child
                yield from child.nodes()

    def has(self, name):
        return name in self.attrs.get("class", "").split()

    def public(self):
        return (self.tag not in ("script", "style") and "hidden" not in self.attrs
                and self.attrs.get("aria-hidden") != "true"
                and not set(self.attrs.get("class", "").split()).intersection(
                    {"gate-section", "member-only", "members-only", "login-required", "paywall", "vip-content"}))

    def public_nodes(self):
        if self.public():
            for child in self.children:
                if isinstance(child, Node) and child.public():
                    yield child
                    yield from child.public_nodes()

    def text(self):
        if not self.public():
            return ""
        if self.tag == "img":
            return self.attrs.get("alt", "")
        return " ".join(" ".join(child.text() if isinstance(child, Node) else child for child in self.children).split())


class Document(HTMLParser):
    def __init__(self, data):
        super().__init__()
        self.root = Node("root")
        self.stack = [self.root]
        self.count = 0
        self.feed(data.decode("utf-8-sig"))
        self.close()

    def handle_starttag(self, tag, attrs):
        self.count += 1
        pack.require(self.count <= 50000 and len(self.stack) < 128, "页面节点或嵌套超过安全上限")
        node = Node(tag, dict(attrs))
        self.stack[-1].children.append(node)
        if tag not in ("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr"):
            self.stack.append(node)

    def handle_endtag(self, tag):
        for index in range(len(self.stack) - 1, 0, -1):
            if self.stack[index].tag == tag:
                self.stack = self.stack[:index]
                break

    def handle_data(self, text):
        self.stack[-1].children.append(text)


def inspect_cache(client, word):
    key = hashlib.sha256(word_url(word).encode()).hexdigest()
    cache = client.directory / "pages" / key[:2]
    if not (cache / (key + ".json")).exists():
        cache = client.directory / "pages"
    path = cache / (key + ".body")
    compressed = path.with_name(key + ".html.gz")
    data = gzip.decompress(compressed.read_bytes()) if compressed.exists() else path.read_bytes()
    doc = Document(data)
    result = []
    for node in doc.root.nodes():
        classes, node_id = node.attrs.get("class", ""), node.attrs.get("id", "")
        if classes or node_id:
            direct = " ".join(child for child in node.children if isinstance(child, str)).strip()
            result.append({"tag": node.tag, "id": node_id, "class": classes, "directText": direct[:100]})
    return result[:350]


def pinyin_values(text, single):
    values = re.split(r"[,，、;；/]+", text)
    if single:
        values = [part for value in values for part in value.split()]
    return list(dict.fromkeys(unicodedata.normalize("NFC", " ".join(value.split())) for value in values if value.strip()))


def parse_page(word, data):
    doc = Document(data)
    nodes = list(doc.root.public_nodes())
    titles = [node.text() for node in nodes if node.tag == "title"]
    title = " ".join(titles)
    if any(marker in title for marker in ("验证码", "安全验证", "访问验证", "Access Denied", "Just a moment")):
        raise ValueError("网站返回验证或限制页面，停止采集")
    main = next((node for node in nodes if node.attrs.get("id") == "main-content"), None)
    if not main:
        raise ValueError("未找到预期正文结构；不能把页面改版当作缺词，停止采集")
    glyph = next((n for n in main.public_nodes() if n.attrs.get("id") == "glyph-img"), None)
    headers = [n for n in main.public_nodes() if n.tag == "h1"]
    is_character = glyph is not None
    if is_character:
        pack.require(len(word) == 1 and glyph.attrs.get("alt") == word, "请求词头与单字页面不一致，停止采集")
    else:
        head = next((n for n in main.public_nodes() if n.has("word-headword")), None)
        if head is None:
            row = next((n for n in main.public_nodes() if n.has("word-headword-row")), None)
            head = next((n for n in row.nodes() if n.has("dict-section__char")), None) if row else None
        if head is None:
            head = headers[0] if headers else None
        if head is None or head.text() != word:
            # This is explicit negative evidence, unlike a changed/empty layout.
            if any(marker in main.text() for marker in ("未找到", "没有找到", "暂无此词", "查无此字")):
                return {"status": "not-found", "word": word, "pageTitle": title}
            raise ValueError("请求词头与词语页面不一致或页面改版，停止采集")
    entry = {"id": stable_id("entry", word), "headword": word, "aliases": [], "readings": [], "senses": [], "sourceRefs": ["zdic"]}
    readings, senses = {}, {}

    def register(text):
        ids = []
        for value in pinyin_values(text, is_character):
            reading = {"id": stable_id("reading", "pinyin", value), "scheme": "pinyin", "text": value}
            pack.require(reading["id"] not in readings or readings[reading["id"]] == reading, "读音短 ID 冲突")
            readings[reading["id"]] = reading
            ids.append(reading["id"])
        return ids

    meta = next((n for n in main.public_nodes() if n.has("char-meta")), main)
    for node in meta.public_nodes():
        if node.has("meta-pinyin"):
            register(node.text())
    character = {}
    for row in meta.public_nodes():
        if not row.has("meta-row"):
            continue
        label = None
        for node in row.children:
            if not isinstance(node, Node):
                continue
            if node.has("meta-badge"):
                label = node.text()
            elif label:
                value = node.text()
                if label == "部首" and node.has("meta-radical") and value:
                    character["radical"] = value
                elif label in ("总笔画", "總筆畫") and value.isdecimal():
                    character["strokes"] = int(value)
                elif label in ("字形结构", "字形結構") and value:
                    character["structure"] = value
                elif label in ("简体", "简体字", "簡體", "簡體字", "繁体", "繁体字", "繁體", "繁體字"):
                    kind = "simplified" if label[0] in "简簡" else "traditional"
                    forms = [n.text() for n in [node, *node.nodes()] if n.tag == "a" and len(n.text()) == 1]
                    if forms:
                        character.setdefault(kind, []).extend(forms)
    for node in main.public_nodes():
        if node.has("word-headword-variant"):
            entry["aliases"].extend(n.text() for n in node.nodes() if n.tag == "a" and n.text() != word)
    section_id = "jbjs" if is_character else "xxjs"
    section = next((n for n in main.public_nodes() if n.attrs.get("id") == section_id), None)
    if section:
        if is_character:
            groups = [n for n in section.public_nodes() if n.has("jbjs-reading")]
            for group in groups:
                for head in (n for n in group.public_nodes() if n.has("jbjs-reading__head")):
                    for variant in (n for n in head.public_nodes() if n.has("jbjs-ftz")):
                        if any(n.tag == "img" and n.attrs.get("title") in ("繁体字", "繁體字") for n in variant.public_nodes()):
                            form = variant.text().strip("（）() \t\r\n")
                            if len(form) == 1 and form != word:
                                character.setdefault("traditional", []).append(form)
                py = next((n.text() for n in group.public_nodes() if n.has("jbjs-reading__py")), "")
                ids = register(py)
                for node in group.public_nodes():
                    if node.has("jbjs-item__def") and node.text():
                        gloss = node.text()
                        sense = {"id": stable_id("sense", word, ids, gloss), "readingIds": ids, "gloss": gloss}
                        senses[sense["id"]] = sense
        else:
            current = []
            for node in section.public_nodes():
                if node.has("xxjs-reading-head"):
                    py = next((n.text() for n in node.public_nodes() if n.has("xxjs-reading__py")), "")
                    current = register(py)
                elif node.has("xxjs-item__def") and node.text():
                    gloss = node.text()
                    sense = {"id": stable_id("sense", word, current, gloss), "readingIds": list(current), "gloss": gloss}
                    senses[sense["id"]] = sense
    if not is_character:
        idiom = next((n for n in main.public_nodes() if n.attrs.get("id") == "cy"), None)
        if idiom:
            for line in (n for n in idiom.public_nodes() if n.has("idiom-entry__line")):
                label = next((n.text() for n in line.public_nodes() if n.has("idiom-entry__label")), "")
                gloss = next((n.text() for n in line.public_nodes() if n.has("idiom-entry__text")), "")
                if label in ("解释", "解釋") and gloss:
                    sense = {"id": stable_id("sense", word, [], gloss), "readingIds": [], "gloss": gloss}
                    senses[sense["id"]] = sense
        guoyu = next((n for n in main.public_nodes() if n.attrs.get("id") == "gyjs"), None)
        if guoyu:
            for group in (n for n in guoyu.public_nodes() if n.has("gy-reading")):
                py = next((n.text() for n in group.public_nodes() if n.has("gy-reading__py")), "")
                ids = register(py)
                for node in group.public_nodes():
                    if node.has("gy-sense__def") and node.text():
                        gloss = node.text()
                        sense = {"id": stable_id("sense", word, ids, gloss), "readingIds": ids, "gloss": gloss}
                        senses[sense["id"]] = sense
    entry["aliases"] = sorted(set(entry["aliases"]))
    entry["readings"], entry["senses"] = list(readings.values()), list(senses.values())
    if is_character and character:
        for kind in ("simplified", "traditional"):
            if kind in character:
                character[kind] = sorted(set(character[kind]))
        entry["character"] = character
    if not (entry["readings"] or entry["senses"] or character):
        raise ValueError("页面身份匹配但未提取到公开基础资料，停止采集以检查页面结构")
    pack.validate_entry(entry, {"zdic"})
    pack.require(len(pack.json_bytes(entry)) <= pack.MAX_LINE_BYTES, "单条数据超过格式上限，不截断释义")
    return {"status": "parsed", "word": word, "pageTitle": title, "entry": entry, "section": section_id,
            "metadataFields": sorted(character), "adapterVersion": ADAPTER_VERSION}


@contextmanager
def single_process(directory):
    """OS-held advisory lock: process exit releases it, including crashes."""
    directory.mkdir(parents=True, exist_ok=True)
    with (directory / "worker.lock").open("a+b") as stream:
        stream.seek(0, os.SEEK_END)
        if not stream.tell():
            stream.write(b"0")
            stream.flush()
        stream.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            raise ValueError("已有采集进程运行；单进程锁禁止并发启动") from error
        try:
            yield
        finally:
            stream.seek(0)
            if os.name == "nt":
                msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(stream.fileno(), fcntl.LOCK_UN)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Client:
    def __init__(self, directory, interval=MIN_INTERVAL, *, opener=None, clock=time.time,
                 monotonic=time.monotonic, sleep=time.sleep, control=CONTROL, allow_public_search=False, allow_search_assets=False):
        if interval < MIN_INTERVAL:
            raise ValueError("请求间隔不能小于 5 秒")
        self.directory = Path(directory)
        self.allow_public_search = allow_public_search
        self.allow_search_assets = allow_search_assets
        self.directory.mkdir(parents=True, exist_ok=True)
        self.interval = interval
        self.clock, self.monotonic, self.sleep = clock, monotonic, sleep
        self.opener = opener or urllib.request.build_opener(NoRedirect()).open
        self.previous_start = None
        self.network_requests_started = 0
        self.cache_delta = 0
        self.gate = Path(control) / "rate.json"
        self.gate.parent.mkdir(parents=True, exist_ok=True)
        self.schedule_path = self.gate.parent / "schedule.json"
        self.schedule = json.loads(self.schedule_path.read_text(encoding="utf-8")) if self.schedule_path.exists() else {}
        self.cycle_deadline = (self.monotonic() + max(0, self.schedule["cycleStartedAt"] + ACTIVE_SECONDS - self.clock())
                               if self.schedule.get("cycleStartedAt") is not None else None)
        self.rest_deadline = (self.monotonic() + max(0, self.schedule["restUntil"] - self.clock())
                              if self.schedule.get("restUntil") is not None else None)
        self.rest_announced = False

    def periodic_rest(self):
        """Called before every actual request, including redirect hops and policy refreshes."""
        if self.schedule.get("restUntil") is None and self.cycle_deadline is not None and self.monotonic() >= self.cycle_deadline:
            self.schedule["restStartedAt"] = self.clock()
            self.schedule["restUntil"] = self.clock() + REST_SECONDS
            self.rest_deadline = self.monotonic() + REST_SECONDS
            sources.write_json(self.schedule_path, self.schedule)
            with (self.gate.parent / "rests.jsonl").open("a", encoding="utf-8") as stream:
                stream.write(json.dumps({**self.schedule, "activeSeconds": ACTIVE_SECONDS, "restSeconds": REST_SECONDS}) + "\n")
        if self.schedule.get("restUntil") is not None:
            remaining = max(0, self.schedule["restUntil"] - self.clock(), self.rest_deadline - self.monotonic())
            if remaining > 0:
                if not self.rest_announced:
                    set_worker_status(self, "resting", restUntil=self.schedule["restUntil"],
                                      reason=f"采集满 {ACTIVE_SECONDS // 60} 分钟，暂停 {REST_SECONDS // 60} 分钟")
                    self.rest_announced = True
                return remaining
            self.schedule = {}
            self.cycle_deadline = self.rest_deadline = None
            self.rest_announced = False
            sources.write_json(self.schedule_path, self.schedule)
            set_worker_status(self, "running", reason="定时暂停结束，继续串行采集")
        return 0.0

    def wait(self):
        # Persist the next permitted start before sending. Cross-process restarts
        # obey the same deadline; monotonic time protects a running process.
        state = json.loads(self.gate.read_text(encoding="utf-8")) if self.gate.exists() else {}
        last_finished = state.get("lastFinishedAt")
        if last_finished is None:
            # Older rate files did not record completion separately. Read the last
            # global request so a change from a shorter interval cannot skip 5 s.
            log = self.gate.parent / "requests.jsonl"
            if log.exists() and log.stat().st_size:
                with log.open("rb") as stream:
                    stream.seek(max(0, log.stat().st_size - 65536))
                    lines = stream.read().splitlines()
                if lines:
                    last_finished = json.loads(lines[-1])["finishedAt"]
        while True:
            if (self.directory / "STOP").exists():
                raise StopRequested("收到停止标记，不再开始下一次请求")
            remaining = max(self.periodic_rest(), state.get("nextAllowedAt", 0) - self.clock(),
                0.0 if last_finished is None else last_finished + self.interval - self.clock(),
                0.0 if self.previous_start is None else self.previous_start + self.interval - self.monotonic())
            if remaining <= 0:
                break
            self.sleep(min(remaining, 1.0))
        self.previous_start = self.monotonic()
        if self.cycle_deadline is None:
            self.schedule = {"cycleStartedAt": self.clock()}
            self.cycle_deadline = self.monotonic() + ACTIVE_SECONDS
            sources.write_json(self.schedule_path, self.schedule)
        sources.write_json(self.gate, {"nextAllowedAt": self.clock() + self.interval, "lastFinishedAt": last_finished})

    def fetch(self, url, *, refresh=False, max_age=None, allowed=None):
        original = url
        for _ in range(4):
            pack.require(allowed is None or allowed(url), "robots.txt 禁止重定向目标，停止运行")
            data, meta = self._fetch_one(url, refresh=refresh, max_age=max_age)
            if meta["status"] not in (301, 302, 303, 307, 308):
                return data, {**meta, "requestedUrl": original, "resolvedUrl": url}
            if not meta["location"]:
                raise ValueError("重定向缺少 Location，停止运行")
            url = urllib.parse.urljoin(url, meta["location"])
        raise ValueError("重定向超过 4 层，停止运行")

    def _fetch_one(self, url, *, refresh=False, max_age=None):
        parsed = urllib.parse.urlsplit(url)
        if parsed.scheme != "https" or parsed.hostname not in ("zdic.net", "www.zdic.net") or parsed.port not in (None, 443):
            raise ValueError("只允许汉典站点的 HTTPS 地址")
        normalized_path = posixpath.normpath(urllib.parse.unquote(parsed.path))
        search_query = urllib.parse.parse_qs(parsed.query, keep_blank_values=True, strict_parsing=True) if parsed.query and self.allow_public_search and normalized_path == "/search" else {}
        allowed_search = (self.allow_public_search and normalized_path == "/search" and set(search_query) == {"q"}
                          and len(search_query["q"]) == 1 and 0 < len(search_query["q"][0]) <= 200)
        allowed_asset = (self.allow_search_assets and normalized_path in ("/assets/js/search/search-result.js", "/assets/js/search/route-flow.js", "/assets/js/search/search-init.js", "/assets/js/search-auth-bridge.js")
                         and (not parsed.query or re.fullmatch(r"v=[0-9]+", parsed.query) is not None))
        if (parsed.fragment or parsed.username or parsed.password or (parsed.query and not (allowed_search or allowed_asset))
                or not (normalized_path in ("/", "/robots.txt", "/terms") or normalized_path.startswith("/hans/") or allowed_search or allowed_asset)):
            raise ValueError("请求或重定向超出公开词条与规则页面范围，停止运行")
        key = hashlib.sha256(url.encode()).hexdigest()
        cache = self.directory / "pages" / key[:2]
        legacy = self.directory / "pages"
        if (legacy / (key + ".json")).exists():
            cache = legacy
        cache.mkdir(parents=True, exist_ok=True)
        body_path, meta_path = cache / (key + ".body"), cache / (key + ".json")
        compressed_path = cache / (key + ".html.gz")
        if not refresh and (body_path.exists() or compressed_path.exists()) and meta_path.exists():
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
            if compressed_path.exists():
                with gzip.open(compressed_path, "rb") as stream:
                    data = stream.read(MAX_PAGE_BYTES + 1)
            else:
                data = body_path.read_bytes()
            pack.require(len(data) <= MAX_PAGE_BYTES, "页面缓存超过长度上限")
            if meta["url"] != url or hashlib.sha256(data).hexdigest() != meta["sha256"]:
                raise ValueError("页面缓存散列不符，停止运行")
            if max_age is None or self.clock() - meta["finishedAt"] < max_age:
                return data, {**meta, "cached": True}
        self.wait()
        started = self.clock()
        request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "identity"})
        response = None
        failure = None
        try:
            try:
                if (self.directory / "STOP").exists():
                    raise StopRequested("收到停止标记，不再开始下一次请求")
                self.network_requests_started += 1
                response = self.opener(request, timeout=30)
            except urllib.error.HTTPError as error:
                response = error
            with response:
                data = response.read(MAX_PAGE_BYTES + 1)
                if len(data) > MAX_PAGE_BYTES:
                    raise ValueError("汉典响应超过 2 MiB，停止运行")
                status = response.status
                meta = {"url": url, "status": status, "startedAt": started, "finishedAt": self.clock(),
                    "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(),
                    "contentType": response.headers.get("Content-Type", ""),
                    "location": response.headers.get("Location"), "retryAfter": response.headers.get("Retry-After"),
                    "cached": False, "minimumIntervalSeconds": self.interval,
                    "activeSeconds": ACTIVE_SECONDS, "restSeconds": REST_SECONDS}
        except Exception as error:
            failure = {"url": url, "startedAt": started, "finishedAt": self.clock(),
                       "status": "network-error", "errorType": type(error).__name__,
                       "minimumIntervalSeconds": self.interval, "activeSeconds": ACTIVE_SECONDS, "restSeconds": REST_SECONDS}
            raise
        finally:
            # Even a failed/slow request gets a cooldown AFTER completion. This
            # is stricter than the configured interval between starts and never overlaps.
            self.previous_start = self.monotonic()
            finished = self.clock()
            sources.write_json(self.gate, {"nextAllowedAt": finished + self.interval, "lastFinishedAt": finished})
            if failure:
                self.log(failure)
        before_bytes = sum(p.stat().st_size for p in (compressed_path, meta_path) if p.exists())
        with tempfile.TemporaryDirectory(prefix="zdic-cache-", dir=cache) as temp:
            staged = Path(temp) / "page.gz"
            staged.write_bytes(gzip.compress(data, mtime=0))
            staged.replace(compressed_path)
        sources.write_json(meta_path, meta)
        self.cache_delta += compressed_path.stat().st_size + meta_path.stat().st_size - before_bytes
        self.log(meta)
        return data, meta

    def log(self, meta):
        paths = {self.directory / "requests.jsonl", self.gate.parent / "requests.jsonl"}
        for path in paths:
            with path.open("a", encoding="utf-8") as log:
                log.write(json.dumps(meta, ensure_ascii=False) + "\n")


def protective_backoff(client, meta):
    delay = 300.0
    if meta.get("retryAfter"):
        from email.utils import parsedate_to_datetime
        try:
            delay = max(delay, float(meta["retryAfter"]))
        except ValueError:
            try:
                delay = max(delay, parsedate_to_datetime(meta["retryAfter"]).timestamp() - client.clock())
            except (ValueError, TypeError, OverflowError):
                pass
    sources.write_json(client.gate, {"nextAllowedAt": client.clock() + delay, "lastFinishedAt": client.clock()})
    return delay


def policy(client, *, refresh=False):
    data, meta = client.fetch(ROOT + "/robots.txt", max_age=86400, refresh=refresh)
    if meta["status"] != 200:
        if meta["status"] in (403, 429, 503):
            protective_backoff(client, meta)
        raise ValueError(f"robots.txt 返回 HTTP {meta['status']}，未开始词条采集")
    text = data.decode("utf-8-sig")
    pack.require(re.search(r"(?im)^\s*user-agent\s*:", text) is not None and "<html" not in text.lower(),
                 "robots.txt 不是可识别的规则文件，停止采集")
    robots = urllib.robotparser.RobotFileParser()
    robots.set_url(ROOT + "/robots.txt")
    robots.parse(text.splitlines())
    delay = robots.crawl_delay(USER_AGENT) or robots.crawl_delay("*") or 0
    client.interval = max(client.interval, float(delay))
    result = {"robotsUrl": ROOT + "/robots.txt", "robotsSha256": meta["sha256"], "robots": text,
        "intervalSeconds": client.interval, "probeAllowed": robots.can_fetch(USER_AGENT, ROOT + "/hans/中")}
    if result["probeAllowed"]:
        data, home_meta = client.fetch(ROOT + "/", refresh=refresh)
        if home_meta["status"] != 200:
            if home_meta["status"] in (403, 429, 503):
                protective_backoff(client, home_meta)
            raise ValueError(f"站点主页返回 HTTP {home_meta['status']}")
        result["homepage"] = {"status": home_meta["status"], "sha256": home_meta["sha256"], "bytes": len(data)}
        if robots.can_fetch(USER_AGENT, ROOT + "/terms/"):
            terms, terms_meta = client.fetch(ROOT + "/terms/", max_age=86400, refresh=refresh)
            if terms_meta["status"] != 200:
                if terms_meta["status"] in (403, 429, 503):
                    protective_backoff(client, terms_meta)
                raise ValueError(f"站点条款返回 HTTP {terms_meta['status']}")
            terms_text = visible_text(terms)
            result["terms"] = {"url": ROOT + "/terms/", "status": terms_meta["status"],
                               "sha256": terms_meta["sha256"], "textPreview": terms_text[:12000],
                               "declaredLicense": "CC0-1.0" if re.search(r"[汉漢]典奉行\s*CC0\s*1\.0", terms_text) else "unverified"}
            history = client.directory / "policy-history"
            history.mkdir(exist_ok=True)
            (history / (terms_meta["sha256"] + ".terms.txt")).write_text(terms_text, encoding="utf-8")
    history = client.directory / "policy-history"
    history.mkdir(exist_ok=True)
    (history / (meta["sha256"] + ".robots.txt")).write_text(text, encoding="utf-8")
    sources.write_json(client.directory / "policy.json", result)
    return result


def word_url(word):
    if not word or len(word) > 200 or word != word.strip() or any(c in word for c in "/\\?#%") or any(ord(c) < 32 or 0xD800 <= ord(c) <= 0xDFFF for c in word):
        raise ValueError("无效词头")
    return ROOT + "/hans/" + urllib.parse.quote(word, safe="")


def eligible(word, scope):
    if not isinstance(word, str) or not any(single_character_kind(c) == "han" for c in word):
        return False
    if (scope == "characters" and len(word) != 1) or (scope == "words" and len(word) == 1):
        return False
    try:
        word_url(word)
        return True
    except ValueError:
        return False


def connect(directory, *, readonly=False):
    path = (Path(directory) / "queue.sqlite").resolve()
    return sqlite3.connect(path.as_uri() + ("?mode=ro" if readonly else "?mode=rw"), uri=True, timeout=10)


def plan(directory, folders, references=DEFAULT_REFERENCES, scope="all"):
    directory = Path(directory).resolve()
    pack.require(scope in ("characters", "words", "all"), "无效采集范围")
    pack.require(not (directory / "queue.sqlite").exists(), "已有计划，续跑用 run；更新数据请使用新的工作目录")
    folders = [Path(folder).resolve() for folder in folders]
    references, standards = catalog.reference_manifest(references)
    reference_hash = sources.sha256_file(references)
    pack.require(len(set(folders)) == len(folders), "词库输入重复")
    pack.require(not any(directory.is_relative_to(folder) or folder.is_relative_to(directory) for folder in [*folders, references.parent]),
                 "采集工作目录不能与原词库或标准目录重叠")
    directory.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="zdic-plan-", dir=directory) as temp:
        staged = Path(temp) / "queue.sqlite"
        with closing(sqlite3.connect(staged)) as db:
            db.executescript("""PRAGMA journal_mode=DELETE; PRAGMA synchronous=FULL;
                PRAGMA cache_size=-8192; PRAGMA temp_store=FILE;
                CREATE TABLE meta(key TEXT PRIMARY KEY,value BLOB) WITHOUT ROWID;
                CREATE TABLE targets(kind TEXT,word TEXT,key TEXT,PRIMARY KEY(kind,word)) WITHOUT ROWID;
                CREATE INDEX target_keys ON targets(kind,key);
                CREATE TABLE target_refs(kind TEXT,word TEXT,value BLOB);
                CREATE TABLE queue(word TEXT PRIMARY KEY,category TEXT,priority INTEGER,status TEXT DEFAULT 'pending',
                    candidate BLOB,comparison BLOB,error TEXT,checked_at REAL) WITHOUT ROWID;
                CREATE INDEX work_order ON queue(status,priority,word);
                CREATE TABLE baseline_entries(dictionary_id TEXT,entry_id TEXT,headword TEXT,character BLOB,readings BLOB,
                    chinese_senses INTEGER,PRIMARY KEY(dictionary_id,entry_id)) WITHOUT ROWID;
                CREATE TABLE baseline_matches(word TEXT,dictionary_id TEXT,entry_id TEXT,
                    PRIMARY KEY(word,dictionary_id,entry_id)) WITHOUT ROWID;
            """)
            ready, standard_info = catalog.load_targets(db, references, standards)
            inputs, ignored = [], Counter()

            def add_word(word):
                if not eligible(word, scope):
                    ignored["outsideScopeOrUnsupportedHeadword"] += 1
                    return False
                kind = "characters" if len(word) == 1 else "words"
                match = db.execute("SELECT 1 FROM targets WHERE kind=? AND word=?", (catalog.KINDS[kind], word)).fetchone()
                if not match:
                    ignored["notInVerifiedCommonTargets"] += 1
                    return False
                category = catalog.KINDS[kind]
                priority = 0 if len(word) == 1 else 10000
                db.execute("INSERT OR IGNORE INTO queue(word,category,priority) VALUES (?,?,?)", (word, category, priority))
                return True

            for _, word in db.execute("SELECT kind,word FROM targets ORDER BY kind,word"):
                add_word(word)  # Keep standard targets even when no dictionary has them.
            seen_dictionaries = set()
            for folder in folders:
                manifest = pack.load_json((folder / "manifest.json").read_text(encoding="utf-8"))
                ids = pack.validate_manifest(manifest)
                pack.require(manifest["sourceLanguage"] == "zh", "汉典基准输入须为中文词头")
                pack.require(manifest["dictionaryId"] not in seen_dictionaries, "同一词库不能同时提供多个版本")
                seen_dictionaries.add(manifest["dictionaryId"])
                files = sorted((folder / "entries").glob("*.jsonl"))
                pack.require(files, "基准词库缺少 entries/*.jsonl")
                count, hashes = 0, {}
                for path in files:
                    pack.require(path.resolve().is_relative_to(folder), "基准文件位于词库目录外")
                    before = sources.sha256_file(path)
                    for _, entry in catalog.records(path):
                        pack.validate_entry(entry, ids)
                        count += 1
                        pack.require(count <= pack.MAX_ENTRIES, "基准词库超过单包上限")
                        db.execute("INSERT INTO baseline_entries VALUES (?,?,?,?,?,?)", (manifest["dictionaryId"], entry["id"], entry["headword"],
                            pack.json_bytes(entry.get("character", {})), pack.json_bytes([r["text"] for r in entry["readings"] if r["scheme"] == "pinyin"]),
                            len(entry["senses"]) if manifest["targetLanguage"] == "zh" else 0))
                        forms = {entry["headword"], *entry["aliases"]}
                        for kind in ("simplified", "traditional"):
                            forms.update(entry.get("character", {}).get(kind, []))
                        for word in forms:
                            if eligible(word, scope):
                                db.execute("INSERT INTO baseline_matches VALUES (?,?,?)", (word, manifest["dictionaryId"], entry["id"]))
                                add_word(word)
                        if count % 20000 == 0:
                            db.commit()
                    pack.require(sources.sha256_file(path) == before, "制定计划时原词库发生变化")
                    hashes[path.relative_to(folder).as_posix()] = before
                pack.require(count, "基准词库为空")
                inputs.append({"dictionaryId": manifest["dictionaryId"], "dataVersion": manifest["dataVersion"], "entries": count, "entryFilesSha256": hashes})
                unresolved = folder / "provenance/redirects.jsonl"
                if unresolved.is_file():
                    for _, row in catalog.records(unresolved):
                        if not row.get("targetEntryIds"):
                            add_word(row["headword"])
                            for word in row.get("directTargets", []):
                                add_word(word)
                records_path = folder / "provenance/records.jsonl"
                if records_path.is_file():
                    for _, row in catalog.records(records_path):
                        exists = db.execute("SELECT 1 FROM baseline_entries WHERE dictionary_id=? AND entry_id=?", (manifest["dictionaryId"], row["entryId"])).fetchone()
                        if not exists:
                            add_word(row["title"])
            counts = dict(db.execute("SELECT category,count(*) FROM queue GROUP BY category"))
            total = sum(counts.values())
            characters = db.execute("SELECT count(*) FROM queue WHERE length(word)=1").fetchone()[0]
            required = set(catalog.KINDS) if scope == "all" else {scope}
            blocked = sorted(required - ready)
            summary = {"format": "zdic-research-plan", "version": 2, "scope": scope, "targets": total,
                "selection": SELECTION, "conflictPolicy": CONFLICT_POLICY,
                "planningState": "blocked-references" if blocked else "ready", "blockedReferenceKinds": blocked,
                "singleCharacters": characters, "multiCharacterWords": total - characters, "categories": counts,
                "standards": standard_info, "inputs": inputs, "ignored": dict(ignored),
                "minimumHoursAtTwoSeconds": round(total * 2 / 3600, 2),
                "minimumHoursAtConfiguredInterval": round(total * MIN_INTERVAL / 3600, 2),
                "minimumIntervalSeconds": MIN_INTERVAL, "activeSeconds": ACTIVE_SECONDS, "restSeconds": REST_SECONDS,
                "note": "仅采集经完整标准名单确认的常用目标；标准缺项也保留。扩展项、未分类项与未入选别名不采集。冲突以汉典为准。"}
            pack.require(sources.sha256_file(references) == reference_hash, "制定计划期间标准清单发生变化")
            summary["referenceManifestSha256"] = reference_hash
            summary["planSha256"] = hashlib.sha256(pack.json_bytes(summary)).hexdigest()
            db.execute("INSERT INTO meta VALUES (?,?)", ("plan", pack.json_bytes(summary)))
            db.commit()
        staged.replace(directory / "queue.sqlite")
    sources.write_json(directory / "plan.json", summary)
    return {key: summary[key] for key in ("scope", "selection", "conflictPolicy", "planningState", "blockedReferenceKinds", "targets", "singleCharacters", "multiCharacterWords", "categories", "minimumHoursAtTwoSeconds", "planSha256")}


def restrict_common(directory, references=DEFAULT_REFERENCES):
    """Offline migration: physically remove non-whitelisted queue rows and invalidate trial."""
    directory = Path(directory).resolve()
    references, standards = catalog.reference_manifest(references)
    reference_hash = sources.sha256_file(references)
    with closing(connect(directory)) as db:
        db.execute("BEGIN IMMEDIATE")
        previous = pack.load_json(db.execute("SELECT value FROM meta WHERE key='plan'").fetchone()[0].decode())
        before = db.execute("SELECT count(*) FROM queue").fetchone()[0]
        db.execute("DELETE FROM target_refs")
        db.execute("DELETE FROM targets")
        ready, standard_info = catalog.load_targets(db, references, standards)
        scope = previous["scope"]
        required = set(catalog.KINDS) if scope == "all" else {scope}
        if scope != "all":
            db.execute("DELETE FROM target_refs WHERE kind!=?", (catalog.KINDS[scope],))
            db.execute("DELETE FROM targets WHERE kind!=?", (catalog.KINDS[scope],))
        db.execute("DELETE FROM queue WHERE NOT EXISTS (SELECT 1 FROM targets t WHERE t.word=queue.word)")
        removed = before - db.execute("SELECT count(*) FROM queue").fetchone()[0]
        for kind, word in db.execute("SELECT kind,word FROM targets ORDER BY kind,word").fetchall():
            pack.require(eligible(word, scope), "标准常用目标不适合公开词条查询")
            priority = 0 if len(word) == 1 else 10000
            db.execute("INSERT INTO queue(word,category,priority) VALUES (?,?,?) ON CONFLICT(word) DO UPDATE SET category=excluded.category,priority=excluded.priority", (word, kind, priority))
        counts = dict(db.execute("SELECT category,count(*) FROM queue GROUP BY category"))
        total = sum(counts.values())
        characters = db.execute("SELECT count(*) FROM queue WHERE length(word)=1").fetchone()[0]
        blocked = sorted(required - ready)
        summary = {**previous, "version": 2, "selection": SELECTION, "conflictPolicy": CONFLICT_POLICY,
            "planningState": "blocked-references" if blocked else "ready", "blockedReferenceKinds": blocked,
            "targets": total, "singleCharacters": characters, "multiCharacterWords": total - characters,
            "categories": counts, "standards": standard_info, "referenceManifestSha256": reference_hash,
            "minimumHoursAtTwoSeconds": round(total * 2 / 3600, 2),
            "minimumHoursAtConfiguredInterval": round(total * MIN_INTERVAL / 3600, 2),
            "minimumIntervalSeconds": MIN_INTERVAL, "activeSeconds": ACTIVE_SECONDS, "restSeconds": REST_SECONDS,
            "note": "仅采集完整标准名单内的常用字词；缺项保留，未入选及未分类项不采集；冲突采用汉典值。"}
        summary.pop("planSha256", None)
        summary["planSha256"] = hashlib.sha256(pack.json_bytes(summary)).hexdigest()
        pack.require(sources.sha256_file(references) == reference_hash, "筛选期间标准清单发生变化")
        db.execute("UPDATE meta SET value=? WHERE key='plan'", (pack.json_bytes(summary),))
        for word, raw in db.execute("SELECT word,candidate FROM queue WHERE status='parsed'"):
            entry = pack.load_json(raw.decode())["entry"]
            db.execute("UPDATE queue SET comparison=? WHERE word=?", (pack.json_bytes(compare_candidate(db, word, entry)), word))
        audit = {"format": "zdic-common-restriction", "previousPlanSha256": previous["planSha256"],
            "planSha256": summary["planSha256"], "previousTargets": before, "removedTargets": removed,
            "retainedTargets": total, "selection": SELECTION, "conflictPolicy": CONFLICT_POLICY,
            "planningState": summary["planningState"], "blockedReferenceKinds": blocked}
        db.execute("INSERT OR REPLACE INTO meta VALUES ('common-restriction',?)", (pack.json_bytes(audit),))
        db.commit()
    sources.write_json(directory / "plan.json", summary)
    sources.write_json(directory / "common-restriction.json", audit)
    sources.write_json(directory / "trial.json", {"passed": False, "reason": "常用范围或优先规则更新；必须重新试运行"})
    sources.write_json(directory / "worker-status.json", {"state": summary["planningState"], "targets": total, "blockedReferenceKinds": blocked})
    return audit


def require_common_plan(db):
    info = pack.load_json(db.execute("SELECT value FROM meta WHERE key='plan'").fetchone()[0].decode())
    pack.require(info.get("selection") == SELECTION and info.get("conflictPolicy") == CONFLICT_POLICY,
                 "旧计划不符合仅常用、汉典优先规则；先执行 restrict-common")
    pack.require(not info.get("blockedReferenceKinds"),
                 "完整常用名单尚未就绪：" + "、".join(info.get("blockedReferenceKinds", [])) + "；先导入所选版本名单，再执行 restrict-common")
    pack.require(info["targets"] > 0, "没有经标准名单确认的常用目标，停止采集")
    invalid = db.execute("SELECT 1 FROM queue q WHERE q.category NOT IN (?,?) OR NOT EXISTS "
        "(SELECT 1 FROM targets t WHERE t.word=q.word AND t.kind=q.category) LIMIT 1", COMMON_CATEGORIES).fetchone()
    pack.require(not invalid, "计划包含未确认常用的词头；先执行 restrict-common")
    return info


def compare_candidate(db, word, entry):
    updates, conflicts, baseline_ids = [], [], []
    candidate_char = entry.get("character", {})
    char_values = {field: [] for field in ("radical", "strokes", "structure", "simplified", "traditional")}
    old_readings, has_chinese_senses = set(), False
    for dictionary_id, entry_id, headword, raw_character, raw_readings, count in db.execute(
        "SELECT e.dictionary_id,e.entry_id,e.headword,e.character,e.readings,e.chinese_senses FROM baseline_matches m "
        "JOIN baseline_entries e ON e.dictionary_id=m.dictionary_id AND e.entry_id=m.entry_id WHERE m.word=? ORDER BY e.dictionary_id,e.entry_id", (word,)):
        baseline_ids.append({"dictionaryId": dictionary_id, "entryId": entry_id})
        character = pack.load_json(raw_character.decode())
        for field, value in (character.items() if headword == word else []):
            if value not in char_values[field]:
                char_values[field].append(value)
        old_readings.update("".join(unicodedata.normalize("NFC", r).casefold().split()) for r in pack.load_json(raw_readings.decode()))
        has_chinese_senses |= count > 0
    for field, value in candidate_char.items():
        old = char_values[field]
        if not old:
            updates.append({"field": "character." + field, "value": value})
        elif value not in old:
            conflicts.append({"field": "character." + field, "current": old, "zdic": value,
                              "selected": value, "selectedSource": "zdic", "resolution": "replace"})
    new_pinyin = [r["text"] for r in entry["readings"] if "".join(unicodedata.normalize("NFC", r["text"]).casefold().split()) not in old_readings]
    return {"baselineEntryIds": baseline_ids, "fillMissingFields": updates, "conflicts": conflicts,
        "additionalPinyin": new_pinyin, "addsChineseExplanation": bool(entry["senses"]) and not has_chinese_senses,
        "hasBaseline": bool(baseline_ids), "conflictPolicy": CONFLICT_POLICY,
        "resolvedFields": [{"field": "character." + field, "value": value, "source": "zdic"}
                           for field, value in sorted(candidate_char.items())],
        "readingsResolution": {"source": "zdic", "readingIds": [r["id"] for r in entry["readings"]]},
        "chineseSensesResolution": {"source": "zdic", "senseIds": [s["id"] for s in entry["senses"]]},
        "note": "导出采用汉典字段、读音及汉汉释义，冲突选择汉典值；旧值只用于追溯，不混入新包。单字字形字段仅与同一词头比较，英译数据单独保留。"}


def rate_audit(directory):
    path = Path(directory) / "requests.jsonl"
    previous, previous_interval, total, smallest, violations = None, 2.0, 0, None, 0
    if path.exists():
        with path.open(encoding="utf-8") as stream:
            for raw in stream:
                record = json.loads(raw)
                if previous is not None:
                    gap = record["startedAt"] - previous
                    smallest = gap if smallest is None else min(smallest, gap)
                    # Records predating the policy change required two seconds.
                    violations += gap < previous_interval - 0.000001
                previous = record["finishedAt"]
                previous_interval = record.get("minimumIntervalSeconds", 2.0)
                total += 1
    return {"networkRequests": total, "minimumGapAfterCompletionSeconds": smallest, "violations": violations}


def status(directory):
    directory = Path(directory)
    if not (directory / "queue.sqlite").is_file():
        return {"status": "no-plan", "network": rate_audit(directory)}
    with closing(connect(directory, readonly=True)) as db:
        states = dict(db.execute("SELECT status,count(*) FROM queue GROUP BY status"))
        raw = db.execute("SELECT value FROM meta WHERE key='plan'").fetchone()[0]
        info = pack.load_json(raw.decode())
    worker_path = directory / "worker-status.json"
    worker = pack.load_json(worker_path.read_text(encoding="utf-8")) if worker_path.exists() else None
    return {"scope": info["scope"], "selection": info.get("selection"), "conflictPolicy": info.get("conflictPolicy"),
        "planningState": info.get("planningState"), "blockedReferenceKinds": info.get("blockedReferenceKinds", []),
        "targets": info["targets"], "states": states, "worker": worker, "network": rate_audit(directory)}


def worker_rules(client, *, refresh=False):
    rules = policy(client, refresh=refresh)
    pack.require(rules["probeAllowed"], "robots.txt 不允许词条采集，停止运行")
    pack.require(rules.get("terms", {}).get("status") == 200 and rules["terms"]["declaredLicense"] == "CC0-1.0",
                 "站点许可声明不再匹配已核查的 CC0 条款，停止运行并保留已采集数据")
    robots = urllib.robotparser.RobotFileParser()
    robots.parse(rules["robots"].splitlines())
    return rules, robots


def set_worker_status(client, state, **details):
    sources.write_json(client.directory / "worker-status.json", {"state": state, "pid": os.getpid(),
        "updatedAt": time.time(), "intervalSeconds": client.interval,
        "activeSeconds": ACTIVE_SECONDS, "restSeconds": REST_SECONDS, **details})


def collect_one(client, db, word, rules, robots, *, refresh=False):
    url = word_url(word)
    pack.require(robots.can_fetch(USER_AGENT, url), f"robots.txt 禁止查询 {word}，停止运行")
    data, meta = client.fetch(url, refresh=refresh, allowed=lambda target: robots.can_fetch(USER_AGENT, target))
    if meta["status"] in (403, 429, 503):
        # Manual resume still obeys Retry-After, including HTTP-date syntax.
        delay = protective_backoff(client, meta)
        raise ValueError(f"HTTP {meta['status']}，已停止；至少等待 {int(delay)} 秒并检查站点状态后手动续跑")
    if meta["status"] == 404:
        result = {"status": "not-found", "word": word}
    else:
        pack.require(meta["status"] == 200, f"词条返回 HTTP {meta['status']}，停止运行")
        pack.require("html" in meta["contentType"].lower(), "词条未返回 HTML，停止运行")
        result = parse_page(word, data)
    result.update(response=meta, termsSha256=rules["terms"]["sha256"], robotsSha256=rules["robotsSha256"])
    comparison = compare_candidate(db, word, result["entry"]) if result["status"] == "parsed" else None
    db.execute("UPDATE queue SET status=?,candidate=?,comparison=?,error=NULL,checked_at=? WHERE word=?",
        (result["status"], pack.json_bytes(result), pack.json_bytes(comparison), time.time(), word))
    db.commit()
    return result, comparison


def trial(client, words=None):
    with closing(connect(client.directory)) as db:
        info = require_common_plan(db)
        if words is None:
            defaults = ["中", "重", "书", "行", "读书"]
            words = [word for word in defaults if db.execute("SELECT 1 FROM queue WHERE word=?", (word,)).fetchone()]
            # Small or word-only plans still need representative tests within their whitelist.
            for word, in db.execute("SELECT word FROM queue ORDER BY priority,word LIMIT 12"):
                if len(words) < 3 and word not in words:
                    words.append(word)
        pack.require(3 <= len(words) <= 12 and len(set(words)) == len(words), "试运行须为 3–12 个不同的计划内词头")
        for word in words:
            pack.require(db.execute("SELECT 1 FROM queue WHERE word=?", (word,)).fetchone(), f"试运行词头不在计划内：{word}")
        receipt_path = client.directory / "trial.json"
        sources.write_json(receipt_path, {"passed": False, "state": "running", "words": words})
        rules, robots = worker_rules(client)
        examples, counts = [], Counter()
        current_word = None
        set_worker_status(client, "trial-running", words=words)
        try:
            for word in words:
                current_word = word
                result, comparison = collect_one(client, db, word, rules, robots)
                counts[result["status"]] += 1
                entry = result.get("entry", {})
                examples.append({"word": word, "status": result["status"], "character": entry.get("character"),
                    "pinyin": [r["text"] for r in entry.get("readings", [])], "senseCount": len(entry.get("senses", [])),
                    "fillMissingFields": [v["field"] for v in comparison["fillMissingFields"]] if comparison else [],
                    "conflictCount": len(comparison["conflicts"]) if comparison else 0})
            audit = rate_audit(client.directory)
            pack.require(audit["violations"] == 0, "请求日志发现限速异常，禁止全量运行")
            if info["singleCharacters"]:
                pack.require(any(e["character"] and {"radical", "strokes", "structure"} <= e["character"].keys() and e["senseCount"] for e in examples),
                             "试运行未覆盖单字的部首、笔画、结构与释义，禁止全量运行")
            if info["multiCharacterWords"]:
                pack.require(any(len(e["word"]) >= 2 and e["senseCount"] for e in examples), "全词库试运行必须覆盖至少一个多字词")
            receipt = {"passed": True, "adapterVersion": ADAPTER_VERSION,
                "adapterSha256": sources.sha256_file(Path(__file__)), "planSha256": info["planSha256"],
                "testedAt": time.time(), "counts": dict(counts), "network": audit, "examples": examples,
                "termsSha256": rules["terms"]["sha256"], "robotsSha256": rules["robotsSha256"]}
            sources.write_json(receipt_path, receipt)
            set_worker_status(client, "trial-passed", checked=len(examples))
            return receipt
        except Exception as error:
            if current_word:
                db.execute("UPDATE queue SET status='failed',error=? WHERE word=?", (str(error), current_word))
                db.commit()
            sources.write_json(receipt_path, {"passed": False, "error": str(error), "words": words, "examples": examples})
            set_worker_status(client, "trial-failed", word=current_word, error=str(error))
            raise


def run(client, *, max_items=None, retry_errors=False, max_cache_gib=5):
    with closing(connect(client.directory, readonly=True)) as db:
        require_common_plan(db)
        priority = db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='priority_tasks'").fetchone()
        if priority:
            pack.require(not db.execute("SELECT 1 FROM priority_tasks WHERE status IN ('pending','failed','incomplete') LIMIT 1").fetchone(),
                         "优先任务尚未结束；请使用优先采集工具，避免处理范围外词条")
    pack.require(not (client.directory / "STOP").exists(), "存在停止标记；确定续跑时使用 run --resume")
    receipt_path = client.directory / "trial.json"
    pack.require(receipt_path.is_file(), "必须先试运行；缺少 trial.json")
    receipt = pack.load_json(receipt_path.read_text(encoding="utf-8"))
    pack.require(receipt.get("passed") and receipt.get("adapterSha256") == sources.sha256_file(Path(__file__)),
                 "试运行未通过或工具代码已变化，必须重新试运行后再全量执行")
    if max_items is not None:
        pack.integer(max_items, "max-items")
    pack.require(max_cache_gib > 0, "缓存容量限制必须大于零")
    with closing(connect(client.directory)) as db:
        db.execute("PRAGMA journal_mode=WAL")
        info = require_common_plan(db)
        pack.require(receipt["planSha256"] == info["planSha256"], "计划与试运行不一致，须重新试运行")
        failed = {row[0] for row in db.execute("SELECT word FROM queue WHERE status='failed'")}
        pack.require(not failed or retry_errors, "上次请求或解析失败，检查日志后使用 --retry-errors 手动续跑；不会自动重试")
        if retry_errors:
            db.execute("UPDATE queue SET status='pending',error=NULL WHERE status='failed'")
            db.commit()
        rules, robots = worker_rules(client)
        policy_checked = client.monotonic()
        cache_bytes = sum(p.stat().st_size for p in (client.directory / "pages").rglob("*") if p.is_file())
        previous_cache_delta = client.cache_delta
        current_word, checked, consecutive_missing = None, 0, 0
        set_worker_status(client, "running", checkedThisRun=0, totalTargets=info["targets"])
        print(f"开始串行采集：计划 {info['targets']} 项；请求结束后至少等待 {client.interval:g} 秒；"
              f"每 {ACTIVE_SECONDS // 60} 分钟暂停 {REST_SECONDS // 60} 分钟；PID {os.getpid()}", flush=True)
        try:
            while max_items is None or checked < max_items:
                if (client.directory / "STOP").exists():
                    set_worker_status(client, "stopped", checkedThisRun=checked, reason="收到 STOP；当前请求结束后已停止")
                    return status(client.directory)
                pack.require(cache_bytes <= max_cache_gib * 1024**3, "页面缓存达到容量上限，已停止；导出/整理后手动续跑")
                import shutil
                pack.require(shutil.disk_usage(client.directory).free > 512 * 1024**2, "工作磁盘剩余空间不足 512 MiB，已停止")
                if client.monotonic() - policy_checked >= 23 * 3600:
                    rules, robots = worker_rules(client)
                    policy_checked = client.monotonic()
                row = db.execute("SELECT word FROM queue WHERE status='pending' ORDER BY priority,word LIMIT 1").fetchone()
                if row is None:
                    set_worker_status(client, "completed", checkedThisRun=checked)
                    return status(client.directory)
                current_word = row[0]
                result, _ = collect_one(client, db, current_word, rules, robots, refresh=current_word in failed)
                checked += 1
                cache_bytes += client.cache_delta - previous_cache_delta
                previous_cache_delta = client.cache_delta
                consecutive_missing = consecutive_missing + 1 if result["status"] == "not-found" else 0
                pack.require(consecutive_missing < 20, "连续 20 个未找到结果，已停止以检查站点与计划，避免无效请求")
                set_worker_status(client, "running", word=current_word, checkedThisRun=checked, lastResult=result["status"])
                if checked % 100 == 0:
                    print(f"本次已处理 {checked} 项；最近：{current_word}（{result['status']}）", flush=True)
            remaining = db.execute("SELECT 1 FROM queue WHERE status='pending' LIMIT 1").fetchone()
            set_worker_status(client, "paused-budget" if remaining else "completed", checkedThisRun=checked,
                              reason="达到本次 max-items；可直接续跑" if remaining else "计划完成")
            return status(client.directory)
        except StopRequested:
            set_worker_status(client, "stopped", checkedThisRun=checked, reason="收到 STOP；未开始下一次请求")
            return status(client.directory)
        except Exception as error:
            if current_word:
                db.execute("UPDATE queue SET status='failed',error=? WHERE word=?", (str(error), current_word))
                db.commit()
            set_worker_status(client, "failed", word=current_word, checkedThisRun=checked, error=str(error))
            raise


def export(directory, output, data_version, *, references=DEFAULT_REFERENCES, allow_partial=False):
    directory, output = Path(directory).resolve(), Path(output).resolve()
    archive_path = output.with_name(output.name + ".source.zip")
    pack.integer(data_version, "dataVersion")
    pack.require(not output.exists() and not archive_path.exists(), "源包或输出目录已存在，请使用新版本目录")
    pack.require(not output.is_relative_to(directory) and not directory.is_relative_to(output), "导出目录不能与采集目录重叠")
    references = Path(references).resolve()
    with closing(connect(directory, readonly=True)) as db:
        db.execute("BEGIN")  # One consistent snapshot while a WAL-mode worker continues.
        info = require_common_plan(db)
        pack.require(sources.sha256_file(references) == info["referenceManifestSha256"], "标准声明与采集计划不同，导出前须使用计划中的标准版本")
        states = dict(db.execute("SELECT status,count(*) FROM queue GROUP BY status"))
        complete = states.get("pending", 0) == 0 and states.get("failed", 0) == 0
        pack.require(complete or allow_partial, "采集尚未完成；预览导出须显式指定 --allow-partial，不冒充全量包")
        pack.require(states.get("parsed", 0) > 0, "没有可导出的已解析词条")
        manifest = {"format": pack.FORMAT, "formatVersion": 1, "dictionaryId": "zdic.zh-zh", "name": "汉典常用汉汉基础词库",
            "dataVersion": data_version, "sourceLanguage": "zh", "targetLanguage": "zh", "sampleData": not complete,
            "sources": [{"id": "zdic", "name": "汉典 / ZDIC.NET", "url": ROOT + "/terms/", "license": "CC0-1.0",
                "attribution": "汉典。按采集时服务条款的 CC0 1.0 声明提取公开基础资料；保留原词条 URL、页面散列、条款快照。",
                "licenseFiles": ["licenses/ZDIC-NOTICE.txt"]}]}
        output.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(prefix="zdic-export-", dir=output.parent) as temp:
            temp = Path(temp)
            folder = temp / "source"
            for name in ("entries", "licenses", "provenance"):
                (folder / name).mkdir(parents=True)
            term_hashes, counts = set(), Counter()
            with (folder / "provenance/records.jsonl").open("wb") as trace, (folder / "provenance/comparison.jsonl").open("wb") as comparisons:
                entry_stream = None
                try:
                    for word, category, raw, comparison in db.execute("SELECT word,category,candidate,comparison FROM queue WHERE status='parsed' ORDER BY word"):
                        result = pack.load_json(raw.decode())
                        entry = result["entry"]
                        pack.validate_entry(entry, {"zdic"})
                        pack.require(result["termsSha256"] and result["adapterVersion"] == ADAPTER_VERSION, "记录缺少条款依据或解析器版本不一致")
                        term_hashes.add(result["termsSha256"])
                        if counts["entries"] % 10000 == 0:
                            if entry_stream:
                                entry_stream.close()
                            entry_stream = (folder / "entries" / f"part-{counts['entries']//10000+1:04d}.jsonl").open("wb")
                        entry_stream.write(pack.json_bytes(entry))
                        counts["entries"] += 1
                        pack.require(counts["entries"] <= pack.MAX_ENTRIES, "补充包超过 50 万条，须显式拆包")
                        counts["senses"] += len(entry["senses"])
                        for field in ("radical", "strokes", "structure"):
                            counts["with_" + field] += field in entry.get("character", {})
                        trace.write(pack.json_bytes({"entryId": entry["id"], "url": result["response"]["url"],
                            "pageSha256": result["response"]["sha256"], "termsSha256": result["termsSha256"], "robotsSha256": result["robotsSha256"]}))
                        diff = compare_candidate(db, word, entry)
                        comparisons.write(pack.json_bytes({"word": word, "entryId": entry["id"], "category": category, **diff}))
                        counts["fieldsAvailableToFill"] += len(diff["fillMissingFields"])
                        counts["conflictsResolvedWithZdic"] += len(diff["conflicts"])
                        counts["newChineseExplanations"] += diff["addsChineseExplanation"]
                finally:
                    if entry_stream:
                        entry_stream.close()
            for digest in sorted(term_hashes):
                name = f"licenses/ZDIC-TERMS-{digest[:16]}.txt"
                text = (directory / "policy-history" / (digest + ".terms.txt")).read_text(encoding="utf-8")
                pack.require(re.search(r"[汉漢]典奉行\s*CC0\s*1\.0", text), "已采集条款快照的许可声明不符")
                (folder / name).write_text(text, encoding="utf-8")
                manifest["sources"][0]["licenseFiles"].append(name)
            (folder / "licenses/ZDIC-NOTICE.txt").write_text(
                "Source: 汉典 / ZDIC.NET, https://zdic.net/terms/\n"
                "The site's captured terms declare CC0 1.0: https://creativecommons.org/publicdomain/zero/1.0/\n"
                "Changes: extracted public basic definitions, scoped pinyin, explicit character metadata and word variants; "
                "excluded examples, scholarly sections, images, audio and member-only interfaces. Generated stable IDs.\n"
                "Original URLs and page hashes: provenance/records.jsonl. Terms snapshots are included. "
                "Only verified common-reference headwords are included. Conflict policy: zdic-preferred. "
                "Exported values, pinyin and Chinese definitions come from HanDian; conflicting old values are provenance only.\n", encoding="utf-8")
            sources.write_json(folder / "manifest.json", manifest)
            catalog.build(folder, references, temp / "common", allow_unclassified=True)
            (temp / "common").rename(folder / "provenance/common")
            with (folder / "provenance/not-found.jsonl").open("wb") as missing:
                for word, category in db.execute("SELECT word,category FROM queue WHERE status='not-found' ORDER BY word"):
                    missing.write(pack.json_bytes({"headword": word, "category": category, "url": word_url(word), "status": "not-found"}))
            sources.write_json(folder / "provenance/source.json", {"adapter": "zdic_dictionary", "adapterVersion": ADAPTER_VERSION,
                "plan": info, "acquisitionComplete": complete, "states": states, "counts": dict(counts),
                "selection": SELECTION, "conflictPolicy": CONFLICT_POLICY,
                "rateAudit": rate_audit(directory), "note": "仅标准常用目标；导出使用汉典值，旧冲突值只在追溯记录保存。未取得资料的标准目标保留为缺项。"})
            files = {p.relative_to(folder).as_posix(): {"bytes": p.stat().st_size, "sha256": sources.sha256_file(p)}
                     for p in sorted(folder.rglob("*")) if p.is_file()}
            sources.write_json(folder / "checksums.json", {"algorithm": "sha256", "files": files})
            with zipfile.ZipFile(temp / "source.zip", "w", compression=zipfile.ZIP_DEFLATED) as archive:
                for path in sorted(folder.rglob("*")):
                    if path.is_file():
                        info_zip = zipfile.ZipInfo(path.relative_to(folder).as_posix(), (1980, 1, 1, 0, 0, 0))
                        info_zip.compress_type = zipfile.ZIP_DEFLATED
                        info_zip.external_attr = 0o100644 << 16
                        with path.open("rb") as src, archive.open(info_zip, "w") as dst:
                            import shutil
                            shutil.copyfileobj(src, dst)
            (temp / "source.zip").replace(archive_path)
            try:
                folder.rename(output)
            except OSError:
                archive_path.unlink()
                raise
    return {"output": str(output), "complete": complete, "counts": dict(counts), "archiveBytes": archive_path.stat().st_size}


def probe(client, words):
    if not 1 <= len(words) <= 3:
        raise ValueError("页面结构探针仅允许 1–3 个词头")
    with closing(connect(client.directory, readonly=True)) as db:
        require_common_plan(db)
        for word in words:
            pack.require(db.execute("SELECT 1 FROM queue WHERE word=?", (word,)).fetchone(), "探针只允许查询常用计划内词头")
    rules = policy(client)
    robots = urllib.robotparser.RobotFileParser()
    robots.parse(rules["robots"].splitlines())
    result = []
    for word in words:
        url = word_url(word)
        if not robots.can_fetch(USER_AGENT, url):
            raise ValueError("robots.txt 不允许访问该词条，停止采集")
        data, meta = client.fetch(url)
        if meta["status"] != 200:
            raise ValueError(f"试运行词条 {word} 返回 HTTP {meta['status']}，停止后续请求")
        result.append({"word": word, "response": meta, "previewOnly": True, "textPreview": visible_text(data)[:1600]})
    sources.write_json(client.directory / "probe.json", result)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description="汉典串行离线核验工具：先检查规则，再小规模试运行")
    parser.add_argument("--workspace", type=Path, default=Path("build/dictionary-sources/zdic"))
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("policy")
    probe_parser = sub.add_parser("probe")
    probe_parser.add_argument("--word", action="append", required=True)
    inspect_parser = sub.add_parser("inspect-cache")
    inspect_parser.add_argument("--word", required=True)
    plan_parser = sub.add_parser("plan")
    plan_parser.add_argument("--source", type=Path, action="append", required=True)
    plan_parser.add_argument("--references", type=Path, default=DEFAULT_REFERENCES)
    plan_parser.add_argument("--scope", choices=("characters", "words", "all"), default="all")
    restrict_parser = sub.add_parser("restrict-common", help="离线移除非标准常用队列项，更新汉典优先规则；名单 pending 时阻止采集")
    restrict_parser.add_argument("--references", type=Path, default=DEFAULT_REFERENCES)
    trial_parser = sub.add_parser("trial")
    trial_parser.add_argument("--word", action="append")
    run_parser = sub.add_parser("run")
    run_parser.add_argument("--max-items", type=int)
    run_parser.add_argument("--retry-errors", action="store_true")
    run_parser.add_argument("--resume", action="store_true", help="显式清除 STOP 后继续同一计划")
    run_parser.add_argument("--max-cache-gib", type=float, default=5)
    run_parser.add_argument("--export-on-complete", type=Path, help="计划完成后自动导出正式 JSONL 源包")
    run_parser.add_argument("--data-version", type=int, default=1)
    run_parser.add_argument("--references", type=Path, default=DEFAULT_REFERENCES)
    run_parser.add_argument("--build-runtime", action="store_true", help="配合 --export-on-complete 在完成后编译 dictpack")
    sub.add_parser("status")
    sub.add_parser("stop")
    export_parser = sub.add_parser("export")
    export_parser.add_argument("--output", type=Path, required=True)
    export_parser.add_argument("--data-version", type=int, required=True)
    export_parser.add_argument("--references", type=Path, default=DEFAULT_REFERENCES)
    export_parser.add_argument("--allow-partial", action="store_true")
    args = parser.parse_args(argv)
    try:
        if args.command == "status":
            print(json.dumps(status(args.workspace), ensure_ascii=False, indent=2))
            return 0
        if args.command == "stop":
            pack.require((args.workspace / "queue.sqlite").is_file(), "该目录没有采集计划")
            sources.write_json(args.workspace / "STOP", {"requestedAt": time.time()})
            print("已请求停止；当前请求完成后不会开始下一项。")
            return 0
        if args.command == "export":
            result = export(args.workspace, args.output, args.data_version, references=args.references, allow_partial=args.allow_partial)
            print(json.dumps(result, ensure_ascii=False, indent=2))
            return 0
        with single_process(CONTROL):
            client = Client(args.workspace)
            if args.command == "policy":
                result = policy(client)
            elif args.command == "inspect-cache":
                result = inspect_cache(client, args.word)
            elif args.command == "plan":
                result = plan(args.workspace, args.source, args.references, args.scope)
            elif args.command == "restrict-common":
                result = restrict_common(args.workspace, args.references)
            elif args.command == "trial":
                result = trial(client, args.word)
            elif args.command == "run":
                pack.require(not args.build_runtime or args.export_on_complete, "--build-runtime 须配合 --export-on-complete")
                if args.export_on_complete:
                    target = args.export_on_complete.resolve()
                    pack.require(not target.exists() and not target.with_name(target.name + ".source.zip").exists()
                                 and not target.with_name(target.name + ".dictpack").exists(), "完成后导出的目标已存在，请使用新的目录名")
                if args.resume:
                    (args.workspace / "STOP").unlink(missing_ok=True)
                try:
                    result = run(client, max_items=args.max_items, retry_errors=args.retry_errors, max_cache_gib=args.max_cache_gib)
                    if args.export_on_complete and result.get("worker", {}).get("state") == "completed":
                        result["export"] = export(args.workspace, args.export_on_complete, args.data_version, references=args.references)
                        if args.build_runtime:
                            runtime = args.export_on_complete.with_name(args.export_on_complete.name + ".dictpack")
                            pack.build(args.export_on_complete, runtime)
                            result["runtime"] = str(runtime.resolve())
                        set_worker_status(client, "completed", sourceOutput=str(args.export_on_complete.resolve()),
                                          runtimeOutput=result.get("runtime"))
                except Exception as error:
                    set_worker_status(client, "failed", error=str(error))
                    raise
            else:
                result = probe(client, args.word)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except KeyboardInterrupt:
        set_worker_status(Client(args.workspace), "stopped", reason="用户中断；可断点续跑")
        print("采集已中断，已保留缓存和进度。", file=sys.stderr)
        return 130
    except (ValueError, OSError, urllib.error.URLError, sqlite3.Error, EOFError) as error:
        print(f"汉典工具执行停止：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
