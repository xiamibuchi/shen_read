"""Offline CC-CEDICT v1 -> validated JSONL source directory and portable source ZIP."""

from __future__ import annotations

import argparse
import base64
import gzip
import hashlib
import json
import re
import sqlite3
import sys
import tempfile
import unicodedata
import zipfile
import zlib
from collections import Counter
from contextlib import closing
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources

CONVERTER_VERSION = 2
MERGE_POLICY = "cedict-exact-lexical-v1"
SOURCE_ID = "cc-cedict"
LICENSE_URL = "https://creativecommons.org/licenses/by-sa/4.0/"
LICENSE_FILE = Path(__file__).resolve().parents[1] / "tools/licenses/CC-BY-SA-4.0.txt"
TONE_MARKS = {1: "\u0304", 2: "\u0301", 3: "\u030c", 4: "\u0300"}
SYLLABLE = re.compile(r"([A-Za-züÜêÊ:]+)([0-9])")
REFERENCE = re.compile(r"([^\s/|,;:()\[\]{}]+)(?:\|([^\s/|,;:()\[\]{}]+))?\[([^\[\]]*[0-5][^\[\]]*)\]")


def stable_id(kind, *values):
    payload = json.dumps(["cedict-v1", kind, *values], ensure_ascii=False, separators=(",", ":"))
    # Stable 128-bit identifiers keep the basic dictionary payload compact.
    return kind + "." + hashlib.sha256(payload.encode("utf-8")).hexdigest()[:32]


def clean_text(value):
    return unicodedata.normalize("NFC", " ".join(value.split()))


def numeric_pinyin(value):
    value = clean_text(value).replace("u:", "ü").replace("U:", "Ü")
    value = SYLLABLE.sub(lambda m: m.group(1).replace("v", "ü").replace("V", "Ü") + m.group(2), value)
    return re.sub(r"([A-Za-züÜêÊ])0", r"\g<1>5", value)


