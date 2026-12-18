"""Build a reproducible offline common Chinese dictionary with field-level provenance.

Reads a short, consistent SQLite backup of the crawler queue; never writes to it or
performs network requests. Source archives are streamed and checked against the
versions used by the plan. The resulting package is a separate derived snapshot.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import re
import shutil
import sqlite3
import sys
import tempfile
import unicodedata
import zipfile
from collections import Counter
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path

import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources
import zdic_dictionary as zdic

WIKI = "zhwiktionary.zh-zh"
CEDICT = "cc-cedict.zh-en"
MANUAL = "manual-supplement"


def identifier(kind, *parts):
    return kind + "." + hashlib.sha256(pack.json_bytes(["common-merged-v1", kind, *parts])).hexdigest()[:32]


def reading_key(reading):
    return (reading["scheme"], "".join(unicodedata.normalize("NFC", reading["text"]).casefold().split()), reading.get("region", ""))


def choose_candidates(word, rows):
    """Prefer exact headwords; explicit alias matches are retained and labelled."""
    exact = [item for item in rows if item["entry"]["headword"] == word]
    return exact if exact else rows


def merge_entry(word, category, state, candidate, local, supplement_ids, manual_entries=None):
    base = candidate["entry"] if candidate else None
    sources_used = set()
    trace = {"word": word, "category": category, "acquisitionStatus": state,
             "hanDianFound": bool(base), "fields": {}, "readings": [], "senses": [], "localMatches": []}
    entry = {"id": zdic.stable_id("entry", word), "headword": word, "aliases": [],
             "readings": [], "senses": [], "sourceRefs": []}
    if base:
        pack.require(base["headword"] == word, "汉典结果与标准词头不一致")
        entry.update({key: base[key] for key in ("id", "headword", "aliases")})
        sources_used.add("zdic")
        trace["hanDian"] = {"entryId": base["id"], "url": candidate["response"]["url"],
                            "pageSha256": candidate["response"]["sha256"], "termsSha256": candidate["termsSha256"]}
    wiki = sorted((item for item in local if item["dictionaryId"] == WIKI), key=lambda item: item["entry"]["id"])
    cedict = sorted((item for item in local if item["dictionaryId"] == CEDICT), key=lambda item: item["entry"]["id"])
    for item in local:
        trace["localMatches"].append({"dictionaryId": item["dictionaryId"], "dataVersion": item["dataVersion"],
            "entryId": item["entry"]["id"], "headword": item["entry"]["headword"],
            "match": "headword" if item["entry"]["headword"] == word else "explicit-alias"})
    wiki = choose_candidates(word, wiki)
    cedict = choose_candidates(word, cedict)
    char = dict(base.get("character", {})) if base else {}
    if base:
        for field in char:
            trace["fields"]["character." + field] = {"source": "zdic", "entryId": base["id"]}
    # Glyph structure, strokes and radicals are never copied from a different glyph.
    if len(word) == 1:
        for item in wiki:
            source_entry = item["entry"]
            if source_entry["headword"] != word:
                continue
            for field, value in source_entry.get("character", {}).items():
                if word == "人" and field == "simplified":
                    value = [form for form in value if form != "𱎚"]
                    if not value:
                        continue
                if field not in char:
                    char[field] = value
                    sources_used.add("zhwiktionary")
                    trace["fields"]["character." + field] = {"source": "zhwiktionary", "dictionaryId": WIKI,
                        "entryId": source_entry["id"], "field": field}
    if char:
        entry["character"] = char

    reading_lookup, selected_readings = {}, []
    if base and base["readings"]:
        for reading in base["readings"]:
            selected_readings.append(("zdic", base["id"], reading, None))
    else:
        # Preserve all readings from one preferred dictionary, rather than silently
        # mixing disagreeing pronouncing systems or guessing which is correct.
        selected = [item for item in wiki if item["entry"]["readings"]]
        dictionary = WIKI
        if not selected:
            selected, dictionary = [item for item in cedict if item["entry"]["readings"]], CEDICT
        for item in selected:
            source_entry = item["entry"]
            for reading in source_entry["readings"]:
                underlying = ("cc-cedict" if dictionary == CEDICT or (source_entry["id"], reading["id"]) in supplement_ids
                              else "zhwiktionary")
                selected_readings.append((underlying, source_entry["id"], reading, dictionary))
    for source, source_entry_id, reading, dictionary in selected_readings:
        key = reading_key(reading)
        if key in reading_lookup:
            trace["readings"].append({"outputId": reading_lookup[key], "source": source, "dictionaryId": dictionary,
                                      "entryId": source_entry_id, "readingId": reading["id"], "deduplicated": True})
            continue
        output_reading = dict(reading)
        if source != "zdic":
            output_reading["id"] = identifier("reading", word, source, source_entry_id, reading["id"])
        entry["readings"].append(output_reading)
        reading_lookup[key] = output_reading["id"]
        sources_used.add(source)
        trace["readings"].append({"outputId": output_reading["id"], "source": source, "dictionaryId": dictionary,
                                  "entryId": source_entry_id, "readingId": reading["id"]})

    if base and base["senses"]:
        entry["senses"] = base["senses"]
        for sense in base["senses"]:
            trace["senses"].append({"outputId": sense["id"], "source": "zdic", "entryId": base["id"], "senseId": sense["id"]})
    else:
        for item in wiki:
            source_entry = item["entry"]
            source_readings = {reading["id"]: reading for reading in source_entry["readings"]}
            for sense in source_entry["senses"]:
                output_sense = dict(sense)
                output_sense["id"] = identifier("sense", word, WIKI, source_entry["id"], sense["id"])
                output_sense["readingIds"] = list(dict.fromkeys(reading_lookup[reading_key(source_readings[rid])]
                    for rid in sense["readingIds"] if rid in source_readings and reading_key(source_readings[rid]) in reading_lookup))
                entry["senses"].append(output_sense)
                sources_used.add("zhwiktionary")
                trace["senses"].append({"outputId": output_sense["id"], "source": "zhwiktionary", "dictionaryId": WIKI,
                    "entryId": source_entry["id"], "senseId": sense["id"],
                    "match": "headword" if source_entry["headword"] == word else "explicit-alias",
                    "unmappedReadingIds": [rid for rid in sense["readingIds"] if rid not in source_readings
                        or reading_key(source_readings[rid]) not in reading_lookup]})
    for item in (manual_entries or {}).get(word, []):
        reading = {"id": identifier("reading", word, MANUAL, item["reading"]), "scheme": "pinyin", "text": item["reading"]}
        key = reading_key(reading)
        if key not in reading_lookup:
            entry["readings"].append(reading)
            reading_lookup[key] = reading["id"]
            trace["readings"].append({"outputId": reading["id"], "source": MANUAL, "entryId": word, "readingId": reading["id"]})
        rid = reading_lookup[key]
        sense = {"id": identifier("sense", word, MANUAL, rid, item["gloss"]), "readingIds": [rid], "gloss": item["gloss"]}
        entry["senses"].append(sense)
        trace["senses"].append({"outputId": sense["id"], "source": MANUAL, "entryId": word, "senseId": sense["id"]})
        sources_used.add(MANUAL)
    if not (entry["readings"] or entry["senses"] or entry.get("character")):
        trace["result"] = "missing"
        return None, trace
    entry["sourceRefs"] = sorted(sources_used)
    trace["result"] = "han-dian-and-local" if "zdic" in sources_used and len(sources_used) > 1 else (
        "han-dian" if "zdic" in sources_used else "local-fill")
    trace["outputEntryId"] = entry["id"]
    trace["hasChineseExplanation"] = bool(entry["senses"])
    pack.validate_entry(entry, {"zdic", "zhwiktionary", "cc-cedict", MANUAL})
    pack.require(len(pack.json_bytes(entry)) <= pack.MAX_LINE_BYTES, f"{word} 合并后超过格式单行上限，不截断")
    return entry, trace


def load_manifest(folder, expected_id):
    folder = Path(folder).resolve()
    manifest = pack.load_json((folder / "manifest.json").read_text(encoding="utf8"))
    ids = pack.validate_manifest(manifest)
    pack.require(manifest["dictionaryId"] == expected_id, "输入词库 ID 不符合要求")
    pack.require(manifest["sourceLanguage"] == "zh", "输入词库须为中文词头")
    return folder, manifest, ids


def export_exclusion(queue, workspace, staged, word):
    row = queue.execute("SELECT evidence FROM priority_exclusions WHERE word=?", (word,)).fetchone()
    pack.require(row is not None, f"{word} 的排除证据缺失")
    evidence = pack.load_json(row[0].decode())
    kind, status = evidence["evidence"], evidence["response"]["status"]
    pack.require(evidence["word"] == word and ((kind == "http-404" and status == 404)
                 or (kind == "explicit-no-result-page" and status == 200)), f"{word} 的排除证据不是明确未找到")
    digest = evidence["evidenceBodySha256"]
    pack.require(re.fullmatch(r"[0-9a-f]{64}", digest) is not None, "缺项证据散列无效")
    src = workspace / "priority-evidence" / (digest + ".html.gz")
    with gzip.open(src, "rb") as stream:
        body = stream.read(zdic.MAX_PAGE_BYTES + 1)
    pack.require(len(body) <= zdic.MAX_PAGE_BYTES and hashlib.sha256(body).hexdigest() == digest,
                 f"{word} 的排除证据内容不一致")
    evidence_dir = staged / "provenance/exclusion-evidence"
    evidence_dir.mkdir(exist_ok=True)
    target = evidence_dir / src.name
    if not target.exists():
        shutil.copyfile(src, target)
    return evidence


def build(workspace, wiki_folder, cedict_folder, references, output, data_version=1, *, build_runtime=True,
          manual_path=None):
    manual_entries = pack.load_json(Path(manual_path).read_text(encoding="utf8"))["entries"] if manual_path else {}
    workspace, output, references = Path(workspace).resolve(), Path(output).resolve(), Path(references).resolve()
    archive = output.with_name(output.name + ".source.zip")
    runtime = output.with_name(output.name + ".dictpack")
    pack.integer(data_version, "dataVersion")
    pack.require(not output.exists() and not archive.exists() and (not build_runtime or not runtime.exists()), "目标已存在，请使用新的输出名称")
    wiki_folder, wiki_manifest, wiki_ids = load_manifest(wiki_folder, WIKI)
    cedict_folder, cedict_manifest, cedict_ids = load_manifest(cedict_folder, CEDICT)
    pack.require(wiki_manifest["targetLanguage"] == "zh" and cedict_manifest["targetLanguage"] == "en", "来源语言方向不符")
    pack.require(not any(output.is_relative_to(path) or path.is_relative_to(output)
                 for path in (workspace, wiki_folder, cedict_folder, references.parent)), "输出目录与原数据重叠")
    output.parent.mkdir(parents=True, exist_ok=True)
    catalog.reference_manifest(references)  # Recheck both standard data files and their recorded hashes.
    started = datetime.now(timezone.utc).isoformat()
    with tempfile.TemporaryDirectory(prefix="common-merged-", dir=output.parent) as temporary:
        root = Path(temporary)
        queue_copy = root / "snapshot.sqlite"
        print("正在保存汉典队列的一致性快照……", file=sys.stderr, flush=True)
        # SQLite backup is a consistent snapshot and does not block the network worker for the full conversion.
        with closing(zdic.connect(workspace, readonly=True)) as original, closing(sqlite3.connect(queue_copy)) as snapshot:
            original.backup(snapshot, pages=256, sleep=0.05)
        with closing(sqlite3.connect(queue_copy)) as queue:
            plan = zdic.require_common_plan(queue)
            pack.require(sources.sha256_file(references) == plan["referenceManifestSha256"], "标准名单与采集计划不一致")
            snapshots = {i["dictionaryId"]: i for i in plan["inputs"]}
            for manifest in (wiki_manifest, cedict_manifest):
                record = snapshots.get(manifest["dictionaryId"])
                pack.require(record and record["dataVersion"] == manifest["dataVersion"], "输入词库与采集计划版本不一致")
            states = dict(queue.execute("SELECT status,count(*) FROM queue GROUP BY status"))
            has_exclusions = bool(queue.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='priority_exclusions'").fetchone())
            pack.require(has_exclusions or states.get("excluded", 0) == 0, "队列存在排除项但缺少证据表")
            complete = states.get("pending", 0) == 0 and states.get("failed", 0) == 0
            index_path = root / "local.sqlite"
            with closing(sqlite3.connect(index_path)) as index:
                index.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-8192;
                    CREATE TABLE wanted(dictionary_id TEXT,id TEXT,PRIMARY KEY(dictionary_id,id)) WITHOUT ROWID;
                    CREATE TABLE local(dictionary_id TEXT,id TEXT,body BLOB,PRIMARY KEY(dictionary_id,id)) WITHOUT ROWID;
                    CREATE TABLE supplements(id TEXT,reading_id TEXT,PRIMARY KEY(id,reading_id)) WITHOUT ROWID;
                    CREATE TABLE used_wiki(id TEXT PRIMARY KEY) WITHOUT ROWID;
                """)
                index.execute("ATTACH DATABASE ? AS queue_db", (str(queue_copy),))
                index.execute("INSERT INTO wanted SELECT DISTINCT m.dictionary_id,m.entry_id FROM queue_db.baseline_matches m JOIN queue_db.queue q ON q.word=m.word")
                input_info = []
                for folder, manifest, valid_ids in ((wiki_folder, wiki_manifest, wiki_ids), (cedict_folder, cedict_manifest, cedict_ids)):
                    dictionary_id = manifest["dictionaryId"]
                    print(f"正在流式核验本地词库：{dictionary_id}", file=sys.stderr, flush=True)
                    expected = snapshots[dictionary_id]["entryFilesSha256"]
                    actual_paths = sorted((folder / "entries").glob("*.jsonl"))
                    pack.require({p.relative_to(folder).as_posix() for p in actual_paths} == set(expected), "输入词库文件与计划不一致")
                    read_count, selected = 0, 0
                    for path in actual_paths:
                        pack.require(path.resolve().is_relative_to(folder), "输入文件越界")
                        name = path.relative_to(folder).as_posix()
                        before = sources.sha256_file(path)
                        pack.require(before == expected[name], "输入词库已变化，不能使用旧匹配关系")
                        for _, entry in catalog.records(path):
                            pack.validate_entry(entry, valid_ids)
                            read_count += 1
                            if index.execute("SELECT 1 FROM wanted WHERE dictionary_id=? AND id=?", (dictionary_id, entry["id"])).fetchone():
                                index.execute("INSERT INTO local VALUES (?,?,?)", (dictionary_id, entry["id"], pack.json_bytes(entry)))
                                selected += 1
                        pack.require(sources.sha256_file(path) == before, "读取期间输入词库变化")
                        index.commit()
                    pack.require(read_count == snapshots[dictionary_id]["entries"], "来源词库记录数与采集计划不符")
                    wanted = index.execute("SELECT count(*) FROM wanted WHERE dictionary_id=?", (dictionary_id,)).fetchone()[0]
                    pack.require(selected == wanted, "源词库缺少计划引用的条目")
                    input_info.append({"dictionaryId": dictionary_id, "dataVersion": manifest["dataVersion"],
                        "manifestSha256": sources.sha256_file(folder / "manifest.json"), "entries": read_count,
                        "matchedEntries": selected, "entryFilesSha256": expected})
                supplement_path = wiki_folder / "provenance/reading-supplements.jsonl"
                pack.require(supplement_path.is_file(), "维基词库缺少 CC-CEDICT 拼音补充来源记录")
                supplement_hash = sources.sha256_file(supplement_path)
                for _, row in catalog.records(supplement_path):
                    if index.execute("SELECT 1 FROM local WHERE dictionary_id=? AND id=?", (WIKI, row["entryId"])).fetchone():
                        for rid in row["readingIds"]:
                            index.execute("INSERT OR IGNORE INTO supplements VALUES (?,?)", (row["entryId"], rid))
                pack.require(sources.sha256_file(supplement_path) == supplement_hash, "拼音来源记录读取期间变化")
                index.commit()

                staged = root / "source"
                for name in ("entries", "licenses", "provenance"):
                    (staged / name).mkdir(parents=True)
                counts, term_hashes = Counter(), set()
                # Retain every matched local original once, even when HanDian won.
                # fields.jsonl links these source candidates to each standard target.
                with (staged / "provenance/local-candidates.jsonl").open("wb") as original_stream:
                    for dictionary_id, entry_id, body in index.execute("SELECT dictionary_id,id,body FROM local ORDER BY dictionary_id,id"):
                        original_stream.write(pack.json_bytes({"dictionaryId": dictionary_id,
                            "dataVersion": snapshots[dictionary_id]["dataVersion"], "entry": pack.load_json(body.decode())}))
                        counts["localCandidates_" + dictionary_id] += 1
                        if dictionary_id == WIKI:
                            index.execute("INSERT OR IGNORE INTO used_wiki VALUES (?)", (entry_id,))
                index.commit()
                with (staged / "provenance/fields.jsonl").open("wb") as trace_stream, \
                     (staged / "provenance/missing.jsonl").open("wb") as missing_stream, \
                     (staged / "provenance/excluded.jsonl").open("wb") as excluded_stream:
                    entry_stream = None
                    try:
                        for word, category, state, raw in queue.execute("SELECT word,category,status,candidate FROM queue ORDER BY word"):
                            if state == "excluded":
                                excluded_stream.write(pack.json_bytes(export_exclusion(queue, workspace, staged, word)))
                                counts["excludedTargets"] += 1
                                continue
                            candidate = pack.load_json(raw.decode()) if state == "parsed" and raw else None
                            pack.require(state != "parsed" or candidate is not None, "汉典队列中的已解析项缺少内容")
                            local = []
                            for dictionary_id, entry_id in queue.execute("SELECT dictionary_id,entry_id FROM baseline_matches WHERE word=? ORDER BY dictionary_id,entry_id", (word,)):
                                row = index.execute("SELECT body FROM local WHERE dictionary_id=? AND id=?", (dictionary_id, entry_id)).fetchone()
                                if row:
                                    local.append({"dictionaryId": dictionary_id, "dataVersion": snapshots[dictionary_id]["dataVersion"],
                                                  "entry": pack.load_json(row[0].decode())})
                            supplement_ids = {(eid, rid) for item in local if item["dictionaryId"] == WIKI
                                for eid, rid in index.execute("SELECT id,reading_id FROM supplements WHERE id=?", (item["entry"]["id"],))}
                            entry, trace = merge_entry(word, category, state, candidate, local, supplement_ids, manual_entries)
                            counts["targets"] += 1
                            if counts["targets"] % 10000 == 0:
                                print(f"已合并 {counts['targets']} 个常用目标", file=sys.stderr, flush=True)
                            counts["queue_" + state] += 1
                            counts["result_" + trace["result"]] += 1
                            if candidate:
                                term_hashes.add(candidate["termsSha256"])
                            if entry:
                                if counts["entries"] % 10000 == 0:
                                    if entry_stream:
                                        entry_stream.close()
                                    entry_stream = (staged / "entries" / f"part-{counts['entries']//10000+1:04d}.jsonl").open("wb")
                                entry_stream.write(pack.json_bytes(entry))
                                counts["entries"] += 1
                                counts["withChineseSenses"] += bool(entry["senses"])
                                counts["withoutChineseSenses"] += not bool(entry["senses"])
                                counts["withPinyin"] += any(r["scheme"] == "pinyin" for r in entry["readings"])
                                for field in trace["fields"].values():
                                    counts["characterField_" + field["source"]] += 1
                                for reading in trace["readings"]:
                                    if not reading.get("deduplicated"):
                                        counts["reading_" + reading["source"]] += 1
                                for sense in trace["senses"]:
                                    counts["sense_" + sense["source"]] += 1
                                    if sense.get("unmappedReadingIds"):
                                        counts["sensesWithUnmappedReadings"] += 1
                                    if sense.get("match") == "explicit-alias":
                                        counts["sensesFromAliasMatch"] += 1
                                for row in trace["senses"] + trace["readings"]:
                                    if row.get("dictionaryId") == WIKI:
                                        index.execute("INSERT OR IGNORE INTO used_wiki VALUES (?)", (row["entryId"],))
                                for row in trace["fields"].values():
                                    if row.get("dictionaryId") == WIKI:
                                        index.execute("INSERT OR IGNORE INTO used_wiki VALUES (?)", (row["entryId"],))
                                if not entry["senses"]:
                                    missing_stream.write(pack.json_bytes({"headword": word, "category": category, "status": "missing-chinese-explanation", "entryId": entry["id"], "acquisitionStatus": state}))
                            else:
                                missing_stream.write(pack.json_bytes({"headword": word, "category": category, "status": "missing-entry", "acquisitionStatus": state}))
                            trace_stream.write(pack.json_bytes(trace))
                    finally:
                        if entry_stream:
                            entry_stream.close()
                index.commit()
                pack.require(counts["excludedTargets"] == states.get("excluded", 0), "排除项目数量不一致")
                pack.require(counts["entries"] > 0, "没有可导出的词条")
                wiki_trace = wiki_folder / "provenance/records.jsonl"
                pack.require(wiki_trace.is_file(), "维基词库缺少页面来源追溯")
                wiki_trace_hash = sources.sha256_file(wiki_trace)
                with (staged / "provenance/wiktionary-records.jsonl").open("wb") as stream:
                    for _, row in catalog.records(wiki_trace):
                        if index.execute("SELECT 1 FROM used_wiki WHERE id=?", (row["entryId"],)).fetchone():
                            stream.write(pack.json_bytes(row))
                pack.require(sources.sha256_file(wiki_trace) == wiki_trace_hash, "维基来源记录读取期间变化")
                with (staged / "provenance/wiktionary-reading-supplements.jsonl").open("wb") as stream:
                    for _, row in catalog.records(supplement_path):
                        if index.execute("SELECT 1 FROM used_wiki WHERE id=?", (row["entryId"],)).fetchone():
                            stream.write(pack.json_bytes(row))
                pack.require(sources.sha256_file(supplement_path) == supplement_hash, "拼音来源记录读取期间变化")

                # Keep upstream notices, page attribution, and the terms snapshots in the deliverable.
                source_descriptors = []
                for item in wiki_manifest["sources"]:
                    if item["id"] in ("zhwiktionary", "cc-cedict"):
                        source_descriptors.append(item)
                        for name in item["licenseFiles"]:
                            source_path = (wiki_folder / name).resolve()
                            pack.require(source_path.is_relative_to(wiki_folder) and source_path.is_file(), "维基词库许可文件缺失")
                            target = staged / name
                            if target.exists():
                                pack.require(sources.sha256_file(target) == sources.sha256_file(source_path), "许可文件同名但内容不同")
                            else:
                                shutil.copyfile(source_path, target)
                pack.require({item["id"] for item in source_descriptors} == {"zhwiktionary", "cc-cedict"}, "维基来源许可声明不完整")
                zdic_notice = "Source: 汉典 / ZDIC.NET, https://zdic.net/terms/\nTerms snapshot declares CC0 1.0.\nChanges: extract public basic data; join missing fields with locally available sources.\nIndividual field provenance is preserved in provenance/fields.jsonl.\n"
                (staged / "licenses/ZDIC-NOTICE.txt").write_text(zdic_notice, encoding="utf8")
                terms_files = ["licenses/ZDIC-NOTICE.txt"]
                for digest in sorted(term_hashes):
                    pack.require(len(digest) == 64 and all(c in "0123456789abcdef" for c in digest), "条款快照散列无效")
                    src = workspace / "policy-history" / (digest + ".terms.txt")
                    text = src.read_text(encoding="utf8")
                    pack.require(re.search(r"[汉漢]典奉行\s*CC0\s*1\.0", text), "汉典条款快照许可声明缺失")
                    name = f"licenses/ZDIC-TERMS-{digest[:16]}.txt"
                    (staged / name).write_text(text, encoding="utf8")
                    terms_files.append(name)
                source_descriptors.insert(0, {"id": "zdic", "name": "汉典 / ZDIC.NET", "url": zdic.ROOT + "/terms/",
                    "license": "CC0-1.0", "attribution": "汉典公开基础词条；字段来源与网页散列保存在维护源包。", "licenseFiles": terms_files})
                if manual_path:
                    shutil.copyfile(manual_path, staged / "provenance/manual-chinese-supplements.json")
                    (staged / "licenses/MANUAL-SUPPLEMENT.txt").write_text("用户提供的人工补充；许可状态未单独声明。\n", encoding="utf8")
                    source_descriptors.append({"id": MANUAL, "name": "用户提供的人工补充", "license": "NOASSERTION",
                        "attribution": "用户提供；逐条记录保存在维护源包。", "licenseFiles": ["licenses/MANUAL-SUPPLEMENT.txt"]})
                manifest = {"format": pack.FORMAT, "formatVersion": 1, "dictionaryId": "common-merged.zh-zh",
                    "name": "常用汉汉词库（汉典优先，本地补充）", "dataVersion": data_version,
                    "sourceLanguage": "zh", "targetLanguage": "zh", "sampleData": not complete, "sources": source_descriptors}
                pack.validate_manifest(manifest)
                sources.write_json(staged / "manifest.json", manifest)
                sources.write_json(staged / "provenance/source.json", {"format": "common-merged-provenance", "formatVersion": 1,
                    "createdAt": started, "snapshotPlanSha256": plan["planSha256"], "referenceManifestSha256": plan["referenceManifestSha256"],
                    "toolSha256": sources.sha256_file(Path(__file__)),
                    "acquisitionComplete": complete, "queueStates": states, "counts": dict(counts), "inputs": input_info,
                    "wikiRecordFileSha256": wiki_trace_hash, "wikiSupplementFileSha256": supplement_hash,
                    "note": "单次队列一致性快照；只填缺失字段。汉典冲突优先，维基提供中文释义，CC-CEDICT 仅提供读音；未匹配读音不强行关联。"})
                files = {p.relative_to(staged).as_posix(): {"bytes": p.stat().st_size, "sha256": sources.sha256_file(p)}
                         for p in sorted(staged.rglob("*")) if p.is_file()}
                sources.write_json(staged / "checksums.json", {"algorithm": "sha256", "files": files})
                with zipfile.ZipFile(root / "source.zip", "w", compression=zipfile.ZIP_DEFLATED) as package:
                    for path in sorted(staged.rglob("*")):
                        if path.is_file():
                            info = zipfile.ZipInfo(path.relative_to(staged).as_posix(), (1980, 1, 1, 0, 0, 0))
                            info.compress_type = zipfile.ZIP_DEFLATED
                            info.external_attr = 0o100644 << 16
                            with path.open("rb") as source, package.open(info, "w") as destination:
                                shutil.copyfileobj(source, destination)
                if build_runtime:
                    print("正在构建可迁移的 SQLite 词库包……", file=sys.stderr, flush=True)
                    pack.build(staged, root / "release.dictpack")
                (root / "source.zip").replace(archive)
                if build_runtime:
                    (root / "release.dictpack").replace(runtime)
                staged.rename(output)
            return {"output": str(output), "archive": str(archive), "runtime": str(runtime) if build_runtime else None,
                    "acquisitionComplete": complete, "queueStates": states, "counts": dict(counts)}


def main(argv=None):
    parser = argparse.ArgumentParser(description="离线合并常用汉汉词库，汉典优先、缺项使用本地来源并逐字段留痕")
    parser.add_argument("--workspace", type=Path, default=Path("build/dictionary-sources/zdic"))
    parser.add_argument("--wiki", type=Path, default=Path("build/dictionaries/zhwiktionary-zh-zh-v1-release"))
    parser.add_argument("--cedict", type=Path, default=Path("build/dictionaries/cc-cedict-zh-en-v2-verified"))
    parser.add_argument("--references", type=Path, default=zdic.DEFAULT_REFERENCES)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--data-version", type=int, required=True, help="每次发布新快照递增，以便独立更新")
    parser.add_argument("--source-only", action="store_true")
    parser.add_argument("--manual", type=Path, help="显式提供额外人工补充文件；默认不加载历史资料")
    args = parser.parse_args(argv)
    try:
        result = build(args.workspace, args.wiki, args.cedict, args.references, args.output, args.data_version,
                       build_runtime=not args.source_only, manual_path=args.manual)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except (ValueError, OSError, sqlite3.Error, KeyError, TypeError) as error:
        print(f"本地词库合并失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
