"""Download snapshots and stream large dictionary sources into bounded local reports."""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import re
import sqlite3
import sys
import tempfile
import time
import urllib.request
import zlib
from collections import Counter
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

SOURCES = {
    "kaikki-zh": {
        "url": "https://kaikki.org/zhwiktionary/raw-wiktextract-data.jsonl.gz",
        "page": "https://kaikki.org/zhwiktionary/rawdata.html",
        "licensePage": "https://kaikki.org/zhwiktionary/",
        "filename": "kaikki-zh.raw.jsonl.gz",
    },
    "cc-cedict": {
        "url": "https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz",
        "page": "https://www.mdbg.net/chinese/dictionary?page=cc-cedict",
        "licensePage": "https://creativecommons.org/licenses/by-sa/4.0/",
        "filename": "cc-cedict.txt.gz",
    },
}
CHUNK_BYTES = 1024 * 1024
MAX_DOWNLOAD_BYTES = 512 * 1024 * 1024
MAX_SOURCE_LINE = 8 * 1024 * 1024
MAX_PREVIEW_BYTES = 256 * 1024
TARGET_LANGUAGES = ("zh", "cmn", "en", "ja")
PROBES = {
    "zh": {"中", "行", "发", "發", "重", "龘", "𠮷", "读书", "讀書"},
    "cmn": {"中", "行", "发", "發", "重", "龘", "𠮷", "读书", "讀書"},
    "en": {"book", "read", "lead", "bank", "light", "run", "set", "dictionary"},
    "ja": {"生", "手紙", "読む", "行く", "学校", "猫", "私", "橋", "箸"},
}


def utc_now():
    return datetime.now(timezone.utc).isoformat()


def sha256_file(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        while chunk := stream.read(CHUNK_BYTES):
            digest.update(chunk)
    return digest.hexdigest()


def write_json(path, value):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="report-", dir=path.parent) as temp:
        staged = Path(temp) / "report.json"
        staged.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        staged.replace(path)


def verify_gzip(path):
    size = 0
    with gzip.open(path, "rb") as stream:
        while chunk := stream.read(CHUNK_BYTES):
            size += len(chunk)
            if size > 8 * 1024 * 1024 * 1024:
                raise ValueError("解压数据超过 8 GiB 上限")
    return size


def fetch(source_id, directory, refresh=False, opener=None):
    source = SOURCES[source_id]
    directory = Path(directory)
    directory.mkdir(parents=True, exist_ok=True)
    destination = directory / source["filename"]
    metadata_path = destination.with_suffix(destination.suffix + ".meta.json")
    if destination.exists() and not refresh:
        if not metadata_path.is_file():
            raise ValueError("已有文件缺少下载凭据，请使用 --refresh 重新下载")
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        if (metadata.get("source") != source_id or metadata.get("url") != source["url"]
                or metadata.get("bytes") != destination.stat().st_size
                or metadata.get("sha256") != sha256_file(destination)):
            raise ValueError("已有文件与下载凭据不符，请使用 --refresh 重新下载")
        print(f"复用已校验快照：{source_id}，{metadata['bytes']} 字节", flush=True)
        return metadata
    request = urllib.request.Request(source["url"], headers={
        "User-Agent": "ShenReadDictionaryTools/1.0", "Accept-Encoding": "identity",
    })
    opener = opener or urllib.request.urlopen
    with tempfile.TemporaryDirectory(prefix="download-", dir=directory) as temp:
        staged = Path(temp) / source["filename"]
        digest = hashlib.sha256()
        total, last_notice = 0, time.monotonic()
        with opener(request, timeout=60) as response, staged.open("wb") as output:
            if not response.geturl().startswith("https://"):
                raise ValueError("拒绝非 HTTPS 下载重定向")
            size_header = response.headers.get("Content-Length")
            expected = int(size_header) if size_header else None
            if expected is not None and not 0 < expected <= MAX_DOWNLOAD_BYTES:
                raise ValueError("源文件下载长度无效或超过 512 MiB")
            while chunk := response.read(CHUNK_BYTES):
                total += len(chunk)
                if total > MAX_DOWNLOAD_BYTES:
                    raise ValueError("源文件超过 512 MiB 下载上限")
                output.write(chunk)
                digest.update(chunk)
                if time.monotonic() - last_notice >= 20:
                    print(f"下载进度：{source_id}，{total // CHUNK_BYTES} MiB", file=sys.stderr, flush=True)
                    last_notice = time.monotonic()
            metadata = {
                "source": source_id, "url": source["url"], "resolvedUrl": response.geturl(),
                "sourcePage": source["page"], "licensePage": source["licensePage"],
                "fetchedAt": utc_now(), "lastModified": response.headers.get("Last-Modified"),
                "etag": response.headers.get("ETag"), "bytes": total, "sha256": digest.hexdigest(),
            }
        if not total or (expected is not None and expected != total):
            raise ValueError("下载不完整，保留原有快照")
        with staged.open("rb") as stream:
            if stream.read(2) != b"\x1f\x8b":
                raise ValueError("下载内容不是 gzip 数据，保留原有快照")
        metadata["uncompressedBytes"] = verify_gzip(staged)
        staged.replace(destination)
        write_json(metadata_path, metadata)
    print(f"已下载：{source_id}，{total} 字节；SHA-256 {metadata['sha256']}", flush=True)
    return metadata


