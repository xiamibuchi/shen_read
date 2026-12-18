"""Stream Kaikki's Chinese-edition Wiktextract JSONL into a portable zh-zh dictionary.

Only the current row and one headword's normalized content live in memory. SQLite
stages the corpus, redirects, provenance, and optional baseline coverage comparison.
"""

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
from urllib.parse import quote

import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources
from dictionary_stats import single_character_kind

SOURCE_ID = "zhwiktionary"
DEFAULT_REFERENCES = Path(__file__).resolve().parents[1] / "dictionaries/maintenance/common-references/manifest.json"
LICENSE_FILE = Path(__file__).resolve().parents[1] / "tools/licenses/CC-BY-SA-4.0.txt"
TAG_FORMS = {"Simplified-Chinese": "simplified", "Traditional-Chinese": "traditional"}
# Other Mandarin varieties must not be presented as Standard Mandarin readings.
DIALECTS = {"Sichuanese", "Chengdu", "Jianghuai", "Jilu", "Jiaoliao", "Zhongyuan", "Northeastern"}
RENDERED_REDIRECT = re.compile(r"__NOTITLECONVERT__\s*關於「([^」]+)」的發音和釋義，請見「([^」]+)」。\s*（此字是「([^」]+)」的([^。]+)。）")


def identifier(kind, *identity, short=False):
    raw = pack.json_bytes(["zhwiktionary-id-v1", kind, *identity])
    digest = hashlib.sha256(raw).digest()
    return ("r_" + base64.b32encode(digest).decode("ascii").lower()[:12] if short
            else kind + "." + digest.hex()[:32])


def clean(value):
    return unicodedata.normalize("NFC", " ".join(value.split()))


def page_url(title):
    return "https://zh.wiktionary.org/wiki/" + quote(title.replace(" ", "_"), safe="")


def readings_from(items, counts):
    result = {}
    for sound in sources.objects(items):
        tags = set(sources.strings(sound.get("tags")))
        if not {"Mandarin", "Pinyin"} <= tags:
            continue
        if DIALECTS.intersection(tags) and "Standard-Chinese" not in tags:
            counts["dialectReadingsOmitted"] += 1
            continue
        value = sound.get("zh_pron")
        if not isinstance(value, str) or not value.strip():
            continue
        text = clean(value)
        # raw_tags often contain long pronunciation/usage notes, not regions.
        # Preserve them in record provenance instead of stuffing them into region.
        region = "；".join(sorted(tags.intersection({"Taiwan", "Beijing", "Mainland-China"})))
        pack.text(text, "pinyin", 200)
        if region:
            pack.text(region, "pinyin.region", 50)
        reading = {"scheme": "pinyin", "text": text}
        if region:
            reading["region"] = region
        reading["id"] = identifier("reading", "pinyin", text, region, short=True)
        pack.require(reading["id"] not in result or result[reading["id"]] == reading, "读音短 ID 冲突，须解决后再构建")
        result[reading["id"]] = reading
    # The extractor frequently emits both 'zhōng (zhong¹)' and 'zhōng'.
    # Drop the annotated copy only when that exact unannotated reading exists.
    plain = {(r["text"], r.get("region", "")) for r in result.values()}
    for rid, reading in list(result.items()):
        match = re.fullmatch(r"(.+?)\s+\([A-Za-züÜêÊ¹²³⁴⁵⁰0-5 ,/]+\)", reading["text"])
        if match and (match[1], reading.get("region", "")) in plain:
            del result[rid]
            counts["redundantAnnotatedReadings"] += 1
    return result


def gloss_text(sense):
    # Wiktextract glosses encode the parent chain of a definition, not synonyms.
    # Keep the whole chain, once each, in source order.
    chain = list(dict.fromkeys(clean(g) for g in sources.strings(sense.get("glosses"))))
    if not chain:
        return None
    gloss = "；".join(chain).replace("__NOTITLECONVERT__", "").strip()
    if not gloss:
        return None
    # Keep lexical qualifiers (archaic, dialectal, domain, etc.) in this basic schema.
    labels = list(dict.fromkeys([*sources.strings(sense.get("raw_tags")),
        *[tag for tag in sources.strings(sense.get("tags")) if tag != "no-gloss"],
        *sources.strings(sense.get("topics"))]))
    if labels:
        gloss = "（" + "；".join(clean(label) for label in labels) + "）" + gloss
    # Preserve unknown markup literally, and report it rather than guessing at it.
    pack.text(gloss, "gloss")
    return gloss


