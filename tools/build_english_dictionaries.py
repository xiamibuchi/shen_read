"""Build independent en-zh / zh-en packages from retained, editable source data."""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import re
import shutil
import tempfile
import unicodedata
from collections import Counter
from pathlib import Path

import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources
from profile_english_dictionary_sources import EN_WORD, HAN

POS = re.compile(r"^([A-Za-z]+(?:\.[A-Za-z]+)*\.)\s*(.*)$")
FORM = re.compile(r"([spdi3rt]):([A-Za-z]+(?:['’-][A-Za-z]+)*)\Z")
ROOT = Path(__file__).resolve().parents[1]


def identity(kind, *values):
    digest = hashlib.sha256(pack.json_bytes(["ecdict-v1", kind, *values])).hexdigest()
    return ("r_" + digest[:12]) if kind == "reading" else kind + "." + digest[:32]


def clean(text):
    return unicodedata.normalize("NFC", " ".join(text.split()))


def make_entry(record):
    word = clean(record["word"])
    pack.text(word, "英文词头", 200)
    if record.get("isExcluded", False):
        return None
    row = record["data"]
    translation = row.get("translation", "") or ""
    # Source CSV uses literal backslash-n separators as well as occasional actual newlines.
    lines = translation.replace("\\n", "\n").splitlines()
    senses, seen = [], set()
    for raw in lines:
        text = clean(raw)
        if not text or not HAN.search(text):
            continue
        match = POS.match(text)
        pos, gloss = (match.group(1), clean(match.group(2))) if match else (None, text)
        if not gloss or not HAN.search(gloss) or (pos, gloss) in seen:
            continue
        seen.add((pos, gloss))
        sense = {"id": identity("sense", word, pos or "", gloss), "readingIds": [], "gloss": gloss}
        if pos:
            sense["partOfSpeech"] = pos
        senses.append(sense)
    if not senses:
        return None
    readings = []
    phonetic = clean(row.get("phonetic", "") or "")
    if phonetic:
        readings.append({"id": identity("reading", "phonetic", phonetic), "scheme": "phonetic", "text": phonetic})
    # Only explicit source forms of a headword; entries that point to a different
    # lemma must not spread their own morphology over the lemma.
    exchange = row.get("exchange", "") or ""
    tokens = exchange.split("/")
    points_elsewhere = any(t.startswith("0:") and t[2:].casefold() != word.casefold() for t in tokens)
    aliases = []
    if not points_elsewhere:
        for token in tokens:
            match = FORM.fullmatch(token.strip())
            if match and match.group(2).casefold() != word.casefold():
                aliases.append(match.group(2))
    value = {"id": identity("entry", word), "headword": word, "aliases": sorted(set(aliases)),
             "readings": readings, "senses": senses, "sourceRefs": ["ecdict"]}
    pack.validate_entry(value, {"ecdict"})
    pack.require(len(pack.json_bytes(value)) <= pack.MAX_LINE_BYTES, "英文词条过长：" + word)
    return value


def input_records(source):
    if source.suffix == ".jsonl":
        yield from (row for _, row in catalog.records(source))
    else:
        with source.open("r", encoding="utf-8-sig", newline="") as stream:
            reader = csv.DictReader(stream)
            pack.require(reader.fieldnames and {"word", "phonetic", "translation", "exchange"} <= set(reader.fieldnames), "ECDICT 字段缺失")
            for row in reader:
                pack.require(None not in row, "ECDICT CSV 字段数量异常")
                yield {"headword": row["word"], "word": row["word"], "source": "ecdict", "reviewStatus": "not-reviewed", "isExcluded": False, "data": row}


def manifest(dictionary_id, name, source, target, source_specs, data_version):
    return {"format": pack.FORMAT, "formatVersion": 1, "dictionaryId": dictionary_id, "name": name,
            "dataVersion": data_version, "sourceLanguage": source, "targetLanguage": target, "sampleData": True, "sources": source_specs}


