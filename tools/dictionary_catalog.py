"""Join independent common-word targets to dictionary coverage, retaining missing targets."""

import argparse
import json
import shutil
import sqlite3
import sys
import tempfile
import unicodedata
from collections import Counter
from contextlib import closing
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
from dictionary_stats import single_character_kind

KINDS = {"characters": "common-character", "words": "common-word"}


def key(value):
    return unicodedata.normalize("NFC", value.strip(pack.TRIM_CHARS))


def records(path):
    with path.open("rb") as stream:
        for number, raw in sources.bounded_lines(stream, pack.MAX_LINE_BYTES):
            try:
                pack.require(raw is not None and bool(raw.strip()), "JSONL 行超长或为空")
                yield number, pack.load_json(raw.decode("utf-8"))
            except (ValueError, TypeError, KeyError) as error:
                raise ValueError(f"{path.name}:{number}: {error}") from error


def reference_manifest(path):
    path = Path(path).resolve()
    value = pack.load_json(path.read_text(encoding="utf-8"))
    pack.require(isinstance(value, dict), "标准清单必须是对象")
    pack.require(value.get("format") == "dictionary-common-reference" and value.get("formatVersion") == 1, "不支持的标准名单格式")
    pack.require(isinstance(value.get("sources"), list), "缺少标准来源")
    seen, source_ids = set(), set()
    for source in value["sources"]:
        pack.require(isinstance(source, dict), "标准来源必须是对象")
        kind = source.get("kind")
        pack.require(isinstance(kind, str) and kind in KINDS and kind not in seen, "字表和词表须分别声明且每种只选一个版本")
        seen.add(kind)
        for field in ("id", "name", "version", "sourceUrl"):
            pack.text(source.get(field), field)
        pack.token(source["id"], "source.id")
        pack.require(source["id"] not in source_ids, "标准来源 ID 重复")
        source_ids.add(source["id"])
        pack.require(source.get("status") in ("ready", "pending"), "标准名单状态须为 ready 或 pending")
        pack.integer(source.get("expectedRecords"), "expectedRecords")
        if source["status"] == "ready":
            relative = source.get("dataFile")
            pack.text(relative, "dataFile")
            data = (path.parent / relative).resolve()
            pack.require(not Path(relative).is_absolute() and data.is_relative_to(path.parent) and data != path, "标准数据文件须位于清单目录内")
            pack.require(data.is_file(), f"标准数据文件不存在：{relative}")
            pack.require(source.get("sha256") == sources.sha256_file(data), "标准数据散列与声明不符")
            if "licenseFiles" in source:
                pack.require(isinstance(source["licenseFiles"], list) and source["licenseFiles"], "标准来源许可文件须为非空列表")
                for name in source["licenseFiles"]:
                    pack.text(name, "licenseFiles")
                    license_path = (path.parent / name).resolve()
                    pack.require(not Path(name).is_absolute() and license_path.is_relative_to(path.parent) and license_path.is_file()
                                 and license_path != path, "标准来源许可文件不存在或路径越界")
    pack.require(seen == set(KINDS), "必须同时声明常用字表和常用词表；未取得数据的名单标记 pending")
    return path, value