def rendered_redirects(word, sense):
    # Older templates survive Wiktextract as rendered text rather than redirects.
    # Recognize the complete, explicit forwarding template, never a general 'see'.
    raw = " ".join(sources.strings(sense.get("glosses")))
    matches = list(RENDERED_REDIRECT.finditer(raw))
    if not matches or RENDERED_REDIRECT.sub("", raw).strip() or any(m[1] != word for m in matches):
        return []
    return [{"target": m[3], "relation": m[4]} for m in matches]


def selected(row):
    code, word = row.get("lang_code"), row.get("word")
    if code == "zh":
        return True
    if code == "cmn":
        # Romanization pages are search aids, not Chinese headwords/definitions.
        return isinstance(word, str) and any(single_character_kind(c) == "han" for c in word)
    return (code == "mul" and isinstance(word, str) and len(word) == 1
            and single_character_kind(word) == "han")


def schema(db):
    db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF;
        PRAGMA cache_size=-8192; PRAGMA temp_store=FILE;
        CREATE TABLE words(id TEXT PRIMARY KEY,word TEXT UNIQUE) WITHOUT ROWID;
        CREATE TABLE readings(word_id TEXT,id TEXT,value BLOB,PRIMARY KEY(word_id,id)) WITHOUT ROWID;
        CREATE TABLE reading_ids(id TEXT PRIMARY KEY,value BLOB) WITHOUT ROWID;
        CREATE TABLE senses(word_id TEXT,id TEXT,value BLOB,ordinal INTEGER,PRIMARY KEY(word_id,id)) WITHOUT ROWID;
        CREATE TABLE definitions(word_id TEXT PRIMARY KEY) WITHOUT ROWID;
        CREATE TABLE forms(word_id TEXT,kind TEXT,form TEXT,PRIMARY KEY(word_id,kind,form)) WITHOUT ROWID;
        CREATE TABLE strokes(word_id TEXT,value INTEGER,PRIMARY KEY(word_id,value)) WITHOUT ROWID;
        CREATE TABLE redirects(word TEXT,target TEXT,PRIMARY KEY(word,target)) WITHOUT ROWID;
        CREATE TABLE aliases(word_id TEXT,form TEXT,PRIMARY KEY(word_id,form)) WITHOUT ROWID;
        CREATE TABLE traces(line INTEGER PRIMARY KEY,value BLOB);
        CREATE TABLE pages(entry_id TEXT,title TEXT,PRIMARY KEY(entry_id,title)) WITHOUT ROWID;
        CREATE TABLE emitted(id TEXT PRIMARY KEY,word TEXT,has_gloss INTEGER) WITHOUT ROWID;
        CREATE TABLE current_keys(key TEXT,id TEXT,has_gloss INTEGER,has_definition INTEGER,PRIMARY KEY(key,id)) WITHOUT ROWID;
        CREATE TABLE baseline_keys(key TEXT PRIMARY KEY,has_gloss INTEGER) WITHOUT ROWID;
        CREATE TABLE baseline_readings(key TEXT,id TEXT,value BLOB,source_refs BLOB,PRIMARY KEY(key,id)) WITHOUT ROWID;
    """)


def add_readings(db, entry_id, readings):
    for rid, reading in readings.items():
        value = pack.json_bytes(reading)
        db.execute("INSERT OR IGNORE INTO reading_ids VALUES (?,?)", (rid, value))
        pack.require(db.execute("SELECT value FROM reading_ids WHERE id=?", (rid,)).fetchone()[0] == value,
                     "读音短 ID 冲突，须解决后再构建")
        db.execute("INSERT OR IGNORE INTO readings VALUES (?,?,?)", (entry_id, rid, value))


def stage_record(db, row, number, raw, counts):
    if not selected(row):
        counts["otherLanguageOrRomanizationRecords"] += 1
        return
    counts["selectedRecords"] += 1
    word = row.get("word")
    pack.text(word, "word", 200)
    pack.require(word == word.strip(pack.TRIM_CHARS), "源词头含首尾空白")
    # Do not NFC-normalize headwords: compatibility ideographs can be distinct titles.
    entry_id = identifier("entry", word)
    db.execute("INSERT OR IGNORE INTO words VALUES (?,?)", (entry_id, word))
    pack.require(db.execute("SELECT word FROM words WHERE id=?", (entry_id,)).fetchone()[0] == word, "词条 ID 冲突")
    readings = readings_from(row.get("sounds"), counts)
    sense_ids = []
    omitted = []
    for ordinal, sense in enumerate(sources.objects(row.get("senses"))):
        local = readings_from(sense.get("sounds"), counts)
        pack.require(all(rid not in readings or readings[rid] == reading for rid, reading in local.items()), "读音短 ID 冲突")
        readings.update(local)
        gloss = gloss_text(sense)
        redirects = rendered_redirects(word, sense)
        if redirects:
            for redirect in redirects:
                target, relation = redirect["target"], redirect["relation"]
                pack.text(target, "rendered redirect", 200)
                db.execute("INSERT OR IGNORE INTO redirects VALUES (?,?)", (word, target))
                target_id = identifier("entry", target)
                if "簡化字" in relation or "簡體字" in relation:
                    db.execute("INSERT OR IGNORE INTO forms VALUES (?,?,?)", (target_id, "simplified", word))
                    db.execute("INSERT OR IGNORE INTO forms VALUES (?,?,?)", (entry_id, "traditional", target))
                elif "繁體字" in relation:
                    db.execute("INSERT OR IGNORE INTO forms VALUES (?,?,?)", (target_id, "traditional", word))
                    db.execute("INSERT OR IGNORE INTO forms VALUES (?,?,?)", (entry_id, "simplified", target))
            counts["renderedRedirectSenses"] += 1
            omitted.append({"reason": "rendered-redirect", "gloss": gloss, "redirects": redirects})
            continue
        if gloss and ("{{rfdef}}" in gloss or re.search(r"本詞語需要(?:釋義|翻譯為漢語)", gloss)):
            counts["placeholderSensesOmitted"] += 1
            omitted.append({"reason": "missing-definition-placeholder", "gloss": gloss})
            continue
        if gloss is None:
            counts["sensesWithoutGloss"] += 1
            continue
        reading_ids = sorted(local)
        pos = row.get("pos")
        pos = pos if isinstance(pos, str) and pos not in ("unknown", "soft-redirect") else ""
        value = {"id": identifier("sense", word, gloss, pos, reading_ids),
                 "readingIds": reading_ids, "gloss": gloss}
        if pos:
            value["partOfSpeech"] = pos
        if re.search(r"<[/A-Za-z]|\{\{|\[\[", gloss):
            counts["sensesWithLiteralMarkup"] += 1
        inserted = db.execute("INSERT OR IGNORE INTO senses VALUES (?,?,?,?)", (entry_id, value["id"], pack.json_bytes(value), number * 10000 + ordinal))
        pack.require(db.execute("SELECT value FROM senses WHERE word_id=? AND id=?", (entry_id, value["id"])).fetchone()[0]
                     == pack.json_bytes(value), "释义 ID 冲突")
        counts["duplicateSenses"] += not inserted.rowcount
        sense_ids.append(value["id"])
        counts["unscopedSenses"] += not reading_ids
        if not sources.sense_is_redirect(sense) and "發音和釋義，請見" not in gloss:
            db.execute("INSERT OR IGNORE INTO definitions VALUES (?)", (entry_id,))
        elif "發音和釋義，請見" in gloss:
            counts["unparsedRenderedRedirectSenses"] += 1
    add_readings(db, entry_id, readings)
    for form in sources.objects(row.get("forms")):
        text = form.get("form")
        tags = set(sources.strings(form.get("tags")))
        # 'canonical' and unqualified 'alternative' can include other lexemes.
        # Only explicit simplified/traditional forms become lookup aliases.
        for tag, kind in TAG_FORMS.items():
            if tag not in tags or not isinstance(text, str) or text == word:
                continue
            pack.text(text, "form", 200)
            # Sense-restricted forms must not be attached to every sense of a headword.
            if form.get("sense") or "alternative" in tags:
                counts["restrictedFormsOmitted"] += 1
                continue
            db.execute("INSERT OR IGNORE INTO forms VALUES (?,?,?)", (entry_id, kind, text))
    if len(word) == 1:
        # These exact categories occur in the source. No radical/structure is guessed
        # from etymology, and a conflicting stroke count is withheld for review.
        for category in sources.strings(row.get("categories")):
            match = re.fullmatch(r"(?:总笔画|總筆畫)([1-9][0-9]*)[画畫]", category)
            if match:
                db.execute("INSERT OR IGNORE INTO strokes VALUES (?,?)", (entry_id, int(match[1])))
    for target in sources.strings(row.get("redirects")):
        pack.text(target, "redirect", 200)
        db.execute("INSERT OR IGNORE INTO redirects VALUES (?,?)", (word, target))
    title = row.get("original_title", word)
    pack.text(title, "original_title", 200)
    db.execute("INSERT OR IGNORE INTO pages VALUES (?,?)", (entry_id, title))
    trace = {"entryId": entry_id, "line": number, "language": row["lang_code"], "title": title,
             "url": page_url(title), "recordSha256": hashlib.sha256(raw).hexdigest(),
             "readingIds": sorted(readings), "senseIds": sorted(set(sense_ids))}
    notes = [{key: sound[key] for key in ("zh_pron", "tags", "raw_tags") if key in sound}
             for sound in sources.objects(row.get("sounds"))
             if {"Mandarin", "Pinyin"} <= set(sources.strings(sound.get("tags"))) and sound.get("raw_tags")]
    if notes:
        trace["pronunciationNotes"] = notes
        counts["recordsWithPronunciationNotes"] += 1
    if omitted:
        trace["omittedSenses"] = omitted
    db.execute("INSERT INTO traces VALUES (?,?)", (number, pack.json_bytes(trace)))


def entry_for(db, entry_id, word, counts):
    value = {"id": entry_id, "headword": word, "aliases": [], "readings": [], "senses": [], "sourceRefs": [SOURCE_ID]}
    for field, table in (("readings", "readings"), ("senses", "senses")):
        order = "ordinal,id" if table == "senses" else "id"
        value[field] = [pack.load_json(row[0].decode("utf-8")) for row in db.execute(
            f"SELECT value FROM {table} WHERE word_id=? ORDER BY {order}", (entry_id,))]
    forms = list(db.execute("SELECT kind,form FROM forms WHERE word_id=? ORDER BY kind,form", (entry_id,)))
    if word == "人":
        forms = [(kind, form) for kind, form in forms if form != "𱎚"]
    value["aliases"] = sorted({form for _, form in forms if form != word})
    character = {}
    if len(word) == 1:
        for kind in TAG_FORMS.values():
            actual = sorted({form for k, form in forms if k == kind and len(form) == 1})
            if actual:
                character[kind] = actual
        strokes = [row[0] for row in db.execute("SELECT value FROM strokes WHERE word_id=? ORDER BY value", (entry_id,))]
        if len(strokes) == 1:
            character["strokes"] = strokes[0]
        elif strokes:
            counts["conflictingStrokeCounts"] += 1
    if character:
        value["character"] = character
    if not (value["readings"] or value["senses"] or character):
        return None
    return value


def resolve_redirect(db, word, counts):
    pending, visited, result = [word], set(), set()
    for _ in range(16):
        if not pending:
            return sorted(result)
        following = set()
        for current in pending:
            visited.add(current)
            for target, in db.execute("SELECT target FROM redirects WHERE word=? ORDER BY target", (current,)):
                result.update(row[0] for row in db.execute("SELECT id FROM emitted WHERE word=?", (target,)))
                if target not in visited:
                    following.add(target)
        pack.require(len(visited | following) <= 256, "跳转图分支超过安全上限，须人工检查源数据")
        pending = sorted(following - visited)
    pack.require(not pending, "跳转链超过 16 层，须人工检查源数据")
    return sorted(result)


def export(db, folder, shard_size, counts, source_ids, supplement_readings=False):
    # First establish which titles have actual displayable content.
    for entry_id, word in db.execute("SELECT id,word FROM words ORDER BY id"):
        value = entry_for(db, entry_id, word, counts)
        if value:
            db.execute("INSERT INTO emitted VALUES (?,?,?)", (entry_id, word, int(bool(value["senses"]))))
    db.execute("CREATE INDEX emitted_word ON emitted(word)")
    with (folder / "provenance/redirects.jsonl").open("wb") as stream:
        for word, in db.execute("SELECT DISTINCT word FROM redirects ORDER BY word"):
            targets = resolve_redirect(db, word, counts)
            for entry_id in targets:
                headword = db.execute("SELECT word FROM emitted WHERE id=?", (entry_id,)).fetchone()[0]
                if word != headword:
                    db.execute("INSERT OR IGNORE INTO aliases VALUES (?,?)", (entry_id, word))
            counts["resolvedRedirectHeadwords" if targets else "unresolvedRedirectHeadwords"] += 1
            stream.write(pack.json_bytes({"headword": word, "directTargets": [r[0] for r in db.execute(
                "SELECT target FROM redirects WHERE word=? ORDER BY target", (word,))], "targetEntryIds": targets}))
    stream = None
    supplement_stream = (folder / "provenance/reading-supplements.jsonl").open("wb")
    try:
        for entry_id, word in db.execute("SELECT id,word FROM emitted ORDER BY id"):
            value = entry_for(db, entry_id, word, Counter())
            value["aliases"] = sorted({*value["aliases"], *[r[0] for r in db.execute(
                "SELECT form FROM aliases WHERE word_id=? ORDER BY form", (entry_id,))]} - {word})
            if word == "人":
                value["aliases"] = [alias for alias in value["aliases"] if alias != "𱎚"]
            if supplement_readings and not any(r["scheme"] == "pinyin" for r in value["readings"]):
                # Exact title lookup only. Do not spread a redirect/variant's readings
                # over every sense of a different title.
                fallback = {}
                for rid, encoded, refs in db.execute("SELECT id,value,source_refs FROM baseline_readings WHERE key=? ORDER BY id", (pack.key_for(word),)):
                    reading = pack.load_json(encoded.decode("utf-8"))
                    existing = db.execute("SELECT value FROM reading_ids WHERE id=?", (rid,)).fetchone()
                    pack.require(not existing or existing[0] == encoded, "补充读音 ID 与维基词典读音冲突")
                    fallback[rid] = reading
                    value["sourceRefs"].extend(pack.load_json(refs.decode("utf-8")))
                if fallback:
                    value["readings"].extend(fallback[rid] for rid in sorted(fallback))
                    value["sourceRefs"] = sorted(set(value["sourceRefs"]))
                    counts["entriesWithSupplementedPinyin"] += 1
                    counts["supplementedPinyinReadings"] += len(fallback)
                    supplement_stream.write(pack.json_bytes({"entryId": entry_id, "headword": word,
                        "readingIds": sorted(fallback), "sourceRefs": [ref for ref in value["sourceRefs"] if ref != SOURCE_ID]}))
            pack.validate_entry(value, source_ids)
            encoded = pack.json_bytes(value)
            pack.require(len(encoded) <= pack.MAX_LINE_BYTES, f"词条 {word} 超过 JSONL 64 KiB 上限，须显式拆分，不能截断")
            if counts["entries"] % shard_size == 0:
                if stream:
                    stream.close()
                stream = (folder / "entries" / f"part-{counts['entries'] // shard_size + 1:04d}.jsonl").open("wb")
            stream.write(encoded)
            counts["entries"] += 1
            pack.require(counts["entries"] <= pack.MAX_ENTRIES, "词库超过单包 50 万条上限")
            counts["readings"] += len(value["readings"])
            counts["senses"] += len(value["senses"])
            counts["entriesWithGloss"] += bool(value["senses"])
            definition = db.execute("SELECT 1 FROM definitions WHERE word_id=?", (entry_id,)).fetchone() is not None
            counts["entriesWithNonReferenceGloss"] += definition
            counts["readingOnlyEntries"] += bool(value["readings"]) and not value["senses"]
            counts["singleCharacterEntries"] += len(word) == 1
            for field in ("radical", "strokes", "structure", "simplified", "traditional"):
                counts["charactersWith_" + field] += field in value.get("character", {})
            db.executemany("INSERT INTO current_keys VALUES (?,?,?,?)", ((k, entry_id, bool(value["senses"]), definition) for k in pack.lookup_keys(value)))
    finally:
        if stream:
            stream.close()
        supplement_stream.close()
    counts["titlesWithoutDisplayableContent"] = db.execute("SELECT count(*) FROM words WHERE id NOT IN (SELECT id FROM emitted)").fetchone()[0]
    pack.require(counts["entries"], "没有可导出的中文词条")
    with (folder / "provenance/records.jsonl").open("wb") as stream:
        for value, in db.execute("SELECT value FROM traces ORDER BY line"):
            stream.write(value)


def load_baseline(db, baseline, supplement_readings):
    manifest = pack.load_json((baseline / "manifest.json").read_text(encoding="utf-8"))
    ids = pack.validate_manifest(manifest)
    pack.require(manifest["sourceLanguage"] == "zh", "覆盖对比的原词库须为中文词头")
    files = sorted((baseline / "entries").glob("*.jsonl"))
    pack.require(files, "对比词库没有 entries/*.jsonl")
    db.execute("CREATE TABLE baseline_ids(id TEXT PRIMARY KEY) WITHOUT ROWID")
    baseline_checksums = {}
    baseline_count = 0
    for path in files:
        pack.require(path.resolve().is_relative_to(baseline), "对比文件位于词库目录之外")
        before_hash = sources.sha256_file(path)
        for _, value in catalog.records(path):
            pack.validate_entry(value, ids)
            db.execute("INSERT INTO baseline_ids VALUES (?)", (value["id"],))
            baseline_count += 1
            pack.require(baseline_count <= pack.MAX_ENTRIES, "对比词库超过格式上限")
            for key in pack.lookup_keys(value):
                db.execute("INSERT INTO baseline_keys VALUES (?,?) ON CONFLICT(key) DO UPDATE SET "
                           "has_gloss=max(has_gloss,excluded.has_gloss)", (key, bool(value["senses"])))
                if supplement_readings:
                    for reading in value["readings"]:
                        if reading["scheme"] != "pinyin":
                            continue
                        encoded = pack.json_bytes(reading)
                        db.execute("INSERT OR IGNORE INTO baseline_readings VALUES (?,?,?,?)",
                                   (key, reading["id"], encoded, pack.json_bytes(value["sourceRefs"])))
                        pack.require(db.execute("SELECT value FROM baseline_readings WHERE key=? AND id=?", (key, reading["id"])).fetchone()[0]
                                     == encoded, "原词库相同读音 ID 对应不同内容")
        pack.require(sources.sha256_file(path) == before_hash, "覆盖对比期间原词库发生变化")
        baseline_checksums[path.relative_to(baseline).as_posix()] = before_hash
    pack.require(baseline_count, "对比词库为空")
    return {"dictionaryId": manifest["dictionaryId"], "dataVersion": manifest["dataVersion"],
            "entryFilesSha256": baseline_checksums}, manifest


def compare(db, baseline_info, folder):
    counts = Counter()
    examples = []
    with (folder / "provenance/supplement.jsonl").open("wb") as stream:
        for key, gloss, definition, baseline_gloss in db.execute("SELECT k.key,max(k.has_gloss),max(k.has_definition),b.has_gloss FROM current_keys k "
                "LEFT JOIN baseline_keys b ON b.key=k.key GROUP BY k.key ORDER BY k.key"):
            status = "new-lookup-key" if baseline_gloss is None else "existing-lookup-key"
            counts[status] += 1
            if baseline_gloss is None:
                counts["newKeysWithGloss"] += gloss
                counts["newKeysWithNonReferenceGloss"] += definition
                han = len(key) == 1 and single_character_kind(key) == "han"
                counts["newSingleHanKeys"] += han
                counts["newSingleHanKeysWithGloss"] += han and gloss
                counts["newSingleHanKeysWithNonReferenceGloss"] += han and definition
                counts["newMultiCharacterKeys"] += len(key) >= 2
                counts["newMultiCharacterKeysWithGloss"] += len(key) >= 2 and gloss
                counts["newMultiCharacterKeysWithNonReferenceGloss"] += len(key) >= 2 and definition
                targets = [row[0] for row in db.execute("SELECT id FROM current_keys WHERE key=? ORDER BY id", (key,))]
                stream.write(pack.json_bytes({"lookupKey": key, "status": status, "hasGloss": bool(gloss),
                                              "hasNonReferenceGloss": bool(definition), "entryIds": targets}))
                if gloss and len(examples) < 5:
                    examples.append(key)
            elif gloss and not baseline_gloss:
                counts["previouslyUnglossedKeysNowGlossed"] += 1
    return {"baseline": baseline_info, "counts": dict(counts), "newGlossedKeyExamples": examples,
            "note": "按运行时精确查询键对比，包含显式简繁形式与已解析跳转；不是常用字词统计。中文释义独立保存在汉汉包，未覆盖原汉英释义。"}


def write_page_notices(db, folder, manifest):
    # Runtime packages contain licenses but not provenance. Ship sharded page links
    # there too, so users receiving only a dictpack still receive attribution.
    index, size, stream = 0, 0, None
    try:
        for entry_id, title in db.execute("SELECT entry_id,title FROM pages ORDER BY entry_id,title"):
            encoded = (entry_id + " " + page_url(title) + "\n").encode("utf-8")
            if stream is None or size + len(encoded) > 256 * 1024:
                if stream:
                    stream.close()
                index += 1
                filename = f"licenses/WIKTIONARY-PAGES-{index:04d}.txt"
                manifest["sources"][0]["licenseFiles"].append(filename)
                stream, size = (folder / filename).open("wb"), 0
            stream.write(encoded)
            size += len(encoded)
    finally:
        if stream:
            stream.close()


def copy_baseline_licenses(baseline, manifest, folder):
    for source in manifest["sources"]:
        for name in source["licenseFiles"]:
            pack.require(not name.startswith("licenses/WIKTIONARY-"), "原词库许可文件与维基词典保留文件名冲突")
            path = (baseline / name).resolve()
            pack.require(path.is_relative_to(baseline), "原词库许可文件位于源目录外")
            data = path.read_bytes()
            data.decode("utf-8")
            pack.require(data and len(data) <= 1024 * 1024, "原词库许可文件为空或超限")
            target = folder / name
            pack.require(not target.exists() or target.read_bytes() == data, "原词库许可文件与维基词典许可文件重名且内容不同")
            target.write_bytes(data)


def source_archive(folder, path):
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for source in sorted(p for p in folder.rglob("*") if p.is_file()):
            info = zipfile.ZipInfo(source.relative_to(folder).as_posix(), (1980, 1, 1, 0, 0, 0))
            info.compress_type, info.external_attr = zipfile.ZIP_DEFLATED, 0o100644 << 16
            with source.open("rb") as stream, archive.open(info, "w") as output:
                while chunk := stream.read(sources.CHUNK_BYTES):
                    output.write(chunk)


def convert(path, output, data_version, *, version_name=None, references=DEFAULT_REFERENCES, baseline=None, shard_size=10000,
            supplement_readings=False):
    path, output = Path(path).resolve(), Path(output).resolve()
    references = Path(references).resolve()
    baseline = Path(baseline).resolve() if baseline else None
    pack.require(not supplement_readings or baseline, "补充拼音须同时提供 --compare-source")
    archive_path = output.with_name(output.name + ".source.zip")
    pack.integer(data_version, "dataVersion")
    pack.require(1 <= shard_size <= 50000, "分片大小须为 1–50000")
    pack.require(not output.exists() and not archive_path.exists(), "输出目录或源包已存在，请为新版本选择新名称")
    pack.require(not path.is_relative_to(output) and not references.is_relative_to(output)
                 and not (baseline and (baseline.is_relative_to(output) or output.is_relative_to(baseline))), "输入输出路径重叠")
    catalog.reference_manifest(references)  # Fail before scanning the large dump.
    source_hash = sources.sha256_file(path)
    sidecar = path.with_suffix(path.suffix + ".meta.json")
    download = pack.load_json(sidecar.read_text(encoding="utf-8")) if sidecar.exists() else None
    if download is not None:
        pack.require(isinstance(download, dict) and download.get("source") == "kaikki-zh"
                     and download.get("sha256") == source_hash and download.get("bytes") == path.stat().st_size,
                     "输入文件与下载凭据不符")
    manifest = {"format": pack.FORMAT, "formatVersion": 1, "dictionaryId": "zhwiktionary.zh-zh", "name": "维基词典汉汉基础词库",
        "dataVersion": data_version, "versionName": version_name or f"data-{data_version}", "sourceLanguage": "zh", "targetLanguage": "zh",
        "sources": [{"id": SOURCE_ID, "name": "中文维基词典贡献者 / Kaikki / Wiktextract",
          "url": sources.SOURCES["kaikki-zh"]["page"], "license": "CC-BY-SA-4.0",
          "attribution": "Chinese Wiktionary contributors; extracted by Wiktextract and distributed by Kaikki.org. "
              "Adapted to Basic Dictionary JSONL. Per-record page links and changes are in the source archive. "
              f"Source SHA-256: {source_hash}.",
          "licenseFiles": ["licenses/CC-BY-SA-4.0.txt", "licenses/WIKTIONARY-NOTICE.txt"]}]}
    pack.validate_manifest(manifest)
    counts = Counter()
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="convert-wiktionary-", dir=output.parent) as temp:
        temp = Path(temp)
        folder = temp / "source"
        for name in ("entries", "provenance", "licenses"):
            (folder / name).mkdir(parents=True)
        sources.write_json(folder / "manifest.json", manifest)
        with closing(sqlite3.connect(temp / "stage.sqlite")) as db:
            schema(db)
            baseline_info, baseline_manifest = load_baseline(db, baseline, supplement_readings) if baseline else (None, None)
            if supplement_readings:
                pack.require(SOURCE_ID not in {source["id"] for source in baseline_manifest["sources"]}, "原词库来源 ID 与维基词典冲突")
                copy_baseline_licenses(baseline, baseline_manifest, folder)
                manifest["sources"].extend(baseline_manifest["sources"])
            with gzip.open(path, "rb") as stream:
                for number, raw in sources.bounded_lines(stream):
                    pack.require(raw is not None, f"源文件第 {number} 行超过 8 MiB，停止转换")
                    try:
                        row = pack.load_json(raw.decode("utf-8"))
                        pack.require(isinstance(row, dict), "源记录必须是对象")
                        stage_record(db, row, number, raw, counts)
                    except (ValueError, TypeError, KeyError) as error:
                        raise ValueError(f"源文件第 {number} 行：{error}") from error
                    counts["sourceRecords"] += 1
                    if number % 20000 == 0:
                        db.commit()
            pack.require(sources.sha256_file(path) == source_hash, "读取期间源文件发生变化")
            export(db, folder, shard_size, counts, pack.validate_manifest(manifest), supplement_readings)
            coverage = compare(db, baseline_info, folder) if baseline else None
            write_page_notices(db, folder, manifest)
            db.commit()
        sources.write_json(folder / "manifest.json", manifest)
        scope = catalog.build(folder, references, temp / "catalog", allow_unclassified=True)
        (temp / "catalog").rename(folder / "provenance/common")
        license_data = LICENSE_FILE.read_bytes()
        pack.require(license_data and len(license_data) <= 1024 * 1024, "缺少有效许可文件")
        target_license = folder / "licenses/CC-BY-SA-4.0.txt"
        pack.require(not target_license.exists() or target_license.read_bytes() == license_data, "原词库 CC-BY-SA-4.0 许可文本与本工具不同")
        (folder / "licenses/CC-BY-SA-4.0.txt").write_bytes(license_data)
        notice = ("Chinese Wiktionary contributors. Data obtained from https://kaikki.org/zhwiktionary/rawdata.html\n"
            "Kaikki license statement: https://kaikki.org/zhwiktionary/#copyright\n"
            "Text is reused under CC BY-SA 4.0: https://creativecommons.org/licenses/by-sa/4.0/\n"
            "Wikimedia terms: https://foundation.wikimedia.org/wiki/Policy:Terms_of_Use\n"
            "Per-page authors/history: use the URLs in WIKTIONARY-PAGES-*.txt and their page histories.\n"
            "Changes: selected Chinese headwords; grouped by exact title; normalized reading/gloss whitespace; "
            "retained definition chains and qualifiers; deduplicated exact readings/senses; indexed explicit forms "
            "and resolved redirects; generated stable IDs and common-scope sidecars. Audio, examples, translations "
            "and unrelated language sections are excluded. Unknown metadata is not inferred.\n"
            "Short reading IDs use source text identity, not CC-CEDICT numbered-pinyin identity.\n"
            "Source archive contains page attribution, input hashes and records for omitted empty titles as well.\n")
        (folder / "licenses/WIKTIONARY-NOTICE.txt").write_text(notice, encoding="utf-8")
        provenance = {"converter": "convert_wiktionary", "converterVersion": 1,
            "source": {"sha256": source_hash, "bytes": path.stat().st_size,
                       "url": sources.SOURCES["kaikki-zh"]["url"]},
            "counts": dict(counts), "commonScope": {"status": scope["status"], "counts": scope["counts"]},
            "coverage": coverage,
            "idScheme": "SHA-256 of canonical JSONL [zhwiktionary-id-v1,kind,...identity]. entry=(exact title); "
                "reading=(scheme,NFC whitespace-normalized text,region); sense=(title,normalized qualified gloss,POS,scoped reading IDs). "
                "Entries/senses use 128-bit hex; readings use 12 lowercase Base32 characters. Collisions stop conversion.",
            "readingScope": "Only sense-local sounds produce readingIds. Entry-level sounds are not assigned to all definitions.",
            "supplementedReadings": "Only entries with no Wiktionary pinyin receive exact-title matches from the baseline; "
                "baseline reading IDs, licenses and sourceRefs are retained. No baseline glosses are imported." if supplement_readings else False,
            "limitations": ["No complete radical/stroke/structure fields exist in this extraction; absent values stay absent.",
                             "A gloss is not necessarily Standard Mandarin; source dialect/usage labels are retained.",
                             "Common scope is not inferred until the corresponding complete standard list is available."]}
        if download:
            provenance["source"]["download"] = {key: value for key, value in download.items() if key not in ("fetchedAt", "path")}
        sources.write_json(folder / "provenance/source.json", provenance)
        files = {p.relative_to(folder).as_posix(): {"bytes": p.stat().st_size, "sha256": sources.sha256_file(p)}
                 for p in sorted(folder.rglob("*")) if p.is_file()}
        sources.write_json(folder / "checksums.json", {"algorithm": "sha256", "files": files})
        source_archive(folder, temp / "source.zip")
        (temp / "source.zip").replace(archive_path)
        try:
            folder.rename(output)
        except OSError:
            archive_path.unlink()
            raise
    return {"output": str(output), "archiveBytes": archive_path.stat().st_size,
            "counts": dict(counts), "commonScope": provenance["commonScope"], "coverage": coverage}


def main(argv=None):
    parser = argparse.ArgumentParser(description="将 Kaikki 中文版 Wiktextract 离线转换为汉汉 JSONL，并对照原词库统计补充覆盖")
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--data-version", type=int, required=True)
    parser.add_argument("--version-name")
    parser.add_argument("--references", type=Path, default=DEFAULT_REFERENCES)
    parser.add_argument("--compare-source", type=Path)
    parser.add_argument("--supplement-readings", action="store_true", help="为无拼音的维基词条补充原词库精确词头拼音，保留来源和许可")
    parser.add_argument("--shard-size", type=int, default=10000)
    args = parser.parse_args(argv)
    try:
        result = convert(args.input, args.output, args.data_version, version_name=args.version_name,
                         references=args.references, baseline=args.compare_source, shard_size=args.shard_size,
                         supplement_readings=args.supplement_readings)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except (ValueError, OSError, EOFError, sqlite3.Error, zlib.error) as error:
        print(f"维基词典转换失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