def build(ecdict, chinese_maintenance, output, version):
    ecdict, chinese_maintenance, output = ecdict.resolve(), chinese_maintenance.resolve(), output.resolve()
    pack.require(not output.exists(), "输出已存在，不能覆盖")
    pack.integer(version, "dataVersion")
    snapshot_layout = (chinese_maintenance / "sources/cc-cedict").is_dir()
    chinese_status = chinese_maintenance / ("review-status.jsonl" if snapshot_layout else "chinese-review-status.jsonl")
    cedict_source = chinese_maintenance / ("sources/cc-cedict" if snapshot_layout else "cc-cedict")
    pack.require(cedict_source.is_dir() and chinese_status.is_file(), "中文维护目录缺少 CC-CEDICT 或审核状态")
    status = {r["headword"]: r for _, r in catalog.records(chinese_status)}
    eligible = {word for word, row in status.items() if not row["isExcluded"]}
    excluded = {word for word, row in status.items() if row["isExcluded"]}
    counts = Counter()
    source_hash = sources.sha256_file(ecdict)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="bilingual-", dir=output.parent) as tmp:
        staged = Path(tmp) / "result"
        maintenance = staged / "maintenance"
        maintenance.mkdir(parents=True)
        shutil.copy2(chinese_status, maintenance / "chinese-review-status.jsonl")
        shutil.copytree(cedict_source, maintenance / "cc-cedict")
        specs = [{"id": "ecdict", "name": "ECDICT", "url": "https://github.com/skywind3000/ECDICT",
                  "license": "MIT", "attribution": "ECDICT contributors; source data transformed and phonetics preserved verbatim.",
                  "licenseFiles": ["licenses/ECDICT-MIT.txt"]}]
        folders = {}
        for kind, name in (("words", "英汉词典·单词"), ("terms", "英汉词典·短语与其他词头")):
            folder = staged / ("en-zh-" + kind)
            (folder / "entries").mkdir(parents=True)
            (folder / "licenses").mkdir()
            shutil.copy2(ROOT / "tools/licenses/ECDICT-MIT.txt", folder / "licenses/ECDICT-MIT.txt")
            sources.write_json(folder / "manifest.json", manifest("ecdict.en-zh." + kind, name, "en", "zh", specs, version))
            folders[kind] = folder
        with (maintenance / "ecdict.jsonl").open("wb") as raw, \
             (folders["words"] / "entries/part-0001.jsonl").open("wb") as words, \
             (folders["terms"] / "entries/part-0001.jsonl").open("wb") as terms:
            for record in input_records(ecdict):
                pack.require(record["headword"] == record["word"] == record["data"]["word"], "英文维护词头不一致")
                pack.require(type(record.get("isExcluded")) is bool, "英文排除标记必须是布尔值")
                if "entry" in record:
                    entry = None if record.get("isExcluded", False) else record["entry"]
                    if entry is not None:
                        pack.require(entry["headword"] == record["headword"], "英文标准条目词头不一致")
                        pack.validate_entry(entry, {"ecdict"})
                        pack.require(bool(entry["senses"]), "英文维护条目没有释义，应将 entry 设为空")
                else:
                    entry = make_entry(record)
                    record["entry"] = entry
                raw.write(pack.json_bytes(record))
                counts["ecdictSourceRecords"] += 1
                if not entry:
                    counts["englishWithoutChineseOrExcluded"] += 1
                    continue
                kind = "words" if EN_WORD.fullmatch(entry["headword"]) else "terms"
                (words if kind == "words" else terms).write(pack.json_bytes(entry))
                counts["english_" + kind] += 1
                counts["englishWithPhonetic"] += bool(entry["readings"])
                counts["englishWithForms"] += bool(entry["aliases"])
                counts["englishSenses"] += len(entry["senses"])
                if counts["ecdictSourceRecords"] % 100000 == 0:
                    print(f"已整理英文源记录 {counts['ecdictSourceRecords']} 条", flush=True)
    
        if sources.sha256_file(ecdict) != source_hash:
            raise ValueError("英文源文件在处理期间发生变化")
        zh_source = maintenance / "cc-cedict"
        zh = staged / "zh-en"
        (zh / "entries").mkdir(parents=True)
        shutil.copytree(zh_source / "licenses", zh / "licenses")
        zh_manifest = pack.load_json((zh_source / "manifest.json").read_text(encoding="utf8"))
        zh_manifest.update(dictionaryId="common-cedict.zh-en", name="常用汉英词典", dataVersion=version, sampleData=True)
        sources.write_json(zh / "manifest.json", zh_manifest)
        with (zh / "entries/part-0001.jsonl").open("wb") as out:
            for file in sorted((zh_source / "entries").glob("*.jsonl")):
                for _, entry in catalog.records(file):
                    counts["cedictSourceEntries"] += 1
                    word = entry["headword"]
                    if word not in eligible or word in excluded or not entry["senses"]:
                        continue
                    entry["aliases"] = [x for x in entry["aliases"] if x not in excluded]
                    out.write(pack.json_bytes(entry))
                    counts["chineseEntries"] += 1
                    counts["chineseSingle" if len(word) == 1 else "chineseWords"] += 1
                    counts["chineseSenses"] += len(entry["senses"])
        sizes = {}
        for kind, folder in [("en-zh-words", folders["words"]), ("en-zh-terms", folders["terms"]), ("zh-en", zh)]:
            print("正在生成 " + kind + " 词典包……", flush=True)
            target = staged / (kind + ".dictpack")
            release = pack.build(folder, target)
            sizes[kind] = {"entries": release["entryCount"], "dictpackBytes": target.stat().st_size,
                           "sqliteBytes": release["files"]["dictionary.sqlite"]["bytes"]}
        meta = {"format": "bilingual-dictionary-maintenance", "version": 1, "inputSha256": source_hash,
                "english": "ecdict.jsonl 的 entry 是可维护的结构化词条，data 保留来源原字段；保留来源和 isExcluded，可直接作为下次生成的输入。",
                "chinese": "cc-cedict 保存全量转换数据，chinese-review-status.jsonl 保存常用范围与排除标记。",
                "notes": ["音标按原文 phonetic 保存，不声称为标准 IPA 或指定地区", "英文词义按原始行、词性拆分；不猜测释义与读音对应关系", "中文简繁及英文词形沿来源明确关系索引", "未获得中文释义的英文记录只保留在维护数据"],
                "counts": dict(counts), "packages": sizes}
        sources.write_json(maintenance / "manifest.json", meta)
        sources.write_json(staged / "build-report.json", meta)
        staged.replace(output)
    return {"output": str(output), "counts": dict(counts), "packages": sizes}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--ecdict", type=Path, default=Path("build/dictionary-sources/ecdict.csv"))
    parser.add_argument("--chinese-maintenance", type=Path, default=Path("build/dictionary-maintenance/zh-snapshot-20261113"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--data-version", type=int, default=1)
    args = parser.parse_args()
    print(json.dumps(build(args.ecdict, args.chinese_maintenance, args.output, args.data_version), ensure_ascii=False, indent=2))