def bounded_lines(stream, maximum=MAX_SOURCE_LINE):
    """Drain overlong lines without retaining them or losing the next record."""
    number = 0
    while raw := stream.readline(maximum + 1):
        number += 1
        if len(raw) > maximum:
            while raw and not raw.endswith(b"\n"):
                raw = stream.readline(CHUNK_BYTES)
            yield number, None
        else:
            yield number, raw


def small(value, depth=0):
    """A deliberately lossy preview, never an interchange record."""
    if isinstance(value, str):
        return value[:180] + ("…" if len(value) > 180 else "")
    if isinstance(value, dict):
        if depth >= 4:
            return {"previewOmitted": True, "fieldCount": len(value)}
        result = {key[:80]: small(item, depth + 1) for key, item in list(value.items())[:16]}
        if len(value) > 16:
            result["previewOmittedFields"] = len(value) - 16
        return result
    if isinstance(value, list):
        if depth >= 4:
            return {"previewOmitted": True, "itemCount": len(value)}
        result = [small(item, depth + 1) for item in value[:3]]
        if len(value) > 3:
            result.append({"previewOmittedItems": len(value) - 3})
        return result
    return value


def count_key(counter, key, cap=128):
    key = str(key)[:80]
    counter[key if key in counter or len(counter) < cap else "<other>"] += 1


def objects(value):
    return [item for item in value if isinstance(item, dict)] if isinstance(value, list) else []


def strings(value):
    return [item for item in value if isinstance(item, str) and item.strip()] if isinstance(value, list) else []


def new_language():
    return {
        "counts": Counter(), "names": Counter(), "entryFields": Counter(),
        "senseFields": Counter(), "soundFields": Counter(), "formFields": Counter(),
        "soundTags": Counter(), "partsOfSpeech": Counter(), "samples": [],
    }


def sense_has_gloss(sense):
    return bool(strings(sense.get("glosses")))


def sense_is_redirect(sense):
    tags = strings(sense.get("tags"))
    return bool(sense.get("form_of") or sense.get("alt_of")
                or {"form-of", "alt-of", "no-gloss"}.intersection(tags))


def has_kana(value):
    return isinstance(value, str) and bool(re.search(r"[ぁ-ゖァ-ヺ]", value))


def reading_signals(record, code):
    sounds, forms = objects(record.get("sounds")), objects(record.get("forms"))
    result = {
        "withIpaText": any(isinstance(s.get("ipa"), str) and s["ipa"].strip() for s in sounds),
        "withMandarinPinyinText": any(isinstance(s.get("zh_pron"), str) and s["zh_pron"].strip()
            and {"Mandarin", "Pinyin"} <= set(strings(s.get("tags"))) for s in sounds),
        "withKanaOtherText": any(has_kana(s.get("other")) for s in sounds),
        "withHiraganaForm": any(has_kana(f.get("hiragana")) for f in forms),
        "withRubyReading": any(isinstance(pair, list) and len(pair) == 2 and has_kana(pair[1])
            for form in forms for pair in (form.get("ruby") if isinstance(form.get("ruby"), list) else [])),
    }
    result["withReadingCandidate"] = (result["withMandarinPinyinText"] if code in ("zh", "cmn") else
        result["withIpaText"] if code == "en" else
        any(result[key] for key in ("withKanaOtherText", "withHiraganaForm", "withRubyReading")))
    return result


