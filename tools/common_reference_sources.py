"""Bounded local downloads and inspection for independently versioned common lists."""

import argparse
import base64
import csv
import hashlib
import json
import re
import sqlite3
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from collections import Counter
from contextlib import closing
from html.parser import HTMLParser
from pathlib import Path

import dictionary_sources as sources
import dictionary_pack as pack
import dictionary_catalog as catalog

DEFAULT_CACHE = Path("build/dictionary-sources/common-references")
MAX_BYTES = 64 * 1024 * 1024
UNIHAN_URL = "https://www.unicode.org/Public/17.0.0/ucd/Unihan.zip"
UNICODE_LICENSE_URL = "https://www.unicode.org/license.txt"


def relative_file(root, name):
    root = Path(root).resolve()
    pack.text(name, "relativePath")
    path = (root / name).resolve()
    pack.require(not Path(name).is_absolute() and path.is_relative_to(root) and path != root, "标准导入路径越界")
    return path


def check_download_url(url):
    parsed = urllib.parse.urlsplit(url)
    pack.require(parsed.scheme == "https" and parsed.hostname and parsed.port in (None, 443)
                 and not parsed.username and not parsed.password, "仅允许公开 HTTPS 来源")
    host = parsed.hostname.rstrip(".").lower()
    pack.require(host != "zdic.net" and not host.endswith(".zdic.net"), "汉典请求必须使用 zdic_dictionary.py 的统一限速器")


class ReferenceRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, new_url):
        check_download_url(new_url)
        return super().redirect_request(request, response, code, message, headers, new_url)


def validate_reference_stage(directory, manifest):
    sources.write_json(directory / "manifest.json", manifest)
    path, checked = catalog.reference_manifest(directory / "manifest.json")
    with closing(sqlite3.connect(":memory:")) as db:
        db.executescript("CREATE TABLE targets(kind TEXT,word TEXT,key TEXT,PRIMARY KEY(kind,word)); CREATE TABLE target_refs(kind TEXT,word TEXT,value BLOB);")
        catalog.load_targets(db, path, checked)


class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.lines, self.links, self.hidden = [], [], 0

    def handle_starttag(self, tag, attrs):
        if tag in ("script", "style"):
            self.hidden += 1
        if tag == "a":
            href = dict(attrs).get("href")
            if href:
                self.links.append(href)

    def handle_endtag(self, tag):
        if tag in ("script", "style") and self.hidden:
            self.hidden -= 1

    def handle_data(self, value):
        if not self.hidden and value.strip():
            self.lines.append(" ".join(value.split()))


def fetch(url, cache=DEFAULT_CACHE, refresh=False, *, opener=None):
    check_download_url(url)
    cache = Path(cache)
    cache.mkdir(parents=True, exist_ok=True)
    key = hashlib.sha256(url.encode()).hexdigest()
    body, meta = cache / (key + ".body"), cache / (key + ".json")
    if body.is_file() and meta.is_file() and not refresh:
        record = json.loads(meta.read_text(encoding="utf8"))
        if sources.sha256_file(body) != record["sha256"] or body.stat().st_size != record["bytes"]:
            raise ValueError("本地来源快照与下载凭据不符")
        return body, record
    gate = cache / "rate.json"
    if gate.exists():
        delay = json.loads(gate.read_text())["nextAllowedAt"] - time.time()
        if delay > 0:
            time.sleep(delay)
    request = urllib.request.Request(url, headers={"User-Agent": "ShenReadDictionaryReferences/1.0", "Accept-Encoding": "identity"})
    opener = opener or urllib.request.build_opener(ReferenceRedirect()).open
    started = time.time()
    try:
        with tempfile.TemporaryDirectory(prefix="reference-", dir=cache) as temp:
            path = Path(temp) / "body"
            try:
                response = opener(request, timeout=30)
            except urllib.error.HTTPError as error:
                response = error
            with response, path.open("wb") as stream:
                total = 0
                while chunk := response.read(1024 * 1024):
                    total += len(chunk)
                    if total > MAX_BYTES:
                        raise ValueError("下载超过 64 MiB 上限")
                    stream.write(chunk)
                stream.flush()
                record = {"url": url, "resolvedUrl": response.geturl(), "status": response.code,
                    "contentType": response.headers.get("Content-Type", ""), "bytes": total,
                    "sha256": sources.sha256_file(path), "startedAt": started, "finishedAt": time.time()}
            path.replace(body)
            sources.write_json(meta, record)
        return body, record
    finally:
        sources.write_json(gate, {"nextAllowedAt": time.time() + 2})


