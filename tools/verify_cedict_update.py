"""Verify a lossless CC-CEDICT ID/alias migration locally, using temporary SQLite."""

import argparse
import gzip
import json
import sqlite3
import sys
import tempfile
from collections import Counter
from contextlib import closing
from pathlib import Path

import convert_cedict as converter
import dictionary_pack as pack
import dictionary_sources as sources


def lines(path):
    with path.open("rb") as stream:
        for number, raw in sources.bounded_lines(stream, pack.MAX_LINE_BYTES):
            pack.require(raw is not None and raw.strip(), f"{path.name}:{number} 超长或空行")
            yield pack.load_json(raw.decode("utf-8"))


def verify(before, after, source, report):
    before, after, source, report = (Path(p).resolve() for p in (before, after, source, report))
    pack.require(not any(report.is_relative_to(p) for p in (before, after)) and report != source,
                 "审查报告不能覆盖词库或输入")
    source_hash = sources.sha256_file(source)
    counts = Counter()
    with tempfile.TemporaryDirectory(prefix="verify-cedict-") as temp:
        with closing(sqlite3.connect(Path(temp) / "verify.sqlite")) as db:
            db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF;
                CREATE TABLE entries(version INTEGER,id TEXT,payload TEXT,PRIMARY KEY(version,id)) WITHOUT ROWID;
                CREATE TABLE keys(version INTEGER,key TEXT,PRIMARY KEY(version,key)) WITHOUT ROWID;
                CREATE TABLE expected(id TEXT PRIMARY KEY) WITHOUT ROWID;
                CREATE TABLE readings(old_id TEXT PRIMARY KEY,new_id TEXT UNIQUE,numeric TEXT) WITHOUT ROWID;
                CREATE TABLE refs(version INTEGER,value BLOB,PRIMARY KEY(version,value)) WITHOUT ROWID;
            """)
            db.executescript("""CREATE TABLE merge_history(member_id TEXT PRIMARY KEY,canonical_id TEXT,traditional TEXT,simplified TEXT) WITHOUT ROWID;
                CREATE INDEX history_by_canonical ON merge_history(canonical_id,member_id);""")
            converter.load_merge_history(db, after / "provenance/entry-merges.jsonl")
            manifests = []
            for version, folder in enumerate((before, after)):
                provenance = pack.load_json((folder / "provenance/source.json").read_text(encoding="utf-8"))
                pack.require(provenance["source"]["sha256"] == source_hash, "前后版本必须来自同一输入快照")
                checksums = pack.load_json((folder / "checksums.json").read_text(encoding="utf-8"))["files"]
                for name, info in checksums.items():
                    path = (folder / name).resolve()
                    pack.require(path.is_relative_to(folder), "校验路径越界")
                    pack.require(path.stat().st_size == info["bytes"] and sources.sha256_file(path) == info["sha256"], "词库文件散列不符")
                    counts["checkedFiles"] += 1
                manifest = pack.load_json((folder / "manifest.json").read_text(encoding="utf-8"))
                manifests.append(manifest)
                source_ids = pack.validate_manifest(manifest)
                for path in sorted((folder / "entries").glob("*.jsonl")):
                    for entry in lines(path):
                        pack.validate_entry(entry, source_ids)
                        db.execute("INSERT INTO entries VALUES (?,?,?)", (version, entry["id"], json.dumps(entry, ensure_ascii=False)))
                        db.executemany("INSERT OR IGNORE INTO keys VALUES (?,?)", ((version, key) for key in pack.lookup_keys(entry)))
                        counts["beforeEntries" if version == 0 else "afterEntries"] += 1
            pack.require(manifests[0]["dictionaryId"] == manifests[1]["dictionaryId"], "词库身份变化")
            pack.require(manifests[1]["dataVersion"] > manifests[0]["dataVersion"], "数据版本必须递增")
            opener = gzip.open if source.suffix == ".gz" else open
            with opener(source, "rb") as stream:
                for _, raw in sources.bounded_lines(stream):
                    pack.require(raw is not None, "源数据行超长")
                    line = raw.decode("utf-8-sig").strip()
                    if not line or line.startswith("#"):
                        continue
                    record = sources.parse_cedict(line)
                    numeric = {converter.numeric_pinyin(record["pinyin"])}
                    for gloss in record["glosses"]:
                        numeric.update(converter.numeric_pinyin(m.group(3)) for m in converter.REFERENCE.finditer(converter.clean_text(gloss)))
                    for value in numeric:
                        db.execute("INSERT OR IGNORE INTO readings VALUES (?,?,?)",
                                   (converter.stable_id("reading", value), converter.short_reading_id(value), value))
            def reading_id(old):
                row = db.execute("SELECT new_id FROM readings WHERE old_id=?", (old,)).fetchone()
                pack.require(row is not None, "旧读音身份无法从原始数据重建")
                return row[0]

            def canonical(old):
                row = db.execute("SELECT canonical_id FROM merge_history WHERE member_id=?", (old,)).fetchone()
                return row[0] if row else old

            for old_id, payload in db.execute("SELECT id,payload FROM entries WHERE version=0 ORDER BY id"):
                old = json.loads(payload)
                target = canonical(old_id)
                row = db.execute("SELECT payload FROM entries WHERE version=1 AND id=?", (target,)).fetchone()
                pack.require(row is not None, f"旧词条缺少迁移目标：{old_id}")
                new = json.loads(row[0])
                db.execute("INSERT OR IGNORE INTO expected VALUES (?)", (target,))
                for reading in old["readings"]:
                    reading["id"] = reading_id(reading["id"])
                for sense in old["senses"]:
                    sense["readingIds"] = [reading_id(key) for key in sense["readingIds"]]
                for field in ("headword", "sourceRefs"):
                    pack.require(old[field] == new[field], f"{field} 发生变化：{old_id}")
                for field in ("readings", "senses"):
                    pack.require(sorted(old[field], key=lambda x: x["id"]) == sorted(new[field], key=lambda x: x["id"]),
                                 f"读音、释义内容或稳定 ID 发生变化：{old_id}")
                    if old_id == target:
                        pack.require(old[field] == new[field], f"主条目展示顺序变化：{old_id}")
                pack.require(set(pack.lookup_keys(old)) <= set(pack.lookup_keys(new)), f"原词形查询入口丢失：{old_id}")
                for field, value in old.get("character", {}).items():
                    actual = new.get("character", {}).get(field)
                    pack.require(set(value) <= set(actual or []) if isinstance(value, list) else value == actual, "单字资料丢失或冲突")
                counts["checkedEntryMigrations"] += 1
                counts["redirectedEntries"] += old_id != target
            pack.require(not db.execute("SELECT id FROM entries WHERE version=1 EXCEPT SELECT id FROM expected").fetchone(), "新版包含非预期词条")
            for first, second in ((0, 1), (1, 0)):
                pack.require(not db.execute("SELECT key FROM keys WHERE version=? EXCEPT SELECT key FROM keys WHERE version=?", (first, second)).fetchone(),
                             "前后查询键集合不同")
            for version, folder in enumerate((before, after)):
                for ref in lines(folder / "provenance/references.jsonl"):
                    if version == 0:
                        ref["entryId"] = canonical(ref["entryId"])
                        ref["targetEntryIds"] = sorted({canonical(key) for key in ref["targetEntryIds"]})
                        ref["targetReadingId"] = reading_id(ref["targetReadingId"])
                    else:
                        row = db.execute("SELECT payload FROM entries WHERE version=1 AND id=?", (ref["entryId"],)).fetchone()
                        pack.require(row is not None and ref["senseId"] in {s["id"] for s in json.loads(row[0])["senses"]}, "引用发起释义不存在")
                        pack.require(len(set(ref["targetEntryIds"])) == len(ref["targetEntryIds"]), "引用目标重复")
                        for target in ref["targetEntryIds"]:
                            row = db.execute("SELECT payload FROM entries WHERE version=1 AND id=?", (target,)).fetchone()
                            pack.require(row is not None and ref["targetReadingId"] in {r["id"] for r in json.loads(row[0])["readings"]}, "引用目标或读音不存在")
                        counts["checkedReferences"] += 1
                    db.execute("INSERT OR IGNORE INTO refs VALUES (?,?)", (version, pack.json_bytes(ref)))
            for first, second in ((0, 1), (1, 0)):
                pack.require(not db.execute("SELECT value FROM refs WHERE version=? EXCEPT SELECT value FROM refs WHERE version=?", (first, second)).fetchone(),
                             "前后引用关系不等价")
            counts["lookupKeys"] = db.execute("SELECT count(*) FROM keys WHERE version=1").fetchone()[0]
            counts["mergeGroups"] = db.execute("SELECT count(DISTINCT canonical_id) FROM merge_history").fetchone()[0]
    result = {"status": "passed", "sourceSha256": source_hash, "counts": dict(counts)}
    sources.write_json(report, result)
    return result


def main():
    parser = argparse.ArgumentParser(description="本地核对同快照 CC-CEDICT 合并前后释义、查询入口、稳定 ID 和引用是否等价")
    for name in ("before", "after", "source", "report"):
        parser.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        print(json.dumps(verify(args.before, args.after, args.source, args.report), ensure_ascii=False, indent=2))
        return 0
    except (ValueError, OSError, sqlite3.Error) as error:
        print(f"词库迁移核对失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