def record_preview(record, line_number):
    fields = ("word", "lang_code", "lang", "pos", "etymology_number", "etymology_text",
              "sounds", "forms", "senses", "redirect", "redirects", "categories")
    return {"line": line_number, "previewOnly": True,
            "record": small({key: record[key] for key in fields if key in record})}


def add_preview(report, samples, preview, sample_limit):
    if len(samples) >= sample_limit:
        return
    encoded = json.dumps(preview, ensure_ascii=False)
    if len(encoded.encode("utf-8")) > 6000:
        preview = {"line": preview["line"], "previewOnly": True, "truncatedJson": encoded[:1000]}
        encoded = json.dumps(preview, ensure_ascii=False)
    size = len(encoded.encode("utf-8"))
    if report["previewBytes"] + size <= MAX_PREVIEW_BYTES:
        samples.append(preview)
        report["previewBytes"] += size
    else:
        report["previewsOmittedByBudget"] += 1


def analyze_wiktionary(record, line_number, report, db, sample_limit):
    code = record.get("lang_code")
    if not isinstance(code, str) or not re.fullmatch(r"[a-z][a-z0-9-]{0,31}", code):
        code = "<missing-or-invalid>"
    count_key(report["languageRecords"], code, 1024)
    if code not in report["languages"]:
        return
    profile = report["languages"][code]
    counts = profile["counts"]
    counts["records"] += 1
    count_key(profile["names"], record.get("lang", "<missing>"), 32)
    count_key(profile["partsOfSpeech"], record.get("pos", "<missing>"))
    for key in record:
        count_key(profile["entryFields"], key)
    senses = objects(record.get("senses"))
    sounds = objects(record.get("sounds"))
    forms = objects(record.get("forms"))
    has_gloss = any(sense_has_gloss(s) for s in senses)
    non_redirect_gloss = any(sense_has_gloss(s) and not sense_is_redirect(s) for s in senses)
    counts["withGloss"] += has_gloss
    counts["withNonRedirectGloss"] += non_redirect_gloss
    counts["withoutGloss"] += not has_gloss
    counts["redirectOnlyWithGloss"] += has_gloss and not non_redirect_gloss
    counts["withSounds"] += bool(sounds)
    for key, present in reading_signals(record, code).items():
        counts[key] += present
    counts["withForms"] += bool(forms)
    counts["withTranslations"] += bool(record.get("translations"))
    counts["senses"] += len(senses)
    for sense in senses:
        for key in sense:
            count_key(profile["senseFields"], key)
        counts["sensesWithSounds"] += bool(sense.get("sounds"))
        counts["sensesWithPronunciationRestriction"] += any(key in sense for key in (
            "restrict", "restrictions", "reading", "readings", "roman", "pinyin"))
        counts["sensesWithFormOf"] += bool(sense.get("form_of"))
        counts["sensesWithAltOf"] += bool(sense.get("alt_of"))
        glosses = strings(sense.get("glosses"))
        counts["sensesWithRawGlossOnly"] += bool(strings(sense.get("raw_glosses"))) and not glosses
        for gloss in glosses:
            counts["maxGlossCharacters"] = max(counts["maxGlossCharacters"], len(gloss))
            counts["glossesOver4096Characters"] += len(gloss) > 4096
            counts["glossesWithPossibleMarkup"] += bool(re.search(r"<[/A-Za-z]|\{\{|\[\[", gloss))
            counts["glossesWithControlCharacters"] += any(ord(c) < 32 for c in gloss)
    for sound in sounds:
        for key in sound:
            count_key(profile["soundFields"], key)
        for tag in strings(sound.get("tags")):
            count_key(profile["soundTags"], tag, 256)
    for form in forms:
        for key in form:
            count_key(profile["formFields"], key)
    word = record.get("word")
    if isinstance(word, str) and word.strip() and len(word) <= 4096:
        counts["singleCharacterRecords"] += len(word) == 1
        counts["headwordsOver200Characters"] += len(word) > 200
        db.execute("""INSERT INTO seen VALUES (?,?,?,?) ON CONFLICT(language,word) DO UPDATE SET
            has_gloss=max(has_gloss,excluded.has_gloss), has_sounds=max(has_sounds,excluded.has_sounds)""",
                   (code, word, int(non_redirect_gloss), int(bool(sounds))))
        if word in report["probes"].get(code, {}):
            probe = report["probes"][code][word]
            probe["matches"] += 1
            if len(probe["samples"]) < sample_limit:
                add_preview(report, probe["samples"], record_preview(record, line_number), sample_limit)
    else:
        counts["invalidOrOverlongHeadwords"] += 1
    if len(profile["samples"]) < sample_limit:
        add_preview(report, profile["samples"], record_preview(record, line_number), sample_limit)