def short_reading_id(pinyin):
    identity = json.dumps(["reading-id-v1", "pinyin", numeric_pinyin(pinyin), ""],
                          ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return "r_" + base64.b32encode(hashlib.sha256(identity).digest()).decode("ascii").lower()[:12]


def register_reading(db, pinyin):
    # The old key stays internal so existing sense IDs do not change.
    old_id, short_id = stable_id("reading", pinyin), short_reading_id(pinyin)
    db.execute("INSERT OR IGNORE INTO reading_ids VALUES (?,?,?)", (old_id, short_id, pinyin))
    if db.execute("SELECT id,numeric FROM reading_ids WHERE old_id=?", (old_id,)).fetchone() != (short_id, pinyin):
        raise ValueError("读音身份或短 ID 冲突，停止转换；须显式解决冲突后重建")
    return old_id


def marked_pinyin(value):
    """Tone placement: a/e first, then ou, otherwise the final vowel; 0/5 neutral."""
    value = numeric_pinyin(value)

    def mark(match):
        body, digit = match.groups()
        body = body.replace("v", "ü").replace("V", "Ü")
        tone = int(digit)
        if tone > 5:
            raise ValueError("拼音声调超出 0–5")
        if tone in (0, 5):
            return body
        lower = body.lower()
        if "a" in lower:
            index = lower.index("a")
        elif "e" in lower:
            index = lower.index("e")
        elif "ou" in lower:
            index = lower.index("o")
        else:
            indices = [i for i, char in enumerate(lower) if char in "iouüê"]
            if indices:
                index = indices[-1]
            elif lower in ("m", "n", "ng", "hm", "hng"):
                index = lower.index("m") if "m" in lower else lower.index("n")
            else:
                raise ValueError("无法确定拼音声调位置")
        return unicodedata.normalize("NFC", body[:index + 1] + TONE_MARKS[tone] + body[index + 1:])

    return SYLLABLE.sub(mark, value)


def make_manifest(data_version, version_name, source_hash):
    return {
        "format": pack.FORMAT, "formatVersion": pack.FORMAT_VERSION,
        "dictionaryId": "cc-cedict.zh-en", "name": "CC-CEDICT 汉英词库",
        "dataVersion": data_version, "versionName": version_name,
        "sourceLanguage": "zh", "targetLanguage": "en",
        "sources": [{"id": SOURCE_ID, "name": "CC-CEDICT / MDBG",
                     "url": sources.SOURCES[SOURCE_ID]["page"], "license": "CC-BY-SA-4.0",
                     "attribution": "CC-CEDICT contributors; published by MDBG. Referenced CEDICT: "
                         "Copyright (C) 1997, 1998 Paul Andrew Denisowski. "
                         f"Converted to Basic Dictionary JSONL (converter v{CONVERTER_VERSION}); source SHA-256 {source_hash}.",
                     "licenseFiles": ["licenses/CC-BY-SA-4.0.txt", "licenses/CC-CEDICT-NOTICE.txt"]}],
    }


def create_stage(db):
    db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-8192;
        PRAGMA temp_store=FILE;
        CREATE TABLE entries(id TEXT PRIMARY KEY,traditional TEXT,simplified TEXT) WITHOUT ROWID;
        CREATE TABLE readings(entry_id TEXT,id TEXT,numeric TEXT,marked TEXT,PRIMARY KEY(entry_id,id)) WITHOUT ROWID;
        CREATE TABLE senses(entry_id TEXT,id TEXT,reading_id TEXT,gloss TEXT,ordinal INTEGER,PRIMARY KEY(entry_id,id)) WITHOUT ROWID;
        CREATE TABLE lookup(word TEXT,entry_id TEXT,reading_id TEXT,PRIMARY KEY(word,entry_id,reading_id)) WITHOUT ROWID;
        CREATE TABLE refs(entry_id TEXT,sense_id TEXT,traditional TEXT,simplified TEXT,reading_id TEXT,
            PRIMARY KEY(entry_id,sense_id,traditional,simplified,reading_id)) WITHOUT ROWID;
        CREATE TABLE reading_ids(old_id TEXT PRIMARY KEY,id TEXT UNIQUE,numeric TEXT UNIQUE) WITHOUT ROWID;
        CREATE TABLE merge_history(member_id TEXT PRIMARY KEY,canonical_id TEXT,traditional TEXT,simplified TEXT) WITHOUT ROWID;
        CREATE INDEX history_by_canonical ON merge_history(canonical_id,member_id);
        CREATE TABLE entry_map(member_id TEXT PRIMARY KEY,canonical_id TEXT) WITHOUT ROWID;
        CREATE INDEX map_by_canonical ON entry_map(canonical_id,member_id);
        CREATE TABLE output_entries(id TEXT PRIMARY KEY,representative_id TEXT UNIQUE) WITHOUT ROWID;
        CREATE TABLE lexical(member_id TEXT PRIMARY KEY,signature TEXT,content BLOB) WITHOUT ROWID;
    """)


def stage_record(db, record, counts):
    if record["version2Reading"]:
        raise ValueError("暂不支持双括号 v2 拼音；请提供 CC-CEDICT v1 文件")
    traditional, simplified = (clean_text(record[key]) for key in ("traditional", "simplified"))
    pack.text(traditional, "traditional", 200)
    pack.text(simplified, "simplified", 200)
    pinyin = numeric_pinyin(record["pinyin"])
    marked = marked_pinyin(pinyin)
    pack.text(marked, "pinyin", 200)
    entry_id = stable_id("entry", traditional, simplified)
    reading_id = register_reading(db, pinyin)
    inserted = db.execute("INSERT OR IGNORE INTO entries VALUES (?,?,?)", (entry_id, traditional, simplified))
    if not inserted.rowcount and db.execute("SELECT traditional,simplified FROM entries WHERE id=?", (entry_id,)).fetchone() != (traditional, simplified):
        raise ValueError("词条稳定 ID 冲突，停止转换")
    inserted = db.execute("INSERT OR IGNORE INTO readings VALUES (?,?,?,?)", (entry_id, reading_id, pinyin, marked))
    if not inserted.rowcount and db.execute("SELECT numeric,marked FROM readings WHERE entry_id=? AND id=?", (entry_id, reading_id)).fetchone() != (pinyin, marked):
        raise ValueError("读音稳定 ID 冲突，停止转换")
    db.executemany("INSERT OR IGNORE INTO lookup VALUES (?,?,?)",
                   ((word, entry_id, reading_id) for word in {traditional, simplified}))
    if not record["glosses"] or any(not gloss.strip() for gloss in record["glosses"]):
        raise ValueError("存在空英文义项")
    for gloss in record["glosses"]:
        cleaned = clean_text(gloss)
        counts["glossesWhitespaceNormalized"] += cleaned != gloss
        pack.text(cleaned, "gloss")
        sense_id = stable_id("sense", reading_id, cleaned)
        cursor = db.execute("INSERT OR IGNORE INTO senses VALUES (?,?,?,?,?)",
                            (entry_id, sense_id, reading_id, cleaned, counts["inputSenses"]))
        if not cursor.rowcount and db.execute("SELECT reading_id,gloss FROM senses WHERE entry_id=? AND id=?", (entry_id, sense_id)).fetchone() != (reading_id, cleaned):
            raise ValueError("义项稳定 ID 冲突，停止转换")
        counts["duplicateSenses"] += cursor.rowcount == 0
        counts["inputSenses"] += 1
        for reference in REFERENCE.finditer(cleaned):
            target_trad, target_simp, target_pinyin = reference.groups()
            db.execute("INSERT OR IGNORE INTO refs VALUES (?,?,?,?,?)",
                       (entry_id, sense_id, target_trad, target_simp or "", register_reading(db, numeric_pinyin(target_pinyin))))
    counts["sourceRecords"] += 1


def validate_properties(properties):
    if properties.get("version") != "1" or properties.get("charset", "").upper() != "UTF-8" or properties.get("format") != "ts":
        raise ValueError("必须提供带 version=1、charset=UTF-8、format=ts 头部的 CC-CEDICT 文件")
    if properties.get("license") != LICENSE_URL:
        raise ValueError("源文件缺少明确的 CC BY-SA 4.0 许可声明")


def read_into_stage(db, path):
    counts, headers, properties = Counter(), [], {}
    with path.open("rb") as check:
        compressed = check.read(2) == b"\x1f\x8b" or path.suffix == ".gz"
    opener = gzip.open if compressed else open
    with opener(path, "rb") as stream:
        for number, raw in sources.bounded_lines(stream):
            try:
                if raw is None:
                    raise ValueError("源行超过 8 MiB")
                line = raw.decode("utf-8-sig" if number == 1 else "utf-8").strip()
                if not line:
                    counts["blankLines"] += 1
                    continue
                if line.startswith("#"):
                    if counts["sourceRecords"]:
                        raise ValueError("不接受词条之间夹入的头部声明")
                    if len(headers) >= 200 or len(raw) > 16384:
                        raise ValueError("源头部声明过大")
                    headers.append(line)
                    if line.startswith("#!") and "=" in line:
                        key, value = line[2:].strip().split("=", 1)
                        if key in properties:
                            raise ValueError("重复源头部属性")
                        properties[key] = value
                    continue
                if not counts["sourceRecords"]:
                    validate_properties(properties)
                stage_record(db, sources.parse_cedict(line), counts)
                if counts["sourceRecords"] % 20_000 == 0:
                    db.commit()
            except (ValueError, UnicodeError) as error:
                raise ValueError(f"源数据第 {number} 行：{error}") from error
    db.commit()
    validate_properties(properties)
    if "entries" in properties and int(properties["entries"]) != counts["sourceRecords"]:
        raise ValueError("源头部 entries 与实际记录数不符")
    if not counts["sourceRecords"]:
        raise ValueError("源词库为空")
    return counts, headers, properties


class MergeConflict(ValueError):
    def __init__(self, groups):
        super().__init__("历史合并成员含义已分化或存在多个主 ID，须由维护者调整合并记录后重建")
        self.report = {"policy": MERGE_POLICY, "conflicts": groups}


def load_merge_history(db, path):
    if path is None:
        return
    with Path(path).open("rb") as stream:
        for number, raw in sources.bounded_lines(stream, pack.MAX_LINE_BYTES):
            try:
                if raw is None or not raw.strip():
                    raise ValueError("合并记录为空行或超过 64 KiB")
                group = pack.load_json(raw.decode("utf-8"))
                pack.object_fields(group, ("canonicalEntryId", "members", "policy"))
                canonical = group["canonicalEntryId"]
                pack.token(canonical, "canonicalEntryId")
                pack.require(group["policy"] == MERGE_POLICY, "不支持的合并规则")
                pack.require(isinstance(group["members"], list) and len(group["members"]) >= 2, "合并组至少需要两个原成员")
                pack.require(not db.execute("SELECT 1 FROM merge_history WHERE canonical_id=?", (canonical,)).fetchone(), "主条目 ID 重复")
                members = set()
                for member in group["members"]:
                    pack.object_fields(member, ("entryId", "traditional", "simplified"))
                    for field in ("traditional", "simplified"):
                        pack.text(member[field], field, 200)
                        pack.require(clean_text(member[field]) == member[field], "合并词形未规范化")
                    pack.require(member["entryId"] == stable_id("entry", member["traditional"], member["simplified"]), "合并成员 ID 与原词头对不符")
                    pack.require(member["entryId"] not in members, "合并成员重复")
                    members.add(member["entryId"])
                    try:
                        db.execute("INSERT INTO merge_history VALUES (?,?,?,?)",
                                   (member["entryId"], canonical, member["traditional"], member["simplified"]))
                    except sqlite3.IntegrityError as error:
                        raise ValueError("成员同时出现在多个合并组") from error
                pack.require(canonical in members, "主 ID 必须对应一个已记录的原成员")
                pack.require(len({member["simplified"] for member in group["members"]}) == 1, "合并成员词头不一致")
            except (ValueError, TypeError, KeyError) as error:
                raise ValueError(f"合并记录第 {number} 行：{error}") from error
    db.commit()


def merge_entries(db, history_path, counts):
    load_merge_history(db, history_path)
    # Identity uses numbered pinyin, not just its potentially ambiguous display text.
    for entry_id, simplified in db.execute("SELECT id,simplified FROM entries ORDER BY id"):
        readings = list(db.execute("SELECT numeric,marked FROM readings WHERE entry_id=? ORDER BY numeric", (entry_id,)))
        senses = list(db.execute("SELECT r.numeric,s.gloss FROM senses s JOIN readings r "
                                 "ON r.entry_id=s.entry_id AND r.id=s.reading_id WHERE s.entry_id=? "
                                 "ORDER BY r.numeric,s.gloss", (entry_id,)))
        content = pack.json_bytes([simplified, readings, senses])
        db.execute("INSERT INTO lexical VALUES (?,?,?)", (entry_id, hashlib.sha256(content).hexdigest(), content))
    db.execute("CREATE INDEX lexical_by_signature ON lexical(signature,member_id)")
    conflicts = [{"canonicalEntryId": canonical, "reason": "member-content-diverged"}
                 for canonical, in db.execute("SELECT h.canonical_id FROM merge_history h JOIN lexical l ON l.member_id=h.member_id "
                                               "GROUP BY h.canonical_id HAVING count(DISTINCT l.content)>1 ORDER BY h.canonical_id")]
    if conflicts:
        raise MergeConflict(conflicts)
    db.execute("INSERT INTO entry_map SELECT e.id,coalesce(h.canonical_id,e.id) FROM entries e "
               "LEFT JOIN merge_history h ON h.member_id=e.id")
    counts["entriesBeforeMerge"] = db.execute("SELECT count(*) FROM entries").fetchone()[0]
    counts["mergedGroups"] = counts["mergedEntries"] = 0
    for signature, in db.execute("SELECT signature FROM lexical GROUP BY signature HAVING count(*)>1 ORDER BY signature"):
        rows = db.execute("SELECT e.id,e.traditional,e.simplified,l.content,h.canonical_id FROM lexical l "
                          "JOIN entries e ON e.id=l.member_id LEFT JOIN merge_history h ON h.member_id=e.id "
                          "WHERE l.signature=? ORDER BY e.id", (signature,)).fetchall()
        if any(row[3] != rows[0][3] for row in rows):
            raise ValueError("合并候选内容摘要冲突，停止转换")
        previous = {row[4] for row in rows if row[4] is not None}
        if len(previous) > 1:
            raise MergeConflict([{"canonicalEntryIds": sorted(previous), "reason": "multiple-canonical-groups"}])
        canonical = next(iter(previous)) if previous else rows[0][0]
        for member, traditional, simplified, _, _ in rows:
            db.execute("INSERT OR IGNORE INTO merge_history VALUES (?,?,?,?)", (member, canonical, traditional, simplified))
            db.execute("UPDATE entry_map SET canonical_id=? WHERE member_id=?", (canonical, member))
        counts["mergedGroups"] += 1
        counts["mergedEntries"] += len(rows) - 1
    # A historical canonical ID survives even when its original form disappears.
    db.execute("INSERT INTO output_entries SELECT canonical_id,coalesce(min(CASE WHEN member_id=canonical_id "
               "THEN member_id END),min(member_id)) FROM entry_map GROUP BY canonical_id")
    counts["mergeHistoryGroups"] = db.execute("SELECT count(DISTINCT canonical_id) FROM merge_history").fetchone()[0]
    db.commit()


def write_merge_history(db, path):
    with path.open("wb") as stream:
        for canonical, in db.execute("SELECT DISTINCT canonical_id FROM merge_history ORDER BY canonical_id"):
            members = [{"entryId": member, "traditional": traditional, "simplified": simplified}
                       for member, traditional, simplified in db.execute(
                           "SELECT member_id,traditional,simplified FROM merge_history WHERE canonical_id=? ORDER BY member_id", (canonical,))]
            data = pack.json_bytes({"canonicalEntryId": canonical, "members": members, "policy": MERGE_POLICY})
            if len(data) > pack.MAX_LINE_BYTES:
                raise ValueError("合并记录超过 JSONL 单行 64 KiB 上限")
            stream.write(data)


def entry_from_stage(db, entry_id, representative_id, traditional, simplified):
    readings = [{"id": key, "scheme": "pinyin", "text": marked}
                for key, marked in db.execute("SELECT i.id,r.marked FROM readings r JOIN reading_ids i ON i.old_id=r.id "
                                              "WHERE r.entry_id=? ORDER BY r.numeric,r.id", (representative_id,))]
    senses = [{"id": key, "readingIds": [reading_id], "gloss": gloss}
              for key, reading_id, gloss in db.execute("SELECT s.id,i.id,s.gloss FROM senses s JOIN reading_ids i ON i.old_id=s.reading_id "
                                                       "WHERE s.entry_id=? ORDER BY s.ordinal,s.id", (representative_id,))]
    forms = db.execute("SELECT e.traditional,e.simplified FROM entries e JOIN entry_map m ON m.member_id=e.id "
                       "WHERE m.canonical_id=? ORDER BY e.id", (entry_id,)).fetchall()
    aliases = [traditional] if traditional != simplified else []
    aliases += sorted({form[0] for form in forms} - {simplified, *aliases})
    entry = {"id": entry_id, "headword": simplified, "aliases": aliases,
             "readings": readings, "senses": senses, "sourceRefs": [SOURCE_ID]}
    single_forms = sorted({trad for trad, simp in forms if len(trad) == len(simp) == 1})
    if single_forms:
        preferred = traditional if traditional in single_forms else single_forms[0]
        entry["character"] = {"simplified": [simplified],
                              "traditional": [preferred, *sorted(set(single_forms) - {preferred})]}
    pack.validate_entry(entry, {SOURCE_ID})
    return entry


def write_entries(db, directory, shard_size):
    directory.mkdir()
    stream, count, shards = None, 0, []
    try:
        for row in db.execute("SELECT o.id,e.id,e.traditional,e.simplified FROM output_entries o "
                              "JOIN entries e ON e.id=o.representative_id ORDER BY o.id"):
            entry = entry_from_stage(db, *row)
            data = pack.json_bytes(entry)
            if len(data) > pack.MAX_LINE_BYTES:
                raise ValueError("合并后的条目超过 JSONL 单行 64 KiB 上限")
            if count % shard_size == 0:
                if stream:
                    stream.close()
                name = f"part-{len(shards) + 1:04}.jsonl"
                shards.append(name)
                stream = (directory / name).open("wb")
            stream.write(data)
            count += 1
            if count > pack.MAX_ENTRIES:
                raise ValueError("词库超过 50 万条格式上限")
    finally:
        if stream:
            stream.close()
    return count, shards


def write_references(db, path):
    counts, unresolved = Counter(), []
    with path.open("wb") as stream:
        for entry_id, sense_id, traditional, simplified, reading_id, short_id in db.execute(
                "SELECT DISTINCT m.canonical_id,r.sense_id,r.traditional,r.simplified,r.reading_id,i.id "
                "FROM refs r JOIN entry_map m ON m.member_id=r.entry_id JOIN reading_ids i ON i.old_id=r.reading_id "
                "ORDER BY m.canonical_id,r.sense_id,r.traditional,r.simplified,r.reading_id"):
            rows = db.execute("SELECT DISTINCT m.canonical_id FROM lookup AS k JOIN entries AS e ON e.id=k.entry_id "
                              "JOIN entry_map m ON m.member_id=e.id WHERE k.word=? AND k.reading_id=? "
                              "AND (?='' OR e.traditional=? AND e.simplified=?) ORDER BY m.canonical_id",
                              (simplified or traditional, reading_id, simplified, traditional, simplified)).fetchall()
            targets = [row[0] for row in rows]
            counts["mentions"] += 1
            counts["resolved" if targets else "unresolved"] += 1
            counts["ambiguous"] += len(targets) > 1
            counts["selfReferences"] += entry_id in targets
            value = {"entryId": entry_id, "senseId": sense_id, "traditional": traditional,
                     "simplified": simplified or None, "targetReadingId": short_id, "targetEntryIds": targets}
            stream.write(pack.json_bytes(value))
            if not targets and len(unresolved) < 5:
                unresolved.append({"traditional": traditional, "simplified": simplified})
    return {"counts": counts, "unresolvedPreview": unresolved}


def source_archive(folder, path):
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for source in sorted(p for p in folder.rglob("*") if p.is_file()):
            info = zipfile.ZipInfo(source.relative_to(folder).as_posix(), date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o100644 << 16
            with source.open("rb") as stream, archive.open(info, "w") as output:
                while chunk := stream.read(sources.CHUNK_BYTES):
                    output.write(chunk)


def convert(path, output, data_version, version_name=None, shard_size=10000, *, merge_map=None, bootstrap_merges=False):
    path, output = Path(path).resolve(), Path(output).resolve()
    archive_path = output.with_name(output.name + ".source.zip")
    pack.integer(data_version, "dataVersion")
    if not 1 <= shard_size <= 50000:
        raise ValueError("分片条数须为 1–50000")
    if output.exists() or archive_path.exists():
        raise ValueError("目标目录或源数据包已存在，请为新版使用新的输出名称")
    if (merge_map is None) == (not bootstrap_merges):
        raise ValueError("首次构建须显式指定 --bootstrap-merges；后续更新须指定 --merge-map 保留主条目 ID")
    if path.is_relative_to(output) or output.is_relative_to(path):
        raise ValueError("输入输出路径重叠")
    source_hash = sources.sha256_file(path)
    download = None
    sidecar = path.with_suffix(path.suffix + ".meta.json")
    if sidecar.exists():
        download = json.loads(sidecar.read_text(encoding="utf-8"))
        if (not isinstance(download, dict) or download.get("source") != SOURCE_ID or download.get("sha256") != source_hash
                or download.get("bytes") != path.stat().st_size):
            raise ValueError("输入源文件与下载凭据不符")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="convert-cedict-", dir=output.parent) as temp:
        temp = Path(temp)
        folder = temp / "source"
        folder.mkdir()
        with closing(sqlite3.connect(temp / "stage.sqlite")) as db:
            create_stage(db)
            counts, headers, properties = read_into_stage(db, path)
            if sources.sha256_file(path) != source_hash:
                raise ValueError("转换期间源文件发生变化，拒绝发布")
            try:
                merge_entries(db, merge_map, counts)
            except MergeConflict as error:
                report_path = output.with_name(output.name + ".merge-conflicts.json")
                sources.write_json(report_path, error.report)
                raise ValueError(f"{error}；审查报告：{report_path}") from error
            manifest = make_manifest(data_version, version_name or properties.get("date", f"data-{data_version}"), source_hash)
            pack.validate_manifest(manifest)
            count, shards = write_entries(db, folder / "entries", shard_size)
            counts["entries"] = count
            for field in ("readings", "senses"):
                counts[field] = db.execute(f"SELECT count(*) FROM {field} r JOIN output_entries o ON o.representative_id=r.entry_id").fetchone()[0]
            (folder / "provenance").mkdir()
            write_merge_history(db, folder / "provenance/entry-merges.jsonl")
            references = write_references(db, folder / "provenance/references.jsonl")
        (folder / "licenses").mkdir()
        license_data = LICENSE_FILE.read_bytes()
        if not license_data or len(license_data) > 1024 * 1024:
            raise ValueError("缺少有效许可文件")
        (folder / "licenses/CC-BY-SA-4.0.txt").write_bytes(license_data)
        notice = ("CC-CEDICT source notice (preserved):\n" + "\n".join(headers) + "\n\n"
                  + manifest["sources"][0]["attribution"] + "\n"
                  + "Changes: grouped identical traditional/simplified headwords; converted numbered pinyin to tone marks; "
                  "normalized whitespace; deduplicated identical reading/gloss pairs; merged exact lexical duplicates "
                  "while retaining variant forms; generated short reading IDs, stable sense IDs and indexes.\n"
                  + "Original meanings, variant references and classifier/proper-name notices are retained.\n"
                  + "This adapted dictionary data is distributed under CC BY-SA 4.0: " + LICENSE_URL + "\n")
        (folder / "licenses/CC-CEDICT-NOTICE.txt").write_text(notice, encoding="utf-8")
        sources.write_json(folder / "manifest.json", manifest)
        portable_download = ({key: value for key, value in download.items() if key in (
            "source", "url", "resolvedUrl", "sourcePage", "licensePage", "lastModified", "etag", "bytes", "sha256")}
            if download else None)
        provenance = {"converter": "convert_cedict", "converterVersion": CONVERTER_VERSION,
                      "source": {"sha256": source_hash, "bytes": path.stat().st_size, "properties": properties,
                                 "download": portable_download},
                      "counts": counts, "references": references, "shards": shards,
                      "mergePolicy": MERGE_POLICY,
                      "mergeMapSha256": sources.sha256_file(folder / "provenance/entry-merges.jsonl"),
                      "idScheme": "Entry and sense: first 128 bits of SHA-256 of compact UTF-8 JSON [cedict-v1,kind,...identity]; "
                          "entry=(traditional,simplified), canonical entry choices persist in entry-merges.jsonl; "
                          "sense=(legacy internal reading ID,normalized gloss).",
                      "readingIdScheme": "reading-id-v1: r_ plus first 12 lowercase RFC4648 Base32 characters of SHA-256 of compact "
                          "UTF-8 JSON [reading-id-v1,pinyin,normalized numbered pinyin,empty region]; collisions stop the build."}
        sources.write_json(folder / "provenance/source.json", provenance)
        files = {p.relative_to(folder).as_posix(): {"bytes": p.stat().st_size, "sha256": sources.sha256_file(p)}
                 for p in sorted(folder.rglob("*")) if p.is_file()}
        sources.write_json(folder / "checksums.json", {"algorithm": "sha256", "files": files})
        staged_archive = temp / "source.zip"
        source_archive(folder, staged_archive)
        staged_archive.replace(archive_path)
        try:
            folder.rename(output)
        except OSError:
            archive_path.unlink()
            raise
    return {"output": str(output), "archive": str(archive_path), "archiveBytes": archive_path.stat().st_size,
            "counts": dict(counts), "references": references}


def main(argv=None):
    parser = argparse.ArgumentParser(description="将 CC-CEDICT v1 流式转换为 Basic Dictionary JSONL 源词库包")
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--data-version", type=int, required=True)
    parser.add_argument("--version-name")
    parser.add_argument("--shard-size", type=int, default=10000)
    history = parser.add_mutually_exclusive_group(required=True)
    history.add_argument("--merge-map", type=Path, help="前一版源包或维护目录中的 entry-merges.jsonl")
    history.add_argument("--bootstrap-merges", action="store_true", help="仅首次构建使用；重新选择主 ID，不能用于后续更新")
    args = parser.parse_args(argv)
    try:
        result = convert(args.input, args.output, args.data_version, args.version_name, args.shard_size,
                         merge_map=args.merge_map, bootstrap_merges=args.bootstrap_merges)
        counts = result["counts"]
        print(f"已转换：源记录 {counts['sourceRecords']}，词条 {counts['entries']}，读音 {counts['readings']}，义项 {counts['senses']}")
        print(f"重复合并：{counts['mergedGroups']} 组，减少 {counts['mergedEntries']} 条；固定主 ID 记录保存在 provenance/entry-merges.jsonl")
        print(f"JSONL 目录：{result['output']}\n源词库包：{result['archive']}（{result['archiveBytes']} 字节）")
        print(f"参见目标：已解析 {result['references']['counts'].get('resolved', 0)}，未匹配 {result['references']['counts'].get('unresolved', 0)}；完整报告保存在 provenance/")
        return 0
    except (ValueError, OSError, EOFError, sqlite3.Error, zlib.error) as error:
        print(f"CC-CEDICT 转换失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