def inspect(path, pattern, limit=25):
    if not 1 <= limit <= 100:
        raise ValueError("摘要最多 100 项")
    raw = Path(path).read_bytes()
    if len(raw) > MAX_BYTES:
        raise ValueError("快照超过检查上限")
    text = raw.decode("utf8", errors="replace")
    if "<rss" in text[:1000]:
        root = ET.fromstring(text)
        return {"path": str(path), "results": [{key: item.findtext(key) for key in ("title", "link", "description")}
                                              for item in root.findall("./channel/item")[:limit]]}
    page = Page()
    if "<html" in text[:20000].lower() or "<body" in text[:20000].lower():
        page.feed(text)
    else:
        page.lines = text.splitlines()
    match = re.compile(pattern, re.I)
    lines = [line[:700] for line in page.lines if match.search(line)]
    links = list(dict.fromkeys(link for link in page.links if match.search(link)))
    return {"path": str(path), "matchingLines": len(lines), "lines": lines[:limit], "links": links[:limit]}


def unihan_characters(path):
    ranks, characters = {}, set()
    counts = Counter()
    with zipfile.ZipFile(path) as archive:
        pack.require(sum(m.file_size for m in archive.infolist()) <= 256 * 1024**2, "Unihan 解压总大小超过上限")
        for member in archive.infolist():
            pack.require(member.file_size <= 128 * 1024**2, "Unihan 单文件大小超过上限")
            if not re.fullmatch(r"Unihan_[A-Za-z]+\.txt", member.filename):
                continue
            with archive.open(member) as stream:
                for _, raw in sources.bounded_lines(stream, 65536):
                    pack.require(raw is not None, "Unihan 行过长")
                    line = raw.decode("utf8").strip()
                    if not line or line.startswith("#"):
                        continue
                    code, name, value = line.split("\t", 2)
                    if name != "kTGH":
                        continue
                    pack.require(re.fullmatch(r"U\+[0-9A-F]{4,6}", code), "非法 Unicode 码点")
                    match = re.fullmatch(r"2013:([1-9][0-9]{0,3})", value)
                    pack.require(match is not None, "kTGH 版本或序号格式不符；不能混用 kTGHZ2013")
                    rank = int(match[1])
                    char = chr(int(code[2:], 16))
                    pack.require(1 <= rank <= 8105 and rank not in ranks and char not in characters, "kTGH 序号/字符重复或越界")
                    level = 1 if rank <= 3500 else (2 if rank <= 6500 else 3)
                    ranks[rank] = {"headword": char, "level": level}
                    characters.add(char)
                    counts[str(level)] += 1
    pack.require(set(ranks) == set(range(1, 8106)), "kTGH 不是连续完整的 8,105 字")
    pack.require(dict(counts) == {"1": 3500, "2": 3000, "3": 1605}, "kTGH 分级条数不符")
    return [ranks[i] for i in range(1, 8106)]


