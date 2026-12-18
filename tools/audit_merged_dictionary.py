"""Offline, bounded verification of merged source and field provenance."""
import argparse
import json
import sqlite3
import sys
import tempfile
import zipfile
from collections import Counter
from contextlib import closing
from pathlib import Path

import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources


def audit(folder, runtime=None):
    folder = Path(folder).resolve()
    manifest = pack.load_json((folder / "manifest.json").read_text(encoding="utf8"))
    ids = pack.validate_manifest(manifest)
    summary = pack.load_json((folder / "provenance/source.json").read_text(encoding="utf8"))
    checksums = pack.load_json((folder / "checksums.json").read_text(encoding="utf8"))
    pack.require(checksums["algorithm"] == "sha256", "校验算法不符")
    files = checksums["files"]
    actual = {p.relative_to(folder).as_posix() for p in folder.rglob("*") if p.is_file() and p.name != "checksums.json"}
    pack.require(actual == set(files), "维护源包文件列表与校验清单不一致")
    for name, expected in files.items():
        path = (folder / name).resolve()
        pack.require(path.is_relative_to(folder) and path.stat().st_size == expected["bytes"] and sources.sha256_file(path) == expected["sha256"],
                     f"维护文件校验不符：{name}")
    with closing(sqlite3.connect(":memory:")) as db:
        db.executescript("CREATE TABLE entries(word TEXT PRIMARY KEY,id TEXT UNIQUE,body BLOB) WITHOUT ROWID; CREATE TABLE seen(word TEXT PRIMARY KEY) WITHOUT ROWID; CREATE TABLE local(dictionary_id TEXT,id TEXT,PRIMARY KEY(dictionary_id,id)) WITHOUT ROWID;")
        originals = folder / "provenance/local-candidates.jsonl"
        if originals.exists():
            with originals.open("rb") as stream:
                for number, raw in sources.bounded_lines(stream, 256 * 1024):
                    pack.require(raw is not None and raw.strip(), f"本地候选第 {number} 行为空或超长")
                    row = pack.load_json(raw.decode("utf8"))
                    pack.validate_entry(row["entry"], {"zhwiktionary", "cc-cedict"})
                    db.execute("INSERT INTO local VALUES (?,?)", (row["dictionaryId"], row["entry"]["id"]))
        for file in sorted((folder / "entries").glob("*.jsonl")):
            for _, entry in catalog.records(file):
                pack.validate_entry(entry, ids)
                db.execute("INSERT INTO entries VALUES (?,?,?)", (entry["headword"], entry["id"], pack.json_bytes(entry)))
        counts, examples = Counter(), []
        for _, trace in catalog.records(folder / "provenance/fields.jsonl"):
            word = trace["word"]
            db.execute("INSERT INTO seen VALUES (?)", (word,))
            if originals.exists():
                for match in trace["localMatches"]:
                    pack.require(db.execute("SELECT 1 FROM local WHERE dictionary_id=? AND id=?", (match["dictionaryId"], match["entryId"])).fetchone(),
                                 f"{word} 本地候选追溯缺失")
            counts["targets"] += 1
            counts["result_" + trace["result"]] += 1
            counts["queue_" + trace["acquisitionStatus"] + "_" + trace["result"]] += 1
            row = db.execute("SELECT id,body FROM entries WHERE word=?", (word,)).fetchone()
            if trace["result"] == "missing":
                pack.require(row is None, f"缺项 {word} 意外存在运行词条")
                continue
            pack.require(row and row[0] == trace["outputEntryId"], f"{word} 条目与追溯 ID 不一致")
            entry = pack.load_json(row[1].decode())
            pack.require({"character." + field for field in entry.get("character", {})} == set(trace["fields"]), f"{word} 单字字段来源不完整")
            pack.require({r["id"] for r in entry["readings"]} == {r["outputId"] for r in trace["readings"]}, f"{word} 读音来源不完整")
            pack.require({s["id"] for s in entry["senses"]} == {s["outputId"] for s in trace["senses"]}, f"{word} 释义来源不完整")
            selected_sources = {value["source"] for value in trace["fields"].values()}
            selected_sources.update(item["source"] for item in trace["readings"] if not item.get("deduplicated"))
            selected_sources.update(item["source"] for item in trace["senses"])
            if trace["hanDianFound"]:
                selected_sources.add("zdic")
            pack.require(set(entry["sourceRefs"]) == selected_sources, f"{word} 条目来源与字段来源不一致")
            if any(item.get("match") == "explicit-alias" for item in trace["senses"]):
                counts["entriesWithAliasMatchedSenses"] += 1
                if len(examples) < 5:
                    examples.append({"headword": word, "senseSource": "zhwiktionary", "match": "explicit-alias"})
        counts["entries"] = db.execute("SELECT count(*) FROM entries").fetchone()[0]
        pack.require(counts["targets"] == summary["counts"]["targets"] and counts["entries"] == summary["counts"]["entries"], "快照总数不符")
        pack.require(db.execute("SELECT count(*) FROM entries e LEFT JOIN seen s ON s.word=e.word WHERE s.word IS NULL").fetchone()[0] == 0, "运行条目缺少追溯记录")
    if runtime:
        with tempfile.TemporaryDirectory(prefix="dictionary-audit-") as temp:
            db_file = Path(temp) / "dictionary.sqlite"
            with zipfile.ZipFile(runtime) as archive:
                pack.require(archive.testzip() is None, "运行包 ZIP 损坏")
                release = pack.load_json(archive.read("manifest.json").decode("utf8"))
                pack.require(release["dictionaryId"] == manifest["dictionaryId"] and release["dataVersion"] == manifest["dataVersion"]
                             and release["sampleData"] == manifest["sampleData"] and release["entryCount"] == counts["entries"], "运行包清单不一致")
                db_file.write_bytes(archive.read("dictionary.sqlite"))
                database_info = release["files"]["dictionary.sqlite"]
                pack.require(sources.sha256_file(db_file) == database_info["sha256"] and db_file.stat().st_size == database_info["bytes"], "运行数据库散列不符")
                with closing(sqlite3.connect(db_file)) as db:
                    pack.require(db.execute("PRAGMA integrity_check").fetchone()[0] == "ok", "运行数据库完整性检查失败")
                    pack.require(not db.execute("PRAGMA foreign_key_check").fetchall(), "运行数据库外键检查失败")
                    pack.require(db.execute("SELECT count(*) FROM entries").fetchone()[0] == counts["entries"], "运行数据库词条数不符")
    return {"verified": True, "counts": dict(counts), "sampleData": manifest.get("sampleData", False), "examples": examples}


def main():
    parser = argparse.ArgumentParser(description="校验合并词库的逐字段来源与运行包")
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--runtime", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    try:
        result = audit(args.source, args.runtime)
        sources.write_json(args.report, result)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except (ValueError, OSError, KeyError, TypeError, sqlite3.Error, zipfile.BadZipFile) as error:
        print(f"合并词库校验失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
