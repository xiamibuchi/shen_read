"""Conservatively merge English inflection-only entries, retaining full provenance."""
import argparse
import hashlib
import json
import re
import shutil
import sqlite3
import tempfile
from collections import Counter
from contextlib import closing
from pathlib import Path

import build_english_dictionaries as bilingual
import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources

KINDS = {"s": "plural", "p": "past", "d": "past-participle", "i": "present-participle",
         "3": "third-person", "r": "comparative", "t": "superlative"}
FORM_ONLY = r"(?:复数(?:形式)?|过去式|过去分词|现在分词|第三人称单数(?:形式)?|比较级|最高级)"


def source_links(row):
    word, data = row["headword"], row["data"]
    entry = row.get("entry") or {}
    aliases = set(entry.get("aliases", []))
    result = {}
    for token in (data.get("exchange") or "").split("/"):
        if len(token) > 2 and token[1] == ":" and token[0] in KINDS:
            form = token[2:].strip()
            if form in aliases and form != word:
                result.setdefault(form, set()).add(KINDS[token[0]])
    return result


def lemma_reference(row):
    found = {token[2:].strip() for token in (row["data"].get("exchange") or "").split("/") if token.startswith("0:") and token[2:].strip()}
    return next(iter(found)) if len(found) == 1 else None


def merge_reason(base, form):
    base_senses = {(s.get("partOfSpeech", ""), s["gloss"]) for s in base["senses"]}
    form_senses = {(s.get("partOfSpeech", ""), s["gloss"]) for s in form["senses"]}
    if form_senses and form_senses <= base_senses:
        return "完全相同的释义"
    baseword = re.escape(base["headword"])
    pattern = re.compile(rf"^{baseword}\s*(?:的|之)\s*{FORM_ONLY}(?:\s*(?:和|及|、|/)\s*(?:{FORM_ONLY}))?[。.]?$", re.I)
    if form_senses and all(pattern.fullmatch(gloss.strip()) for _, gloss in form_senses):
        return "只有词形说明"
    return None


def merge_entry(base, matches):
    result = json.loads(json.dumps(base, ensure_ascii=False))
    readings = {r["id"]: r for r in result["readings"]}
    forms = []
    for form, kinds, _reason in matches:
        word = form["headword"]
        pack.require(word in result["aliases"], "词形缺少查询别名")
        forms.append({"text": word, "kinds": sorted(kinds)})
        for reading in form["readings"]:
            value = dict(reading)
            value["id"] = bilingual.identity("reading", reading["scheme"], reading["text"], word, reading.get("region", ""))
            value["form"] = word
            pack.require(value["id"] not in readings or readings[value["id"]] == value, "词形读音 ID 冲突")
            readings[value["id"]] = value
    result["readings"] = list(readings.values())
    if forms:
        result["forms"] = sorted(forms, key=lambda x: x["text"])
    pack.validate_entry(result, {"ecdict"})
    pack.require(len(pack.json_bytes(result)) <= pack.MAX_LINE_BYTES, "合并后条目过长：" + base["headword"])
    return result