def load_targets(db, path, manifest):
    ready, details = set(), []
    for source in manifest["sources"]:
        info = {field: source[field] for field in ("id", "name", "version", "kind", "status", "sourceUrl", "expectedRecords")}
        info.update({field: source[field] for field in ("authorityUrl", "sourceVersion", "property", "sourceSnapshotSha256",
            "sourceGitBlobSha", "isbn", "license", "licenseFiles", "dataQuality", "redistributionStatus") if field in source})
        details.append(info)
        if source["status"] != "ready":
            continue
        ready.add(source["kind"])
        count, selected, levels = 0, 0, Counter()
        data = path.parent / source["dataFile"]
        for number, row in records(data):
            character = source["kind"] == "characters"
            pack.object_fields(row, ("headword", "level") if character else ("headword",), () if character else ("rank",))
            word = row["headword"]
            pack.text(word, "headword", 200)
            pack.require(word == word.strip(pack.TRIM_CHARS), "标准词头不能带首尾空白")
            count += 1
            ref = {"sourceId": source["id"], "version": source["version"], "record": number}
            if character:
                pack.require(len(word) == 1 and single_character_kind(word) == "han"
                             and type(row["level"]) is int and row["level"] in (1, 2, 3), "规范字必须为单码点汉字，级别为 1/2/3")
                levels[str(row["level"])] += 1
                ref["level"] = row["level"]
                if row["level"] == 3:
                    continue
            else:
                if "rank" in row:
                    pack.integer(row["rank"], "rank")
                    ref["rank"] = row["rank"]
                if len(word) < 2:
                    continue
            kind = KINDS[source["kind"]]
            inserted = db.execute("INSERT OR IGNORE INTO targets VALUES (?,?,?)", (kind, word, key(word)))
            pack.require(not character or inserted.rowcount == 1, "字表存在重复汉字，不能算作完整标准名单")
            db.execute("INSERT INTO target_refs VALUES (?,?,?)", (kind, word, pack.json_bytes(ref)))
            selected += 1
        pack.require(count == source["expectedRecords"], f"{source['name']} 记录数不符，不能把不完整名单当作完整标准")
        if "expectedSelected" in source:
            pack.require(selected == source["expectedSelected"], "筛选后的标准记录数不符")
        if "expectedLevels" in source:
            pack.require(dict(levels) == source["expectedLevels"], "各级字数与标准声明不符")
        pack.require(sources.sha256_file(data) == source["sha256"], "读取期间标准名单发生变化")
        info.update(records=count, selectedRecords=selected, sha256=source["sha256"])
    return ready, details