def import_unihan(path, license_path, manifest_path):
    path, license_path = Path(path), Path(license_path)
    for file, expected_url in ((path, UNIHAN_URL), (license_path, UNICODE_LICENSE_URL)):
        receipt = json.loads(file.with_suffix(".json").read_text(encoding="utf8"))
        pack.require(receipt["url"] == expected_url and receipt["status"] == 200 and
                     receipt["bytes"] == file.stat().st_size and receipt["sha256"] == sources.sha256_file(file),
                     "输入缺少匹配的官方来源下载凭据")
    rows = unihan_characters(path)
    license_text = license_path.read_text(encoding="utf8")
    pack.require("UNICODE LICENSE V3" in license_text, "Unicode 许可版本不符")
    manifest_path, manifest = catalog.reference_manifest(manifest_path)
    current = next(s for s in manifest["sources"] if s["kind"] == "characters")
    pack.require(current["version"] == "2013" and current["expectedRecords"] == 8105, "目标声明不是 2013 完整规范字表")
    relative_file(manifest_path.parent, current["dataFile"])
    payload = b"".join(pack.json_bytes(row) for row in rows)
    with tempfile.TemporaryDirectory(prefix="import-reference-", dir=manifest_path.parent) as temp:
        temp = Path(temp)
        staged_manifest = json.loads(json.dumps(manifest))
        selected = next(s for s in staged_manifest["sources"] if s["kind"] == "characters")
        selected.update(status="ready", sha256=hashlib.sha256(payload).hexdigest(), sourceUrl=UNIHAN_URL,
            authorityUrl="https://www.moe.gov.cn/jyb_xwfb/s271/202009/t20200915_488073.html",
            property="kTGH", sourceVersion="Unicode 17.0.0", sourceSnapshotSha256=sources.sha256_file(path),
            license="Unicode-3.0", licenseFiles=["licenses/UNICODE-3.0.txt"],
            note="由 Unicode 官方 Unihan 17.0.0 的 kTGH 2013 序号转换；序号 1–8105 连续且唯一，各级 3500/3000/1605；选一级＋二级 6500 字。kTGHZ2013 是另一字典属性，不使用。")
        # Validate the staged complete manifest, including any existing ready word list.
        for source in staged_manifest["sources"]:
            if source["status"] == "ready":
                target = relative_file(temp, source["dataFile"])
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(payload if source["kind"] == "characters" else (manifest_path.parent / source["dataFile"]).read_bytes())
        (temp / "licenses").mkdir(exist_ok=True)
        (temp / "licenses/UNICODE-3.0.txt").write_text(license_text, encoding="utf8")
        for source in staged_manifest["sources"]:
            for name in source.get("licenseFiles", []) if source["status"] == "ready" else []:
                target = relative_file(temp, name)
                if not target.exists():
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes((manifest_path.parent / name).read_bytes())
        validate_reference_stage(temp, staged_manifest)
        destination = (manifest_path.parent / selected["dataFile"]).resolve()
        pack.require(destination.is_relative_to(manifest_path.parent), "字表输出越出标准目录")
        destination.parent.mkdir(parents=True, exist_ok=True)
        (temp / selected["dataFile"]).replace(destination)
        licenses = manifest_path.parent / "licenses"
        licenses.mkdir(exist_ok=True)
        (temp / "licenses/UNICODE-3.0.txt").replace(licenses / "UNICODE-3.0.txt")
        (temp / "manifest.json").replace(manifest_path)
    return {"kind": "characters", "status": "ready", "records": len(rows), "levels": {"1": 3500, "2": 3000, "3": 1605},
        "selected": 6500, "sha256": selected["sha256"], "sourceSnapshotSha256": selected["sourceSnapshotSha256"]}


def materialize_github(receipt_path, cache=DEFAULT_CACHE, refresh=False):
    receipt_path = Path(receipt_path)
    receipt = json.loads(receipt_path.read_text(encoding="utf8"))
    pack.require(receipt.get("type") == "file" and isinstance(receipt.get("size"), int), "不是 GitHub 文件凭据")
    url = receipt.get("download_url") or receipt["html_url"]
    if receipt.get("encoding") == "base64" and receipt.get("content"):
        data = base64.b64decode("".join(receipt["content"].split()), validate=True)
        cache = Path(cache)
        cache.mkdir(parents=True, exist_ok=True)
        key = hashlib.sha256(url.encode()).hexdigest()
        body = cache / (key + ".body")
        with tempfile.TemporaryDirectory(prefix="github-source-", dir=cache) as temp:
            staged = Path(temp) / "body"
            staged.write_bytes(data)
            staged.replace(body)
        metadata = {"url": url, "status": 200, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), "transport": "cindy-github"}
    else:
        # The plugin returns only a download URL above its inline file size limit.
        url = urllib.parse.quote(url, safe=":/?=&%")
        body, metadata = fetch(url, cache, refresh)
        data = body.read_bytes()
    pack.require(len(data) == receipt["size"], "GitHub 下载大小与查询凭据不符")
    digest = hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()
    pack.require(digest == receipt["sha"], "GitHub 下载与已选文件版本不符")
    metadata.update(gitBlobSha=digest, githubReceiptSha256=sources.sha256_file(receipt_path),
                    sourcePage=receipt["html_url"], sourcePath=receipt["path"])
    sources.write_json(body.with_suffix(".json"), metadata)
    return body, metadata


def csv_summary(path, delimiter=","):
    with Path(path).open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream, delimiter=delimiter)
        examples, count = [], 0
        for row in reader:
            count += 1
            if len(examples) < 3:
                examples.append(row)
        return {"path": str(path), "fields": reader.fieldnames, "records": count, "examples": examples}


