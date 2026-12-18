"""Build portable, read-only dictionary packages using only Python's standard library."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sqlite3
import sys
import tempfile
import unicodedata
import zipfile
from contextlib import closing
from pathlib import Path

FORMAT = "basic-dictionary"
FORMAT_VERSION = 1
DATABASE_VERSION = 1
APPLICATION_ID = 0x42444943  # BDIC; not an Android application ID.
PAIRS = {("en", "zh"), ("zh", "en"), ("zh", "zh"), ("ja", "zh")}
SCHEMES = {"pinyin", "ipa", "phonetic", "kana", "zhuyin", "romaji"}
TOKEN = re.compile(r"[a-zA-Z0-9][a-zA-Z0-9._:-]{0,127}")
MAX_ENTRIES = 500_000
MAX_LINE_BYTES = 64 * 1024
# Unicode White_Space property, fixed for identical trimming across hosts.
TRIM_CHARS = "\u0009\u000a\u000b\u000c\u000d\u0020\u0085\u00a0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a\u2028\u2029\u202f\u205f\u3000"


class FormatError(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise FormatError(message)


def object_fields(value, required, optional=()):
    require(isinstance(value, dict), "必须是 JSON 对象")
    missing = set(required) - value.keys()
    extra = value.keys() - set(required) - set(optional)
    require(not missing, f"缺少字段：{sorted(missing)}")
    require(not extra, f"未知字段：{sorted(extra)}")


def text(value, label, limit=4096):
    require(isinstance(value, str) and bool(value.strip(TRIM_CHARS)), f"{label} 必须是非空字符串")
    require(len(value) <= limit, f"{label} 过长")
    require(not any(ord(c) < 32 or 0xD800 <= ord(c) <= 0xDFFF for c in value), f"{label} 含非法控制字符或代理码点")
    return value


def token(value, label):
    text(value, label, 128)
    require(TOKEN.fullmatch(value) is not None, f"{label} 不是有效稳定标识")


def integer(value, label, minimum=1):
    require(type(value) is int and value >= minimum, f"{label} 必须是大于等于 {minimum} 的整数")


def string_list(value, label):
    require(isinstance(value, list), f"{label} 必须是数组")
    for item in value:
        text(item, label)
    require(len(set(value)) == len(value), f"{label} 有重复值")


def load_json(raw):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, f"重复 JSON 字段：{key}")
            result[key] = value
        return result

    def bad_constant(value):
        raise FormatError(f"非法 JSON 常量：{value}")

    return json.loads(raw, object_pairs_hook=unique, parse_constant=bad_constant)


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":")) + "\n").encode("utf-8")


def key_for(value):
    # Deliberately no NFKC, kana folding or simplified/traditional conversion.
    value = unicodedata.normalize("NFC", value.strip(TRIM_CHARS))
    return value.translate(str.maketrans("ABCDEFGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstuvwxyz"))


def validate_manifest(value):
    object_fields(value, ("format", "formatVersion", "dictionaryId", "name", "dataVersion",
                          "sourceLanguage", "targetLanguage", "sources"), ("versionName", "sampleData"))
    require(value["format"] == FORMAT, "未知词库格式")
    require(type(value["formatVersion"]) is int and value["formatVersion"] == FORMAT_VERSION, "不支持的格式版本")
    token(value["dictionaryId"], "dictionaryId")
    text(value["name"], "name", 200)
    integer(value["dataVersion"], "dataVersion")
    require(isinstance(value["sourceLanguage"], str) and isinstance(value["targetLanguage"], str)
            and (value["sourceLanguage"], value["targetLanguage"]) in PAIRS, "不支持的语言方向")
    if "versionName" in value:
        text(value["versionName"], "versionName", 100)
    if "sampleData" in value:
        require(type(value["sampleData"]) is bool, "sampleData 必须是布尔值")
    require(isinstance(value["sources"], list) and value["sources"], "sources 不能为空")
    ids = set()
    for source in value["sources"]:
        object_fields(source, ("id", "name", "license", "attribution", "licenseFiles"), ("url",))
        token(source["id"], "source.id")
        require(source["id"] not in ids, "来源 ID 重复")
        ids.add(source["id"])
        for field in ("name", "license", "attribution"):
            text(source[field], f"source.{field}")
        if "url" in source:
            text(source["url"], "source.url")
            require(source["url"].startswith("https://"), "来源 URL 必须使用 HTTPS")
        string_list(source["licenseFiles"], "licenseFiles")
        require(source["licenseFiles"], "缺少许可文件")
        for name in source["licenseFiles"]:
            require(re.fullmatch(r"licenses/[A-Za-z0-9][A-Za-z0-9._-]*\.txt", name) is not None, "许可文件路径无效")
    return ids


def validate_entry(value, source_ids):
    object_fields(value, ("id", "headword", "aliases", "readings", "senses", "sourceRefs"), ("character", "forms"))
    token(value["id"], "entry.id")
    text(value["headword"], "headword", 200)
    string_list(value["aliases"], "aliases")
    string_list(value["sourceRefs"], "sourceRefs")
    require(value["sourceRefs"] and set(value["sourceRefs"]) <= source_ids, "词条引用了未知来源或未注明来源")
    require(isinstance(value["readings"], list) and isinstance(value["senses"], list), "readings/senses 必须是数组")
    ids = set()
    for reading in value["readings"]:
        object_fields(reading, ("id", "scheme", "text"), ("region", "form"))
        token(reading["id"], "reading.id")
        require(reading["id"] not in ids, "读音 ID 重复")
        ids.add(reading["id"])
        require(isinstance(reading["scheme"], str) and reading["scheme"] in SCHEMES, "不支持的标音方式")
        text(reading["text"], "reading.text", 200)
        if "region" in reading:
            text(reading["region"], "reading.region", 50)
        if "form" in reading:
            text(reading["form"], "reading.form", 200)
            require(reading["form"] == value["headword"] or reading["form"] in value["aliases"], "读音对应词形不在词头或别名中")
    if "forms" in value:
        require(isinstance(value["forms"], list) and value["forms"], "forms 必须为非空数组")
        seen_forms = set()
        for form in value["forms"]:
            object_fields(form, ("text", "kinds"))
            text(form["text"], "form.text", 200)
            require(form["text"] in value["aliases"] and form["text"] not in seen_forms, "词形须为不重复的查询别名")
            string_list(form["kinds"], "form.kinds")
            require(form["kinds"] and set(form["kinds"]) <= {"plural", "past", "past-participle", "present-participle", "third-person", "comparative", "superlative"}, "未知词形类型")
            seen_forms.add(form["text"])
    sense_ids = set()
    for sense in value["senses"]:
        object_fields(sense, ("id", "readingIds", "gloss"), ("partOfSpeech",))
        token(sense["id"], "sense.id")
        require(sense["id"] not in sense_ids, "释义 ID 重复")
        sense_ids.add(sense["id"])
        string_list(sense["readingIds"], "readingIds")
        require(set(sense["readingIds"]) <= ids, "释义引用了不存在的读音")
        text(sense["gloss"], "gloss")
        if "partOfSpeech" in sense:
            text(sense["partOfSpeech"], "partOfSpeech", 50)
    if "character" in value:
        character = value["character"]
        object_fields(character, (), ("radical", "strokes", "structure", "simplified", "traditional"))
        require(len(value["headword"]) == 1 and bool(character), "单字资料仅允许用于一个 Unicode 码点的词头")
        for field in ("radical", "structure"):
            if field in character:
                text(character[field], field, 100)
        if "strokes" in character:
            integer(character["strokes"], "strokes")
        for field in ("simplified", "traditional"):
            if field in character:
                string_list(character[field], field)
                require(all(len(form) == 1 for form in character[field]), "单字简繁形式必须是单个 Unicode 码点")
    require(value["readings"] or value["senses"] or value.get("character"), "词条没有可展示内容")


def read_source(folder):
    root = Path(folder).resolve()
    manifest = load_json((root / "manifest.json").read_text(encoding="utf-8"))
    source_ids = validate_manifest(manifest)
    licenses = {}
    for source in manifest["sources"]:
        for name in source["licenseFiles"]:
            path = (root / name).resolve()
            require(path.is_relative_to(root), "许可文件位于词库目录之外")
            data = path.read_bytes()
            require(data and len(data) <= 1024 * 1024, "许可文件为空或过大")
            data.decode("utf-8")
            licenses[name] = data
    paths = sorted((root / "entries").glob("*.jsonl"))
    require(paths, "缺少 entries/*.jsonl")
    entries = {}
    for path in paths:
        require(path.resolve().is_relative_to(root), "条目文件位于词库目录之外")
        with path.open("rb") as stream:
            line_number = 0
            while raw := stream.readline(MAX_LINE_BYTES + 1):
                line_number += 1
                try:
                    require(len(raw) <= MAX_LINE_BYTES, "JSONL 单行超过 64 KiB")
                    require(raw.strip(), "JSONL 不允许空行")
                    value = load_json(raw.decode("utf-8"))
                    validate_entry(value, source_ids)
                    require(value["id"] not in entries, "跨文件词条 ID 重复")
                    entries[value["id"]] = value
                    require(len(entries) <= MAX_ENTRIES, "v1 单包不超过 50 万条")
                except (ValueError, TypeError, KeyError) as error:
                    raise FormatError(f"{path.name}:{line_number}: {error}") from error
    require(entries, "词库不能为空")
    return manifest, entries, licenses


def lookup_keys(entry):
    values = {entry["headword"], *entry["aliases"]}
    for field in ("simplified", "traditional"):
        values.update(entry.get("character", {}).get(field, []))
    values.update(r["text"] for r in entry["readings"] if r["scheme"] == "kana")
    return sorted({key_for(value) for value in values})


def build_database(path, manifest, entries):
    with closing(sqlite3.connect(path)) as db:
        db.execute(f"PRAGMA application_id={APPLICATION_ID}")
        db.execute(f"PRAGMA user_version={DATABASE_VERSION}")
        db.execute("PRAGMA foreign_keys=ON")
        db.executescript("""
            CREATE TABLE dictionary_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID;
            CREATE TABLE entries (entry_id TEXT PRIMARY KEY, headword TEXT NOT NULL, payload_json TEXT NOT NULL) WITHOUT ROWID;
            CREATE TABLE lookup_keys (lookup_key TEXT NOT NULL, entry_id TEXT NOT NULL REFERENCES entries(entry_id),
                PRIMARY KEY (lookup_key, entry_id)) WITHOUT ROWID;
        """)
        db.execute("INSERT INTO dictionary_meta VALUES (?,?)", ("manifest", json_bytes(manifest).decode().strip()))
        for entry_id, entry in sorted(entries.items()):
            db.execute("INSERT INTO entries VALUES (?,?,?)",
                       (entry_id, entry["headword"], json_bytes(entry).decode().strip()))
            db.executemany("INSERT INTO lookup_keys VALUES (?,?)", ((key, entry_id) for key in lookup_keys(entry)))
        db.commit()
        require(db.execute("PRAGMA integrity_check").fetchone()[0] == "ok", "SQLite 完整性校验失败")
        require(not db.execute("PRAGMA foreign_key_check").fetchall(), "SQLite 外键校验失败")


def build(folder, output):
    manifest, entries, licenses = read_source(folder)
    output = Path(output).resolve()
    root = Path(folder).resolve()
    require(not output.is_relative_to(root), "输出包不能放在维护源目录内")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="dictionary-", dir=output.parent) as temp:
        database = Path(temp) / "dictionary.sqlite"
        build_database(database, manifest, entries)
        files = {"dictionary.sqlite": database.read_bytes(), **licenses}
        release = {**manifest, "databaseVersion": DATABASE_VERSION, "entryCount": len(entries),
                   "files": {name: {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
                             for name, data in sorted(files.items())}}
        archive = Path(temp) / "release.dictpack"
        with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as package:
            for name, data in sorted({"manifest.json": json_bytes(release), **files}.items()):
                info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                info.external_attr = 0o100644 << 16
                package.writestr(info, data)
        archive.replace(output)
    return release


def main(argv=None):
    parser = argparse.ArgumentParser(description="轻量词库格式校验与发布工具（维护方使用）")
    sub = parser.add_subparsers(dest="command", required=True)
    validate = sub.add_parser("validate")
    validate.add_argument("source", type=Path)
    compile_command = sub.add_parser("build")
    compile_command.add_argument("source", type=Path)
    compile_command.add_argument("--output", required=True, type=Path)
    args = parser.parse_args(argv)
    try:
        if args.command == "validate":
            manifest, entries, _ = read_source(args.source)
            print(f"校验通过：{manifest['dictionaryId']}，{len(entries)} 条")
        else:
            manifest = build(args.source, args.output)
            print(f"已生成：{args.output}，{manifest['entryCount']} 条，数据版本 {manifest['dataVersion']}")
        return 0
    except (ValueError, TypeError, KeyError, OSError, sqlite3.Error) as error:
        print(f"词库处理失败：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
