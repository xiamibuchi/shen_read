"""Count headword lengths without loading a JSONL dictionary into memory."""

import argparse
import json
import sqlite3
import sys
import tempfile
import unicodedata
from contextlib import closing
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources


def single_character_kind(value):
    name = unicodedata.name(value, "")
    if name.startswith(("CJK UNIFIED IDEOGRAPH-", "CJK COMPATIBILITY IDEOGRAPH-")) or value == "〇":
        return "han"
    return {"L": "otherLetter", "N": "number", "P": "punctuation", "S": "symbol"}.get(
        unicodedata.category(value)[0], "other")


def stats(folder, report_path):
    folder, report_path = Path(folder).resolve(), Path(report_path).resolve()
    pack.require(not report_path.is_relative_to(folder), "统计报告不能写入被统计的词库目录")
    manifest = pack.load_json((folder / "manifest.json").read_text(encoding="utf-8"))
    source_ids = pack.validate_manifest(manifest)
    files = sorted((folder / "entries").glob("*.jsonl"))
    pack.require(files, "缺少 entries/*.jsonl")
    report_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="dictionary-stats-", dir=report_path.parent) as temp:
        with closing(sqlite3.connect(Path(temp) / "stats.sqlite")) as db:
            db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-8192;
                CREATE TABLE entries(id TEXT PRIMARY KEY,headword TEXT,length INTEGER,kind TEXT) WITHOUT ROWID;
            """)
            count = 0
            for path in files:
                pack.require(path.resolve().is_relative_to(folder), "条目文件位于词库目录之外")
                with path.open("rb") as stream:
                    for number, raw in sources.bounded_lines(stream, pack.MAX_LINE_BYTES):
                        try:
                            pack.require(raw is not None and bool(raw.strip()), "JSONL 行超长或为空")
                            entry = pack.load_json(raw.decode("utf-8"))
                            pack.validate_entry(entry, source_ids)
                            word = entry["headword"]
                            kind = single_character_kind(word) if len(word) == 1 else "multiple"
                            try:
                                db.execute("INSERT INTO entries VALUES (?,?,?,?)", (entry["id"], word, len(word), kind))
                            except sqlite3.IntegrityError as error:
                                raise ValueError("跨分片词条 ID 重复，不能作为独立词条计数") from error
                            count += 1
                            pack.require(count <= pack.MAX_ENTRIES, "词条数超过格式上限")
                            if count % 20_000 == 0:
                                db.commit()
                        except (ValueError, TypeError, KeyError) as error:
                            raise ValueError(f"{path.name}:{number}: {error}") from error
            pack.require(count > 0, "词库为空")
            db.commit()
            distribution = [{"codePoints": length, "entries": entries, "distinctHeadwords": distinct}
                            for length, entries, distinct in db.execute(
                                "SELECT length,count(*),count(DISTINCT headword) FROM entries GROUP BY length ORDER BY length")]
            single = next((row for row in distribution if row["codePoints"] == 1), {"entries": 0, "distinctHeadwords": 0})
            kinds = {kind: {"entries": entries, "distinctHeadwords": distinct}
                     for kind, entries, distinct in db.execute(
                         "SELECT kind,count(*),count(DISTINCT headword) FROM entries WHERE length=1 GROUP BY kind ORDER BY kind")}
            distinct = db.execute("SELECT count(DISTINCT headword) FROM entries").fetchone()[0]
    result = {
        "dictionaryId": manifest["dictionaryId"], "dataVersion": manifest["dataVersion"],
        "name": manifest["name"], "unicodeVersion": unicodedata.unidata_version,
        "basis": "按原始 headword 的 Unicode 码点数分类；1 为单字符，2 及以上为多字符词条（含短语、专名、缩写等）。"
                 "同词头的不同条目分别计数；去重词头按原文精确比较。别名、简繁变体、读音和释义不另加条目。"
                 "han 按 Unicode CJK unified/compatibility ideograph 名称及〇识别，不包含全部汉字相关符号。",
        "counts": {"entries": count, "singleCharacterEntries": single["entries"],
                   "multiCharacterEntries": count - single["entries"], "distinctHeadwords": distinct,
                   "distinctSingleCharacterHeadwords": single["distinctHeadwords"],
                   "distinctMultiCharacterHeadwords": distinct - single["distinctHeadwords"]},
        "singleCharacterKinds": kinds, "lengthDistribution": distribution,
    }
    sources.write_json(report_path, result)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description="逐行统计 JSONL 源词库的单字、多字词条和去重词头，输出汇总报告")
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        result = stats(args.source, args.report)
        print(json.dumps({key: result[key] for key in ("dictionaryId", "dataVersion", "counts", "singleCharacterKinds")},
                         ensure_ascii=False, indent=2))
        print(f"完整统计口径和长度分布：{args.report}")
        return 0
    except (ValueError, OSError, sqlite3.Error) as error:
        print(f"词库统计失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