WORD_PROFILES = {
    "mcc": (",", "index", "word"),
    "zispace": ("\t", "频序号", "词语"),
    "promax": (",", "频序号", "词语"),
}


def word_table(path, profile):
    path = Path(path)
    metadata = json.loads(path.with_suffix(".json").read_text(encoding="utf8"))
    pack.require(metadata.get("status") == 200 and metadata["bytes"] == path.stat().st_size
                 and metadata["sha256"] == sources.sha256_file(path) and metadata.get("gitBlobSha"), "词表快照与 GitHub 下载凭据不符")
    delimiter, rank_field, word_field = WORD_PROFILES[profile]
    rows, normalizations = {}, []
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream, delimiter=delimiter)
        pack.require(reader.fieldnames and rank_field in reader.fieldnames and word_field in reader.fieldnames, "词表字段不符")
        for raw in reader:
            pack.require(None not in raw and all(v is not None for v in raw.values()), "词表行列数不符")
            rank, raw_word = raw[rank_field], raw[word_field]
            word = raw_word.strip()
            pack.require(re.fullmatch(r"[1-9][0-9]{0,4}", rank) is not None, "频序号无效")
            rank = int(rank)
            if word != raw_word:
                normalizations.append({"rank": rank, "raw": raw_word, "headword": word, "operation": "trim"})
            pack.require(rank not in rows and 1 <= rank <= 56790, "频序号重复或越界")
            pack.text(word, "headword", 200)
            pack.require(word == word.strip() and not any(ord(c) < 32 or 0xD800 <= ord(c) <= 0xDFFF for c in word),
                         f"{profile} 频序 {rank} 词头含控制字符或首尾空白：{word!r}")
            rows[rank] = word
    pack.require(set(rows) == set(range(1, 56791)), "词表缺少连续完整的 56,790 个频序号")
    metadata = {**metadata, "normalizations": normalizations}
    return rows, metadata


def audit_words(primary, zispace, promax, output, primary_profile="zispace"):
    tables, metadata = {}, {}
    for profile, path in (("mcc", primary), ("zispace", zispace), ("promax", promax)):
        tables[profile], metadata[profile] = word_table(path, profile)
    output = Path(output)
    pack.require(not output.exists(), "词表核对输出已存在，请指定新目录")
    output.mkdir(parents=True)
    counts, examples = Counter(), []
    with (output / "differences.jsonl").open("wb") as stream:
        for rank in range(1, 56791):
            values = {profile: table[rank] for profile, table in tables.items()}
            if len(set(values.values())) == 1:
                counts["allAgree"] += 1
            else:
                row = {"rank": rank, **values}
                stream.write(pack.json_bytes(row))
                counts["different"] += 1
                if len(examples) < 12:
                    examples.append(row)
            others = [profile for profile in tables if profile != primary_profile]
            for profile in others:
                counts["primaryMatches_" + profile] += values[primary_profile] == values[profile]
            counts["primaryDiffersFromBoth"] += all(values[primary_profile] != values[p] for p in others)
    primary_words = tables[primary_profile]
    multi = [word for word in primary_words.values() if len(word) >= 2]
    unusual = [{"rank": rank, "word": word} for rank, word in primary_words.items() if not re.fullmatch(r"[\u3400-\u9fff\U00020000-\U000323af]+", word)]
    report = {"format": "common-word-source-audit", "version": "2021-2", "records": len(primary_words),
        "primary": primary_profile, "counts": dict(counts), "selectedRecords": len(multi), "selectedUniqueHeadwords": len(set(multi)),
        "singleCharacterRecords": len(primary_words) - len(multi), "sourceMetadata": metadata, "unusualHeadwords": unusual,
        "note": "按同一频序号交叉核对，不取不同版本的并集；差异不自动视为原书错误或静默纠正。只导入主来源词形及频序，不借用第三方补写的拼音。"}
    sources.write_json(output / "summary.json", report)
    return {key: report[key] for key in ("records", "counts", "selectedRecords", "selectedUniqueHeadwords", "singleCharacterRecords", "unusualHeadwords")} | {"examples": examples}