CEDICT_LINE = re.compile(r"^(\S+)\s+(\S+)\s+\[(.*?)\]\s+/(.*)/$")
CEDICT_REFERENCE = re.compile(r"^(?:(?:old|archaic|erhua) )?variant of\b|^(?:see(?: also)?|same as)\b", re.I)


def parse_cedict(line):
    match = CEDICT_LINE.fullmatch(line)
    if not match:
        raise ValueError("不符合 CEDICT 词条结构")
    traditional, simplified, pinyin, meanings = match.groups()
    version2 = pinyin.startswith("[") and pinyin.endswith("]")
    if version2:
        pinyin = pinyin[1:-1]
    return {"traditional": traditional, "simplified": simplified, "pinyin": pinyin,
            "glosses": meanings.split("/"), "version2Reading": version2}


def analyze_cedict(record, line_number, report, db, sample_limit):
    counts = report["counts"]
    counts["records"] += 1
    counts["differentSimplifiedTraditional"] += record["traditional"] != record["simplified"]
    counts["withPinyin"] += bool(record["pinyin"].strip())
    counts["withGloss"] += any(gloss.strip() for gloss in record["glosses"])
    non_redirect_gloss = any(g.strip() and not CEDICT_REFERENCE.search(g) for g in record["glosses"])
    counts["withNonRedirectGloss"] += non_redirect_gloss
    counts["glosses"] += len(record["glosses"])
    counts["multipleGlosses"] += len(record["glosses"]) > 1
    counts["version2ReadingRecords"] += record["version2Reading"]
    counts["withReferenceWording"] += any(re.search(r"(?:variant of|see also|same as)\b", g) for g in record["glosses"])
    for gloss in record["glosses"]:
        counts["maxGlossCharacters"] = max(counts["maxGlossCharacters"], len(gloss))
    db.execute("""INSERT INTO seen VALUES (?,?,?,?) ON CONFLICT(language,word) DO UPDATE SET
        has_gloss=max(has_gloss,excluded.has_gloss), has_sounds=max(has_sounds,excluded.has_sounds)""",
               ("zh", record["simplified"], int(non_redirect_gloss), int(bool(record["pinyin"].strip()))))
    if len(report["samples"]) < sample_limit:
        add_preview(report, report["samples"], {"line": line_number, "previewOnly": True,
                                               "record": small(record)}, sample_limit)
    for form in {record["traditional"], record["simplified"]}:
        if form in report["probes"]["zh"]:
            probe = report["probes"]["zh"][form]
            probe["matches"] += 1
            if len(probe["samples"]) < sample_limit:
                add_preview(report, probe["samples"], {"line": line_number, "previewOnly": True,
                                                    "record": small(record)}, sample_limit)


def reject_constant(value):
    raise ValueError("非法 JSON 常量")


