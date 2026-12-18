"""Stream source dictionaries to bounded reports, without converting their contents."""
from __future__ import annotations

import argparse
import csv
import gzip
import hashlib
import json
import re
import sqlite3
import tempfile
import urllib.request
from collections import Counter
from contextlib import closing
from pathlib import Path

import dictionary_sources as sources

ECDICT_URL = "https://raw.githubusercontent.com/skywind3000/ECDICT/master/ecdict.csv"
ECDICT_GIT_BLOB = "0e527e22e0e0d22f012b0ed251a8dddd5891773b"
ECDICT_BYTES = 66009548
ECDICT_BLOB_URL = "https://api.github.com/repos/skywind3000/ECDICT/git/blobs/" + ECDICT_GIT_BLOB
EN_WORD = re.compile(r"[A-Za-z]+(?:['’-][A-Za-z]+)*\Z")
HAN = re.compile(r"[\u3400-\u9fff\U00020000-\U000323af]")
SAMPLE_WORDS = {"apple", "book", "read", "love", "set", "run", "hello", "serendipity"}
SAMPLE_HAN = {"书", "读书", "爱", "苹果", "中国", "阅读", "生活", "学习"}


def download(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        raise ValueError("目标已存在，不覆盖：" + str(path))
    h = hashlib.sha1(b"blob " + str(ECDICT_BYTES).encode() + b"\0")
    sha = hashlib.sha256()
    size = 0
    with tempfile.NamedTemporaryFile(prefix="ecdict-", dir=path.parent, delete=False) as stream:
        temporary = Path(stream.name)
        try:
            with urllib.request.urlopen(urllib.request.Request(ECDICT_BLOB_URL, headers={"User-Agent": "DictionarySourceAudit/1.0", "Accept": "application/vnd.github.raw+json"}), timeout=90) as response:
                while chunk := response.read(1024 * 1024):
                    size += len(chunk)
                    if size > ECDICT_BYTES:
                        raise ValueError("ECDICT 数据大小超出预期")
                    h.update(chunk)
                    sha.update(chunk)
                    stream.write(chunk)
            if size != ECDICT_BYTES or h.hexdigest() != ECDICT_GIT_BLOB:
                raise ValueError("ECDICT 大小或 Git blob 校验不一致")
        except BaseException:
            stream.close()
            temporary.unlink(missing_ok=True)
            raise
    temporary.replace(path)
    sources.write_json(path.with_suffix(path.suffix + ".meta.json"), {"url": ECDICT_URL, "downloadUrl": ECDICT_BLOB_URL, "gitBlobSha1": h.hexdigest(),
                       "bytes": size, "sha256": sha.hexdigest(), "scope": "仓库基础版 CSV，不含 stardict.7z 扩展数据"})


def ratio(n, total):
    return {"count": n, "percent": round(n * 100 / total, 2) if total else 0}


def ecdict(path, db):
    counts, samples = Counter(), {}
    db.execute("CREATE TABLE english(word TEXT PRIMARY KEY, rows INTEGER NOT NULL) WITHOUT ROWID")
    with path.open("r", encoding="utf-8-sig", newline="") as f:
        reader = csv.DictReader(f)
        required = {"word", "phonetic", "definition", "translation", "pos", "collins", "oxford", "tag", "bnc", "frq", "exchange"}
        if not reader.fieldnames or not required.issubset(reader.fieldnames):
            raise ValueError("ECDICT CSV 缺少预期列")
        columns = reader.fieldnames
        for row in reader:
            if None in row:
                raise ValueError(f"ECDICT CSV 第 {reader.line_num} 行字段数量不一致")
            counts["rows"] += 1
            word = (row.get("word") or "").strip()
            if not word:
                counts["emptyWord"] += 1
                continue
            db.execute("INSERT INTO english VALUES (?,1) ON CONFLICT(word) DO UPDATE SET rows=rows+1", (word,))
            for name in columns:
                val = (row.get(name) or "").strip()
                if val and (name not in {"collins", "oxford", "bnc", "frq"} or val not in ("0", "-1")):
                    counts["field_" + name] += 1
            translation = (row.get("translation") or "").strip()
            counts["translationContainsHan"] += bool(HAN.search(translation))
            counts["simpleEnglishHeadword"] += bool(EN_WORD.fullmatch(word))
            counts["headwordWithSpaces"] += bool(re.search(r"\s", word))
            if word.lower() in SAMPLE_WORDS and word.lower() not in samples:
                samples[word.lower()] = {key: (row.get(key) or "")[:300] for key in ("word", "phonetic", "translation", "tag", "exchange")}
    db.commit()
    unique, duplicate_groups, duplicate_rows = db.execute("SELECT count(*),coalesce(sum(rows>1),0),coalesce(sum(CASE WHEN rows>1 THEN rows-1 ELSE 0 END),0) FROM english").fetchone()
    return {"path": str(path), "bytes": path.stat().st_size, "sha256": sources.sha256_file(path),
            "scope": "ECDICT 仓库基础版 ecdict.csv，非 stardict.7z 扩展版", "rows": counts["rows"],
            "uniqueHeadwords": unique, "duplicateHeadwordGroups": duplicate_groups, "duplicateExtraRows": duplicate_rows,
            "simpleEnglishHeadword": ratio(counts["simpleEnglishHeadword"], counts["rows"]),
            "headwordWithSpaces": ratio(counts["headwordWithSpaces"], counts["rows"]),
            "translationContainsHan": ratio(counts["translationContainsHan"], counts["rows"]),
            "fields": {col: ratio(counts["field_" + col], counts["rows"]) for col in columns}, "samples": list(samples.values())}


def cedict(path, db):
    counts, samples = Counter(), {}
    db.executescript("CREATE TABLE han(word TEXT PRIMARY KEY) WITHOUT ROWID; CREATE TABLE pairs(trad TEXT,simp TEXT,PRIMARY KEY(trad,simp)) WITHOUT ROWID; CREATE TABLE definitions(text TEXT PRIMARY KEY) WITHOUT ROWID;")
    with gzip.open(path, "rt", encoding="utf-8-sig") as f:
        for line_no, line in enumerate(f, 1):
            if line.startswith("#") or not line.strip():
                continue
            record = sources.parse_cedict(line.rstrip("\r\n"))
            counts["rows"] += 1
            trad, simp = record["traditional"], record["simplified"]
            glosses = [s.strip() for s in record["glosses"] if s.strip()]
            db.execute("INSERT OR IGNORE INTO han VALUES (?)", (simp,))
            db.execute("INSERT OR IGNORE INTO pairs VALUES (?,?)", (trad, simp))
            for gloss in glosses:
                if EN_WORD.fullmatch(gloss):
                    db.execute("INSERT OR IGNORE INTO definitions VALUES (?)", (gloss.lower(),))
            counts["pinyin"] += bool(record["pinyin"].strip())
            counts["gloss"] += bool(glosses)
            counts["tradDifferent"] += trad != simp
            counts["singleCharacter"] += len(simp) == 1
            counts["glossCount"] += len(glosses)
            counts["simpleEnglishGlosses"] += sum(bool(EN_WORD.fullmatch(g)) for g in glosses)
            counts["hasSimpleEnglishGloss"] += any(EN_WORD.fullmatch(g) for g in glosses)
            counts["withNonRedirectGloss"] += any(not sources.CEDICT_REFERENCE.search(g) for g in glosses)
            if simp in SAMPLE_HAN and len(samples.get(simp, [])) < 2:
                samples.setdefault(simp, []).append({"simplified": simp, "traditional": trad, "pinyin": record["pinyin"], "glosses": glosses[:5]})
    db.commit()
    with gzip.open(path, "rb") as stream:
        uncompressed_bytes = sum(len(chunk) for chunk in iter(lambda: stream.read(1024 * 1024), b""))
    return {"path": str(path), "compressedBytes": path.stat().st_size, "uncompressedBytes": uncompressed_bytes, "sha256": sources.sha256_file(path),
            "rows": counts["rows"], "uniqueSimplifiedHeadwords": db.execute("SELECT count(*) FROM han").fetchone()[0],
            "uniqueTraditionalSimplifiedPairs": db.execute("SELECT count(*) FROM pairs").fetchone()[0],
            "pinyin": ratio(counts["pinyin"], counts["rows"]), "englishGloss": ratio(counts["gloss"], counts["rows"]),
            "nonRedirectGloss": ratio(counts["withNonRedirectGloss"], counts["rows"]),
            "differentTraditionalSimplified": ratio(counts["tradDifferent"], counts["rows"]),
            "singleCharacter": ratio(counts["singleCharacter"], counts["rows"]), "glossCount": counts["glossCount"],
            "simpleEnglishGlosses": counts["simpleEnglishGlosses"], "uniqueSimpleEnglishGlosses": db.execute("SELECT count(*) FROM definitions").fetchone()[0],
            "entriesWithSimpleEnglishGloss": ratio(counts["hasSimpleEnglishGloss"], counts["rows"]), "samples": [row for values in samples.values() for row in values]}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--ecdict", type=Path, default=Path("build/dictionary-sources/ecdict.csv"))
    parser.add_argument("--cedict", type=Path, default=Path("build/dictionary-sources/cc-cedict.txt.gz"))
    parser.add_argument("--download-ecdict", action="store_true")
    parser.add_argument("--skip-ecdict", action="store_true", help="仅统计 CC-CEDICT")
    parser.add_argument("--skip-cedict", action="store_true", help="仅统计 ECDICT")
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    if args.skip_ecdict and args.skip_cedict:
        parser.error("不能同时跳过两个数据源")
    if args.download_ecdict and args.skip_ecdict:
        parser.error("不能同时下载并跳过 ECDICT")
    if args.download_ecdict:
        download(args.ecdict)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="english-dictionary-stats-") as temp, closing(sqlite3.connect(Path(temp) / "stats.sqlite")) as db:
        result = {"format": "english-dictionary-source-profile", "version": 1,
                  "ecdict": None if args.skip_ecdict else ecdict(args.ecdict, db), "ccCedict": None if args.skip_cedict else cedict(args.cedict, db),
                  "notes": ["字段覆盖只代表非空，不代表质量或准确度", "简单英文释义仅按拼写形态粗筛，不能直接作为英汉词条", "ECDICT 的仓库许可证与各数据贡献来源的授权应分别核查"]}
    sources.write_json(args.report, result)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