def import_words(path, audit_directory, manifest_path, readme_receipt):
    audit_directory = Path(audit_directory)
    report = json.loads((audit_directory / "summary.json").read_text(encoding="utf8"))
    profile = report["primary"]
    rows, metadata = word_table(path, profile)
    pack.require(metadata == report["sourceMetadata"][profile], "词表快照与交叉核对报告不同")
    pack.require(report["version"] == "2021-2" and report["records"] == 56790, "核对报告版本或完整条数不符")
    primary_readme = json.loads(Path(readme_receipt).read_text(encoding="utf8"))
    readme = base64.b64decode("".join(primary_readme["content"].split()), validate=True).decode("utf8")
    pack.require("第2版" in readme and "2021" in readme, "主来源说明不匹配所选版本")
    manifest_path, manifest = catalog.reference_manifest(manifest_path)
    source = next(s for s in manifest["sources"] if s["kind"] == "words")
    pack.require(source["version"] == "2021-2" and source["expectedRecords"] == 56790, "不是所选第 2 版完整词表")
    payload = b"".join(pack.json_bytes({"headword": rows[rank], "rank": rank}) for rank in range(1, 56791))
    source.update(status="ready", sha256=hashlib.sha256(payload).hexdigest(),
        sourceUrl=metadata["sourcePage"], authorityUrl="https://www.cp.com.cn/book/b17238d6-9.html", isbn="978-7-100-20011-0",
        expectedSelected=report["selectedRecords"], selectedUniqueHeadwords=report["selectedUniqueHeadwords"],
        sourceSnapshotSha256=metadata["sha256"], sourceGitBlobSha=metadata["gitBlobSha"],
        license="NOASSERTION", licenseFiles=["licenses/COMMON-WORDS-SOURCE-NOTICE.txt"],
        dataQuality="community-transcription-cross-checked", redistributionStatus="not-verified",
        auditFile="provenance/words-2021-2-audit.json",
        note="完整第 2 版社区校对词表；与另外两份同版转录逐频序核对，保留差异，不宣称出版社官方电子版。保留主来源词形，不合并备选、不导入第三方补写拼音。来源未声明开放数据许可，本次用于本地维护，分发权限未核实。")
    destination = (manifest_path.parent / source["dataFile"]).resolve()
    pack.require(destination.is_relative_to(manifest_path.parent) and destination != manifest_path, "词表输出路径越界")
    provenance = manifest_path.parent / "provenance"
    licenses = manifest_path.parent / "licenses"
    provenance.mkdir(exist_ok=True)
    licenses.mkdir(exist_ok=True)
    notice = ("现代汉语常用词表（第2版），李行健、苏新春主编，商务印书馆，2021。ISBN 978-7-100-20011-0。\n"
        "Publisher description: https://www.cp.com.cn/book/b17238d6-9.html\n"
        f"Community transcription primary: {metadata['sourcePage']}\nGit blob: {metadata['gitBlobSha']}\n"
        "No explicit open-data license found in the source repository. NOASSERTION is not a permission grant.\n"
        "Local maintenance import only; redistribution rights have not been verified.\n"
        "Changes: retained only headword and original frequency rank; trimmed outer whitespace where recorded.\n"
        "Did not import contributor-added pronunciation or claims of corrected original-book errors as new definitions.\n")
    # Data and provenance are committed first; ready is published last.
    with tempfile.TemporaryDirectory(prefix="import-words-", dir=manifest_path.parent) as temp:
        temp = Path(temp)
        staged = relative_file(temp, source["dataFile"])
        staged.parent.mkdir(parents=True, exist_ok=True)
        staged.write_bytes(payload)
        for item in manifest["sources"]:
            if item["status"] != "ready":
                continue
            data_path = relative_file(temp, item["dataFile"])
            if item["kind"] != "words":
                data_path.parent.mkdir(parents=True, exist_ok=True)
                data_path.write_bytes((manifest_path.parent / item["dataFile"]).read_bytes())
            for name in item.get("licenseFiles", []):
                target = relative_file(temp, name)
                target.parent.mkdir(parents=True, exist_ok=True)
                if item["kind"] == "words":
                    target.write_text(notice, encoding="utf8")
                else:
                    target.write_bytes((manifest_path.parent / name).read_bytes())
        validate_reference_stage(temp, manifest)
        destination.parent.mkdir(parents=True, exist_ok=True)
        staged.replace(destination)
        sources.write_json(provenance / "words-2021-2-audit.json", report)
        (provenance / "words-2021-2-differences.jsonl").write_bytes((audit_directory / "differences.jsonl").read_bytes())
        (provenance / "words-2021-2-source-readme.md").write_text(readme, encoding="utf8")
        (licenses / "COMMON-WORDS-SOURCE-NOTICE.txt").write_text(notice, encoding="utf8")
        (temp / "manifest.json").replace(manifest_path)
    return {"kind": "words", "status": "ready", "records": len(rows), "selectedRecords": source["expectedSelected"],
        "selectedUniqueHeadwords": source["selectedUniqueHeadwords"], "primary": profile,
        "crossSourceDifferences": report["counts"]["different"], "sha256": source["sha256"], "license": source["license"]}