def profile_source(source_id, path, work_directory, sample_limit=2, limit_lines=0):
    if source_id not in SOURCES:
        raise ValueError("未知数据源")
    if not 0 <= sample_limit <= 5 or limit_lines < 0:
        raise ValueError("sample-limit 须为 0–5，limit-lines 不能为负数")
    path, work_directory = Path(path).resolve(), Path(work_directory)
    if path.is_relative_to(work_directory.resolve()):
        raise ValueError("临时分析目录不能包含源文件")
    report = {
        "reportVersion": 1, "source": source_id, "createdAt": utc_now(),
        "input": {"path": str(path), "bytes": path.stat().st_size, "sha256": sha256_file(path)},
        "complete": True, "totalLines": 0, "parsedRecords": 0,
        "previewBytes": 0, "previewsOmittedByBudget": 0,
        "errors": Counter(), "errorSamples": [],
        "notes": ["结构统计不是词义质量验收；样例为截断预览，不得用于生产转换。",
                  "withNonRedirectGloss 仅排除显式 form_of/alt_of/no-gloss 等标记。"],
    }
    metadata_path = path.with_suffix(path.suffix + ".meta.json")
    if metadata_path.exists():
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        if (metadata.get("sha256") != report["input"]["sha256"]
                or metadata.get("bytes") != report["input"]["bytes"] or metadata.get("source") != source_id):
            raise ValueError("源文件与下载凭据不一致，拒绝分析")
        report["download"] = metadata
    if source_id == "kaikki-zh":
        report.update(languageRecords=Counter(), languages={code: new_language() for code in TARGET_LANGUAGES})
        probe_languages = TARGET_LANGUAGES
    else:
        report.update(counts=Counter(), samples=[], headers=[])
        probe_languages = ["zh"]
    report["probes"] = {code: {word: {"matches": 0, "samples": []} for word in sorted(PROBES[code])}
                        for code in probe_languages}
    work_directory.mkdir(parents=True, exist_ok=True)
    started, last_notice = time.monotonic(), time.monotonic()
    with tempfile.TemporaryDirectory(prefix="scan-", dir=work_directory) as temp:
        with closing(sqlite3.connect(Path(temp) / "distinct.sqlite")) as db:
            db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-8192;
                PRAGMA temp_store=FILE;
                CREATE TABLE seen(language TEXT,word TEXT,has_gloss INTEGER,has_sounds INTEGER,
                    PRIMARY KEY(language,word)) WITHOUT ROWID;""")
            with path.open("rb") as check:
                compressed = check.read(2) == b"\x1f\x8b" or path.suffix == ".gz"
            stream_opener = gzip.open if compressed else open
            with stream_opener(path, "rb") as stream:
                for line_number, raw in bounded_lines(stream):
                    if limit_lines and report["totalLines"] >= limit_lines:
                        report["complete"] = False
                        break
                    report["totalLines"] = line_number
                    try:
                        if raw is None:
                            raise ValueError("单行超过 8 MiB，已跳过并继续扫描")
                        text = raw.decode("utf-8-sig" if line_number == 1 else "utf-8").strip()
                        if source_id == "cc-cedict" and text.startswith("#"):
                            report["counts"]["commentLines"] += 1
                            if len(report["headers"]) < 40:
                                report["headers"].append(text[:500])
                            continue
                        if not text:
                            report["errors"]["blankLines"] += 1
                            continue
                        if source_id == "kaikki-zh":
                            record = json.loads(text, parse_constant=reject_constant)
                            if not isinstance(record, dict):
                                raise ValueError("JSONL 记录不是对象")
                            analyze_wiktionary(record, line_number, report, db, sample_limit)
                        else:
                            analyze_cedict(parse_cedict(text), line_number, report, db, sample_limit)
                        report["parsedRecords"] += 1
                    except (ValueError, TypeError, KeyError, RecursionError) as error:
                        report["errors"]["invalidRecords"] += 1
                        if len(report["errorSamples"]) < 5:
                            report["errorSamples"].append({"line": line_number, "reason": str(error)[:200]})
                    if line_number % 50_000 == 0:
                        db.commit()
                    if time.monotonic() - last_notice >= 20:
                        print(f"扫描进度：{source_id}，{line_number} 行", file=sys.stderr, flush=True)
                        last_notice = time.monotonic()
            db.commit()
            for code in probe_languages:
                counts = (report["languages"][code]["counts"] if source_id == "kaikki-zh" else report["counts"])
                unique, gloss, sounds = db.execute("""SELECT count(*),coalesce(sum(has_gloss),0),coalesce(sum(has_sounds),0)
                    FROM seen WHERE language=?""", (code,)).fetchone()
                counts.update({"distinctHeadwords": unique, "distinctWithNonRedirectGloss": gloss,
                               "distinctWithSounds": sounds})
    report["elapsedSeconds"] = round(time.monotonic() - started, 3)
    return report


def summary(report):
    result = [f"源：{report['source']}；扫描 {report['totalLines']} 行，解析 {report['parsedRecords']} 条；"
              + ("全量扫描" if report["complete"] else "前缀抽样，非全量")]
    profiles = report.get("languages", {"zh": {"counts": report.get("counts", {})}})
    for code, profile in profiles.items():
        counts = profile["counts"]
        result.append(f"{code}：记录 {counts.get('records', 0)}，去重词头 {counts.get('distinctHeadwords', 0)}，"
                      f"有非跳转释义的词头 {counts.get('distinctWithNonRedirectGloss', 0)}，"
                      f"含发音数据的词头 {counts.get('distinctWithSounds', 0)}")
    result.append(f"异常计数：{sum(report['errors'].values())}；耗时 {report['elapsedSeconds']} 秒")
    return "\n".join(result)


def probe_summary(report, code):
    result = []
    for word, probe in report.get("probes", {}).get(code, {}).items():
        examples = []
        for preview in probe["samples"]:
            record = preview.get("record", {})
            glosses = [g[:100] for sense in objects(record.get("senses")) for g in strings(sense.get("glosses"))]
            glosses = glosses or [g[:100] for g in strings(record.get("glosses"))]
            examples.append({"line": preview["line"], "pos": record.get("pos"), "glossPreview": glosses[:2]})
        result.append({"word": word, "matches": probe["matches"], "previewOnly": True, "examples": examples})
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description="大词库本地下载与流式分析，不向终端输出完整源数据")
    sub = parser.add_subparsers(dest="command", required=True)
    download = sub.add_parser("fetch")
    download.add_argument("--source", choices=[*SOURCES, "all"], default="all")
    download.add_argument("--directory", type=Path, default=Path("build/dictionary-sources"))
    download.add_argument("--refresh", action="store_true")
    scan = sub.add_parser("profile")
    scan.add_argument("--source", choices=list(SOURCES), required=True)
    scan.add_argument("--input", type=Path, required=True)
    scan.add_argument("--output", type=Path, required=True)
    scan.add_argument("--sample-limit", type=int, default=2)
    scan.add_argument("--limit-lines", type=int, default=0)
    show = sub.add_parser("show")
    show.add_argument("--report", type=Path, required=True)
    show.add_argument("--language", choices=TARGET_LANGUAGES, default="zh")
    detail = show.add_mutually_exclusive_group()
    detail.add_argument("--word")
    detail.add_argument("--fields", action="store_true")
    detail.add_argument("--probes", action="store_true")
    detail.add_argument("--samples", action="store_true")
    args = parser.parse_args(argv)
    try:
        if args.command == "fetch":
            for source_id in SOURCES if args.source == "all" else [args.source]:
                fetch(source_id, args.directory, args.refresh)
        elif args.command == "profile":
            if args.output.resolve() == args.input.resolve() or args.output.resolve() == args.input.with_suffix(args.input.suffix + ".meta.json").resolve():
                raise ValueError("报告路径不能覆盖源文件或下载凭据")
            report = profile_source(args.source, args.input, args.output.parent / "scratch",
                                    args.sample_limit, args.limit_lines)
            write_json(args.output, report)
            print(summary(report))
            print(f"报告已保存：{args.output}")
            return 2 if report["errors"] else 0
        else:
            if args.report.stat().st_size > 4 * 1024 * 1024:
                raise ValueError("报告超过 4 MiB，不作为摘要读取")
            report = json.loads(args.report.read_text(encoding="utf-8"))
            if args.word:
                probe = report.get("probes", {}).get(args.language, {}).get(args.word)
                if probe is None:
                    raise ValueError("该词未预设为探针；不能将未采样误报为未收录")
                print(json.dumps(probe, ensure_ascii=False, indent=2))
            elif args.probes:
                print(json.dumps(probe_summary(report, args.language), ensure_ascii=False, indent=2))
            elif args.samples:
                samples = report.get("languages", {}).get(args.language, {}).get("samples", report.get("samples", []))
                print(json.dumps(samples, ensure_ascii=False, indent=2))
            elif args.fields:
                profile = report.get("languages", {}).get(args.language)
                if profile is None:
                    raise ValueError("该报告没有此语言的字段统计")
                value = {"counts": profile["counts"], "names": profile["names"],
                         "fields": {key: sorted(profile[key]) for key in (
                             "entryFields", "senseFields", "soundFields", "formFields")},
                         "soundTags": Counter(profile["soundTags"]).most_common(25)}
                print(json.dumps(value, ensure_ascii=False, indent=2))
            else:
                print(summary(report))
        return 0
    except (ValueError, OSError, EOFError, sqlite3.Error, zlib.error) as error:
        print(f"词库工具执行失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