def build(folder, references, output, *, allow_unclassified=False):
    folder, output = Path(folder).resolve(), Path(output).resolve()
    references, standard = reference_manifest(references)
    pack.require(not output.exists(), "输出目录已存在，请使用新的分类结果目录")
    pack.require(not any(output.is_relative_to(root) or root.is_relative_to(output) for root in (folder, references.parent)),
                 "分类输出不能与词库或标准名单目录重叠")
    manifest = pack.load_json((folder / "manifest.json").read_text(encoding="utf-8"))
    source_ids = pack.validate_manifest(manifest)
    files = sorted((folder / "entries").glob("*.jsonl"))
    pack.require(files, "缺少 entries/*.jsonl")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="dictionary-catalog-", dir=output.parent) as temp:
        temp = Path(temp)
        staged = temp / "catalog"
        staged.mkdir()
        for source in standard["sources"]:
            if source["status"] != "ready":
                continue
            for name in source.get("licenseFiles", []):
                target = staged / name
                source_path = references.parent / name
                pack.require(not target.exists() or sources.sha256_file(target) == sources.sha256_file(source_path), "不同标准来源的许可文件重名且内容不同")
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source_path, target)
        with closing(sqlite3.connect(temp / "catalog.sqlite")) as db:
            db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-8192;
                CREATE TABLE targets(kind TEXT,word TEXT,key TEXT,PRIMARY KEY(kind,word)) WITHOUT ROWID;
                CREATE INDEX target_keys ON targets(kind,key);
                CREATE TABLE target_refs(kind TEXT,word TEXT,value BLOB);
                CREATE INDEX refs_by_word ON target_refs(kind,word);
                CREATE TABLE matches(kind TEXT,word TEXT,entry_id TEXT,PRIMARY KEY(kind,word,entry_id)) WITHOUT ROWID;
                CREATE TABLE entries(id TEXT PRIMARY KEY,word TEXT,category TEXT) WITHOUT ROWID;
            """)
            ready, standard_info = load_targets(db, references, standard)
            pack.require(ready or allow_unclassified, "标准名单均未就绪，不能生成正式目标清单；请先导入已核对的完整名单")
            counts = Counter({name: 0 for name in ("entries", "common-character", "common-word", "extension", "unclassified",
                                                  "targets", "matchedTargets", "missingTargets")})
            for path in files:
                pack.require(path.resolve().is_relative_to(folder), "条目文件位于源目录之外")
                for _, entry in records(path):
                    pack.validate_entry(entry, source_ids)
                    word = entry["headword"]
                    kind = "characters" if len(word) == 1 else "words"
                    category = KINDS[kind]
                    forms = {word, *entry["aliases"]}
                    for field in ("simplified", "traditional"):
                        forms.update(entry.get("character", {}).get(field, []))
                    matched = False
                    for form in forms:
                        if (len(form) == 1) != (kind == "characters"):
                            continue
                        for target, in db.execute("SELECT word FROM targets WHERE kind=? AND key=?", (category, key(form))):
                            db.execute("INSERT OR IGNORE INTO matches VALUES (?,?,?)", (category, target, entry["id"]))
                            matched = True
                    classification = category if matched else ("extension" if kind in ready else "unclassified")
                    try:
                        db.execute("INSERT INTO entries VALUES (?,?,?)", (entry["id"], word, classification))
                    except sqlite3.IntegrityError as error:
                        raise ValueError("词条 ID 重复，停止分类") from error
                    counts[classification] += 1
                    counts["entries"] += 1
                    pack.require(counts["entries"] <= pack.MAX_ENTRIES, "词条数超过格式上限")
                    if counts["entries"] % 20000 == 0:
                        db.commit()
            pack.require(counts["entries"] > 0, "词库为空")
            db.commit()
            with (staged / "targets.jsonl").open("wb") as catalog, (staged / "missing.jsonl").open("wb") as missing:
                for kind, word in db.execute("SELECT kind,word FROM targets ORDER BY kind,word"):
                    ids = [row[0] for row in db.execute("SELECT entry_id FROM matches WHERE kind=? AND word=? ORDER BY entry_id", (kind, word))]
                    refs = [pack.load_json(row[0].decode("utf-8")) for row in db.execute(
                        "SELECT value FROM target_refs WHERE kind=? AND word=? ORDER BY value", (kind, word))]
                    status = "matched" if ids else "missing"
                    data = pack.json_bytes({"headword": word, "category": kind, "standardRefs": refs,
                                            "coverage": {"status": status, "entryIds": ids}})
                    catalog.write(data)
                    if not ids:
                        missing.write(data)
                    counts["targets"] += 1
                    counts["matchedTargets" if ids else "missingTargets"] += 1
            with (staged / "entries.jsonl").open("wb") as stream:
                for entry_id, word, category in db.execute("SELECT id,word,category FROM entries ORDER BY id"):
                    stream.write(pack.json_bytes({"entryId": entry_id, "headword": word, "category": category}))
        summary = {"format": "dictionary-common-catalog", "formatVersion": 1,
                   "status": "complete" if ready == set(KINDS) else "incomplete-references",
                   "dictionaryId": manifest["dictionaryId"], "dataVersion": manifest["dataVersion"],
                   "standards": standard_info, "counts": dict(counts),
                   "note": "标准目标独立保存；missing 仅表示当前词库未匹配，不生成空释义。matched 不代表资料完整。"
                           "按词头、显式别名和实际简繁形式匹配；仅 NFC 与首尾空白规范化。名单未就绪时标记 unclassified，不推断为扩展。"}
        sources.write_json(staged / "summary.json", summary)
        staged.rename(output)
    return summary


def main(argv=None):
    parser = argparse.ArgumentParser(description="以标准名单为主保留全部常用字词，关联词库并导出缺项与分类")
    parser.add_argument("--references", type=Path, required=True)
    parser.add_argument("--check-references", action="store_true")
    parser.add_argument("--source", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--allow-unclassified", action="store_true", help="允许名单全部 pending 时仅生成待分类标记；不声称已有正式目标名单")
    args = parser.parse_args(argv)
    try:
        if args.check_references:
            _, value = reference_manifest(args.references)
            result = {"sources": [{field: source[field] for field in ("id", "name", "version", "status", "expectedRecords")}
                                  for source in value["sources"]]}
        else:
            pack.require(args.source is not None and args.output is not None, "构建时必须指定 --source 和 --output")
            result = build(args.source, args.references, args.output, allow_unclassified=args.allow_unclassified)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except (ValueError, OSError, sqlite3.Error) as error:
        print(f"常用字词分类失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