def main():
    parser = argparse.ArgumentParser(description="常用标准名单来源下载与有界本地检查")
    sub = parser.add_subparsers(dest="command", required=True)
    get = sub.add_parser("fetch")
    get.add_argument("--url", action="append", required=True)
    get.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    get.add_argument("--refresh", action="store_true")
    get.add_argument("--pattern", default="通用|规范|常用|8105|56790|kTGH|Unihan|下载|download|pdf|txt|zip|xlsx|csv|版权|license|ISBN")
    get.add_argument("--limit", type=int, default=20)
    local = sub.add_parser("inspect")
    local.add_argument("path", type=Path)
    local.add_argument("--pattern", required=True)
    local.add_argument("--limit", type=int, default=25)
    unihan = sub.add_parser("import-unihan")
    unihan.add_argument("--input", type=Path, required=True)
    unihan.add_argument("--license-input", type=Path, required=True)
    unihan.add_argument("--manifest", type=Path, default=Path("dictionaries/maintenance/common-references/manifest.json"))
    github = sub.add_parser("materialize-github")
    github.add_argument("--receipt", type=Path, action="append", required=True)
    github.add_argument("--cache", type=Path, default=DEFAULT_CACHE)
    github.add_argument("--refresh", action="store_true")
    audit = sub.add_parser("audit-words")
    audit.add_argument("--primary", type=Path, required=True)
    audit.add_argument("--zispace", type=Path, required=True)
    audit.add_argument("--promax", type=Path, required=True)
    audit.add_argument("--output", type=Path, required=True)
    audit.add_argument("--primary-profile", choices=tuple(WORD_PROFILES), default="zispace")
    words = sub.add_parser("import-words")
    words.add_argument("--input", type=Path, required=True)
    words.add_argument("--audit", type=Path, required=True)
    words.add_argument("--source-readme", type=Path, required=True)
    words.add_argument("--manifest", type=Path, default=Path("dictionaries/maintenance/common-references/manifest.json"))
    args = parser.parse_args()
    try:
        if args.command == "import-words":
            print(json.dumps(import_words(args.input, args.audit, args.manifest, args.source_readme), ensure_ascii=False, indent=2))
        elif args.command == "audit-words":
            result = audit_words(args.primary, args.zispace, args.promax, args.output, args.primary_profile)
            print(json.dumps(result, ensure_ascii=False, indent=2))
        elif args.command == "materialize-github":
            for receipt in args.receipt:
                body, meta = materialize_github(receipt, args.cache, args.refresh)
                delimiter = "\t" if meta["sourcePath"].endswith(".tsv") else ","
                print(json.dumps({"metadata": meta, "summary": csv_summary(body, delimiter)}, ensure_ascii=False, indent=2), flush=True)
        elif args.command == "import-unihan":
            print(json.dumps(import_unihan(args.input, args.license_input, args.manifest), ensure_ascii=False, indent=2))
        elif args.command == "inspect":
            print(json.dumps(inspect(args.path, args.pattern, args.limit), ensure_ascii=False, indent=2))
        else:
            failures = 0
            for url in args.url:
                try:
                    path, meta = fetch(url, args.cache, args.refresh)
                    result = {"download": meta, "path": str(path)}
                    failures += meta["status"] != 200
                    if "text" in meta["contentType"] or "json" in meta["contentType"]:
                        result["inspection"] = inspect(path, args.pattern, args.limit)
                    print(json.dumps(result, ensure_ascii=False, indent=2), flush=True)
                except (ValueError, OSError) as error:
                    failures += 1
                    print(json.dumps({"url": url, "error": str(error)}, ensure_ascii=False), flush=True)
            return 1 if failures else 0
        return 0
    except (ValueError, OSError, KeyError, TypeError, csv.Error, zipfile.BadZipFile) as error:
        print(f"标准来源处理失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
