"""Stream a JSONL dictionary into a disk-backed duplicate audit, printing only a summary."""

import argparse
import hashlib
import json
import sqlite3
import tempfile
from collections import Counter
from contextlib import closing
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources


def audit(folder, report_path, reading_id=None):
    folder, report_path = Path(folder).resolve(), Path(report_path).resolve()
    if report_path.is_relative_to(folder):
        raise ValueError("审查报告不能写入被审查的词库目录")
    manifest = pack.load_json((folder / "manifest.json").read_text(encoding="utf-8"))
    source_ids = pack.validate_manifest(manifest)
    counts, examples = Counter(), []
    report_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="duplicate-audit-", dir=report_path.parent) as temp:
        with closing(sqlite3.connect(Path(temp) / "audit.sqlite")) as db:
            db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-8192;
                CREATE TABLE entries(id TEXT PRIMARY KEY,headword TEXT,lexical_signature TEXT) WITHOUT ROWID;
                CREATE TABLE readings(entry_id TEXT,id TEXT,text TEXT,PRIMARY KEY(entry_id,id)) WITHOUT ROWID;
                CREATE INDEX readings_by_id ON readings(id,text);
            """)
            files = sorted((folder / "entries").glob("*.jsonl"))
            if not files:
                raise ValueError("缺少词条文件")
            for file in files:
                if not file.resolve().is_relative_to(folder):
                    raise ValueError("词条文件位于源目录之外")
                with file.open("rb") as stream:
                    for number, raw in sources.bounded_lines(stream, pack.MAX_LINE_BYTES):
                        if raw is None:
                            raise ValueError(f"{file.name}:{number} 行超过格式上限")
                        entry = pack.load_json(raw.decode("utf-8"))
                        pack.validate_entry(entry, source_ids)
                        counts["entries"] += 1
                        reading_values = {r["id"]: (r["scheme"], r["text"], r.get("region", "")) for r in entry["readings"]}
                        lexical = [entry["headword"], sorted(reading_values.values()),
                                   sorted((sorted(reading_values[key] for key in s["readingIds"]),
                                           s["gloss"], s.get("partOfSpeech", "")) for s in entry["senses"])]
                        signature = hashlib.sha256(pack.json_bytes(lexical)).hexdigest()
                        inserted = db.execute("INSERT OR IGNORE INTO entries VALUES (?,?,?)", (entry["id"], entry["headword"], signature))
                        counts["duplicateEntryIds"] += not inserted.rowcount
                        seen = set()
                        for reading in entry["readings"]:
                            counts["readingRows"] += 1
                            db.execute("INSERT OR IGNORE INTO readings VALUES (?,?,?)", (entry["id"], reading["id"], reading["text"]))
                            if reading["id"] == reading_id and len(examples) < 5:
                                examples.append({"entryId": entry["id"], "headword": entry["headword"],
                                                 "aliases": entry["aliases"], "reading": reading})
                        for sense in entry["senses"]:
                            key = (tuple(sorted(sense["readingIds"])), sense["gloss"], sense.get("partOfSpeech"))
                            counts["duplicateReadingGlossPairsWithinEntry"] += key in seen
                            seen.add(key)
                            counts["senses"] += 1
                        if counts["entries"] % 20000 == 0:
                            db.commit()
            db.commit()
            counts["distinctHeadwords"] = db.execute("SELECT count(DISTINCT headword) FROM entries").fetchone()[0]
            counts["headwordsWithMultipleEntries"] = db.execute("SELECT count(*) FROM (SELECT headword FROM entries GROUP BY headword HAVING count(*)>1)").fetchone()[0]
            counts["distinctReadingIds"] = db.execute("SELECT count(DISTINCT id) FROM readings").fetchone()[0]
            counts["readingIdsSharedAcrossEntries"] = db.execute("SELECT count(*) FROM (SELECT id FROM readings GROUP BY id HAVING count(*)>1)").fetchone()[0]
            counts["readingIdsWithMultipleTextsAcrossEntries"] = db.execute("SELECT count(*) FROM (SELECT id FROM readings GROUP BY id HAVING count(DISTINCT text)>1)").fetchone()[0]
            groups, redundant = db.execute("SELECT count(*),coalesce(sum(n-1),0) FROM "
                "(SELECT count(*) AS n FROM entries GROUP BY lexical_signature HAVING count(*)>1)").fetchone()
            counts["identicalLexicalContentGroups"] = groups
            counts["additionalEntriesWithIdenticalLexicalContent"] = redundant
            matches = db.execute("SELECT count(*) FROM readings WHERE id=?", (reading_id,)).fetchone()[0]
    result = {"counts": counts, "readingProbe": {"id": reading_id, "matches": matches, "examples": examples},
              "note": "词汇内容比较忽略繁体别名、单字资料和来源记录；候选不等于可以直接删除。读音 ID 在通用格式中仅要求条目内唯一。"}
    sources.write_json(report_path, result)
    return result


def main():
    parser = argparse.ArgumentParser(description="词库重复与读音 ID 关联审查")
    parser.add_argument("--source", required=True, type=Path)
    parser.add_argument("--report", required=True, type=Path)
    parser.add_argument("--reading-id")
    args = parser.parse_args()
    try:
        print(json.dumps(audit(args.source, args.report, args.reading_id), ensure_ascii=False, indent=2))
    except (ValueError, OSError, sqlite3.Error) as error:
        parser.exit(1, f"词库审查失败：{error}\n")


if __name__ == "__main__":
    main()