def build(source, templates, output, data_version, prior=None):
    source, templates, output = source.resolve(), templates.resolve(), output.resolve()
    pack.require(not output.exists(), "输出已存在")
    pack.integer(data_version, "dataVersion")
    prior_map = {} if prior is None else {row["form"]: row["base"] for _, row in catalog.records(prior)}
    counts = Counter()
    source_hash = sources.sha256_file(source)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="inflection-merge-", dir=output.parent) as tmp:
        tmp = Path(tmp)
        staged = tmp / "result"
        staged.mkdir()
        with closing(sqlite3.connect(tmp / "stage.sqlite")) as db:
            db.executescript("""PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA cache_size=-16384;
                CREATE TABLE entries(word TEXT PRIMARY KEY,kind TEXT NOT NULL,entry BLOB NOT NULL,lemma TEXT) WITHOUT ROWID;
                CREATE TABLE links(base TEXT,form TEXT,kinds BLOB,PRIMARY KEY(base,form)) WITHOUT ROWID;
                CREATE INDEX link_forms ON links(form);
                CREATE TABLE merged(form TEXT PRIMARY KEY,base TEXT NOT NULL,kinds BLOB NOT NULL,reason TEXT NOT NULL) WITHOUT ROWID;
                CREATE INDEX merged_bases ON merged(base);""")
            for _, row in catalog.records(source):
                entry = row.get("entry")
                if row.get("isExcluded") or not entry or not entry.get("senses"):
                    continue
                word = entry["headword"]
                pack.require(word == row["headword"], "源词条与维护词头不一致")
                kind = "words" if bilingual.EN_WORD.fullmatch(word) else "terms"
                db.execute("INSERT INTO entries VALUES (?,?,?,?)", (word, kind, pack.json_bytes(entry), lemma_reference(row)))
                for form, kinds in source_links(row).items():
                    db.execute("INSERT INTO links VALUES (?,?,?)", (word, form, pack.json_bytes(sorted(kinds))))
                counts["sourceEntries"] += 1
            db.commit()
            query = """SELECT l.base,l.form,l.kinds,b.entry,f.entry FROM links l
                JOIN entries b ON b.word=l.base JOIN entries f ON f.word=l.form
                WHERE f.lemma=l.base AND (SELECT count(*) FROM links x JOIN entries bb ON bb.word=x.base WHERE x.form=l.form)=1
                ORDER BY l.base,l.form"""
            candidates = db.execute(query)
            for base, form, raw_kinds, raw_base, raw_form in candidates:
                counts["unambiguousRelations"] += 1
                reason = merge_reason(pack.load_json(raw_base.decode()), pack.load_json(raw_form.decode()))
                if reason:
                    db.execute("INSERT INTO merged VALUES (?,?,?,?)", (form, base, raw_kinds, reason))
                    counts["eligibleCandidates"] += 1
                else:
                    counts["retainedDistinctOrUncertain"] += 1
            # A form that is itself the base of another merge would produce unstable chains.
            chained = [w for w, in db.execute("SELECT form FROM merged WHERE form IN (SELECT base FROM merged)")]
            for word in chained:
                db.execute("DELETE FROM merged WHERE form=?", (word,))
            counts["retainedChained"] = len(chained)
            db.commit()
            for form, base in prior_map.items():
                row = db.execute("SELECT base FROM merged WHERE form=?", (form,)).fetchone()
                pack.require(row and row[0] == base, "历史合并关系发生变化，须先审查：" + form)
            manifests = {}
            for kind in ("words", "terms"):
                folder = staged / ("en-zh-" + kind)
                (folder / "entries").mkdir(parents=True)
                original = templates / ("en-zh-" + kind)
                shutil.copytree(original / "licenses", folder / "licenses")
                manifest = pack.load_json((original / "manifest.json").read_text(encoding="utf8"))
                manifest["dataVersion"] = data_version
                sources.write_json(folder / "manifest.json", manifest)
                manifests[kind] = folder
            with (staged / "merge-map.jsonl").open("wb") as log, \
                 (manifests["words"] / "entries/part-0001.jsonl").open("wb") as words, \
                 (manifests["terms"] / "entries/part-0001.jsonl").open("wb") as terms:
                for form, base, kinds, reason in db.execute("SELECT form,base,kinds,reason FROM merged ORDER BY form"):
                    original = pack.load_json(db.execute("SELECT entry FROM entries WHERE word=?", (form,)).fetchone()[0].decode())
                    log.write(pack.json_bytes({"form": form, "base": base, "kinds": pack.load_json(kinds.decode()),
                                               "reason": reason, "originalEntry": original, "source": "ecdict"}))
                    counts["mergedEntries"] += 1
                    counts["reason_" + reason] += 1
                for word, kind, raw in db.execute("SELECT word,kind,entry FROM entries WHERE word NOT IN (SELECT form FROM merged) ORDER BY word"):
                    entry = pack.load_json(raw.decode())
                    matches = [(pack.load_json(raw_form.decode()), pack.load_json(raw_kinds.decode()), reason)
                               for raw_form, raw_kinds, reason in db.execute("SELECT e.entry,m.kinds,m.reason FROM merged m JOIN entries e ON e.word=m.form WHERE m.base=? ORDER BY m.form", (word,))]
                    if matches:
                        entry = merge_entry(entry, matches)
                        counts["baseEntriesWithMergedForms"] += 1
                    (words if kind == "words" else terms).write(pack.json_bytes(entry))
                    counts["output_" + kind] += 1
            pack.require(counts["sourceEntries"] == counts["output_words"] + counts["output_terms"] + counts["mergedEntries"], "合并数量不一致")
            pack.require(sources.sha256_file(source) == source_hash, "维护数据在处理期间发生变化")
            sizes = {}
            for kind, folder in manifests.items():
                print("正在构建英汉" + kind + "词库……", flush=True)
                target = staged / ("en-zh-" + kind + ".dictpack")
                release = pack.build(folder, target)
                sizes[kind] = {"entries": release["entryCount"], "dictpackBytes": target.stat().st_size,
                               "sqliteBytes": release["files"]["dictionary.sqlite"]["bytes"]}
            result = {"inputSha256": source_hash, "counts": dict(counts), "packages": sizes,
                      "policy": "只合并来源明确指向唯一原形且所有释义完全包含于原形或仅为词形说明的条目；保留词形、专属读音和原始条目。",
                      "sourceMaintenance": str(source)}
            sources.write_json(staged / "build-report.json", result)
        staged.replace(output)
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, default=Path("build/dictionaries/bilingual-english-preview-v2/maintenance/ecdict.jsonl"))
    parser.add_argument("--templates", type=Path, default=Path("build/dictionaries/bilingual-english-preview-v2"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--data-version", type=int, required=True)
    parser.add_argument("--prior-merge-map", type=Path)
    args = parser.parse_args()
    print(json.dumps(build(args.source, args.templates, args.output, args.data_version, args.prior_merge_map), ensure_ascii=False, indent=2))
