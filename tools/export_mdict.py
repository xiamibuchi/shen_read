"""Export the three Basic Dictionary SQLite packs as standalone UTF-8 MDict 2.0 files."""

import argparse
from contextlib import closing
import hashlib
import html
import itertools
import json
import shutil
import sqlite3
import struct
import tempfile
import zipfile
import zlib
from pathlib import Path
from urllib.parse import urlsplit

BLOCK = 64 * 1024
DICTIONARIES = {"zh-zh": "汉汉", "zh-en": "汉英", "en-zh": "英汉"}


def integers(*values):
    return struct.pack(">" + "Q" * len(values), *values)


def compress(data):
    return b"\x02\x00\x00\x00" + struct.pack(">I", zlib.adler32(data)) + zlib.compress(data)


def write_mdx(path, entries, title, description=None):
    header = (
        '<Dictionary GeneratedByEngineVersion="2.0" RequiredEngineVersion="2.0"'
        ' Encrypted="0" Encoding="UTF-8" Format="Html" KeyCaseSensitive="No"'
        f' StripKey="No" Title="{html.escape(title)}" Description="{html.escape(description or title)}"/>\0'
    ).encode("utf-16le")
    key_index, record_index = bytearray(), bytearray()
    keys, records = bytearray(), bytearray()
    word_count = key_count = key_blocks = total = 0
    first_key = last_key = b""
    with tempfile.TemporaryFile() as key_file, tempfile.TemporaryFile() as record_file:
        def flush_keys():
            nonlocal key_blocks
            payload = compress(keys)
            key_file.write(payload)
            key_index.extend(integers(key_count))
            for key in (first_key, last_key):
                key_index.extend(struct.pack(">H", len(key)) + key + b"\0")
            key_index.extend(integers(len(payload), len(keys)))
            keys.clear()
            key_blocks += 1

        def flush_records():
            payload = compress(records)
            record_file.write(payload)
            record_index.extend(integers(len(payload), len(records)))
            records.clear()

        for word, definition in entries:
            key = word.encode("utf-8")
            value = definition.encode("utf-8") + b"\0"
            if keys and len(keys) + len(key) + 9 > BLOCK:
                flush_keys()
                key_count = 0
            if records and len(records) + len(value) > BLOCK:
                flush_records()
            if not keys:
                first_key = key
            last_key = key
            keys.extend(integers(total) + key + b"\0")
            records.extend(value)
            word_count += 1
            key_count += 1
            total += len(value)
        if not word_count:
            raise ValueError("Cannot export an empty dictionary")
        flush_keys()
        flush_records()
        compressed_index = compress(key_index)
        dimensions = integers(key_blocks, word_count, len(key_index), len(compressed_index), key_file.tell())
        with path.open("wb") as out:
            out.write(struct.pack(">I", len(header)) + header + struct.pack("<I", zlib.adler32(header)))
            out.write(dimensions + struct.pack(">I", zlib.adler32(dimensions)) + compressed_index)
            key_file.seek(0)
            shutil.copyfileobj(key_file, out)
            out.write(integers(len(record_index) // 16, word_count, len(record_index), record_file.tell()))
            out.write(record_index)
            record_file.seek(0)
            shutil.copyfileobj(record_file, out)


def record(payload):
    entry = json.loads(payload)
    encode = html.escape
    headword = entry["headword"]
    parts = ['<div class="shenread-entry">', f'<b class="shenread-headword">{encode(headword)}</b>']
    for reading in entry["readings"]:
        if reading.get("form", headword) == headword:
            parts.append(f'<div class="shenread-reading">{encode(reading["text"])}</div>')
    for meaning in entry["senses"]:
        sense = "  ".join(filter(None, (meaning.get("partOfSpeech"), meaning["gloss"])))
        parts.append(f'<div class="shenread-sense">{encode(sense)}</div>')
    return "".join(parts) + "</div>"


def entries(database):
    rows = database.execute(
        "SELECT k.lookup_key, e.payload_json FROM lookup_keys k JOIN entries e ON e.entry_id=k.entry_id "
        "ORDER BY k.lookup_key, e.entry_id"
    )
    for word, matches in itertools.groupby(rows, key=lambda row: row[0]):
        yield word, "<hr>".join(record(payload) for _, payload in matches)


def export(source, output, base_url, version, previous_index):
    output.mkdir(parents=True, exist_ok=True)
    index = {"formatVersion": 1, "dictionaries": []}
    if previous_index:
        index["dictionaries"] = json.loads(previous_index.read_text(encoding="utf-8"))["dictionaries"]
    old = {(row["id"], row["version"]): row for row in index["dictionaries"]}
    for identifier, title in DICTIONARIES.items():
        with tempfile.TemporaryDirectory() as temporary, zipfile.ZipFile(source / f"{identifier}.dictpack") as pack:
            manifest = json.loads(pack.read("manifest.json"))
            data_version = version or manifest["dataVersion"]
            if any(row["id"] == identifier and row["version"] > data_version for row in old.values()):
                raise ValueError(f"{identifier}: data version would go backwards")
            name = f"{identifier}-v{data_version}"
            target = output / f"{name}.mdx"
            sqlite_path = Path(temporary) / "dictionary.sqlite"
            with pack.open("dictionary.sqlite") as database, sqlite_path.open("wb") as out:
                shutil.copyfileobj(database, out)
            with closing(sqlite3.connect(sqlite_path.as_uri() + "?mode=ro", uri=True)) as database:
                write_mdx(target, entries(database), f"神羊阅读·{title}", f"神羊阅读·{title} v{data_version}")
            with zipfile.ZipFile(output / f"{name}-licenses.zip", "w", zipfile.ZIP_DEFLATED) as licenses:
                for item in pack.infolist():
                    if item.filename == "manifest.json" or item.filename.startswith("licenses/"):
                        licenses.writestr(zipfile.ZipInfo(item.filename), pack.read(item), zipfile.ZIP_DEFLATED)
            with target.open("rb") as stream:
                sha256 = hashlib.file_digest(stream, "sha256").hexdigest()
            row = {
                "id": identifier, "version": data_version, "bytes": target.stat().st_size,
                "sha256": sha256, "url": f"{base_url}/{target.name}",
                "licenseUrl": f"{base_url}/{name}-licenses.zip",
            }
            preceding = old.get((identifier, data_version))
            if preceding and preceding["sha256"] != sha256:
                raise ValueError(f"{identifier}: increment the version to change its contents")
            old[(identifier, data_version)] = row
    index["dictionaries"] = sorted(old.values(), key=lambda row: (row["id"], row["version"]))
    (output / "index.json").write_text(json.dumps(index, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=Path("dictionaries/seed"))
    parser.add_argument("--output", type=Path, default=Path("build/dictionaries/mdict"))
    parser.add_argument("--previous-index", type=Path)
    parser.add_argument("--data-version", type=int)
    parser.add_argument("--base-url", required=True)
    args = parser.parse_args()
    url = urlsplit(args.base_url)
    if url.scheme != "https" or not url.hostname or url.query or url.fragment:
        parser.error("--base-url must be an HTTPS directory URL")
    if args.data_version is not None and args.data_version < 1:
        parser.error("--data-version must be positive")
    export(args.source, args.output, args.base_url.rstrip("/"), args.data_version, args.previous_index)


if __name__ == "__main__":
    main()
