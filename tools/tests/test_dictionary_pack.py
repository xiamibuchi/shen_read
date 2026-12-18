"""Format contracts: portable data, unambiguous relations, safe publication."""

import copy
import hashlib
import json
import shutil
import sqlite3
import sys
import tempfile
import unittest
import zipfile
from contextlib import closing
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_pack as pack

from dictionary_fixtures import create_fixtures


class DictionaryPackTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.examples = create_fixtures(self.root / "fixtures")

    def source_copy(self, pair="zh-zh"):
        return Path(shutil.copytree(self.examples / pair, self.root / pair))

    def save_entries(self, folder, entries):
        (folder / "entries" / "basic.jsonl").write_bytes(b"".join(pack.json_bytes(e) for e in entries))

    def unpack_database(self, output, folder):
        folder.mkdir()
        with zipfile.ZipFile(output) as archive:
            database = folder / "dictionary.sqlite"
            database.write_bytes(archive.read("dictionary.sqlite"))
        return database

    def test_four_directions_round_trip_with_licenses_and_hashes(self):
        for source in sorted(self.examples.iterdir()):
            with self.subTest(pair=source.name):
                manifest, entries, licenses = pack.read_source(source)
                output = self.root / (source.name + ".dictpack")
                release = pack.build(source, output)
                self.assertTrue(release["sampleData"])
                self.assertEqual(len(entries), release["entryCount"])
                with zipfile.ZipFile(output) as archive:
                    self.assertEqual(len(archive.namelist()), len(set(archive.namelist())))
                    self.assertEqual(set(archive.namelist()), {"manifest.json", *release["files"]})
                    self.assertEqual(release, json.loads(archive.read("manifest.json")))
                    for name, info in release["files"].items():
                        data = archive.read(name)
                        self.assertEqual(len(data), info["bytes"])
                        self.assertEqual(hashlib.sha256(data).hexdigest(), info["sha256"])
                    for name, data in licenses.items():
                        self.assertEqual(data, archive.read(name))
                database = self.unpack_database(output, self.root / source.name)
                with closing(sqlite3.connect(database.as_uri() + "?mode=ro", uri=True)) as db:
                    self.assertEqual(pack.APPLICATION_ID, db.execute("PRAGMA application_id").fetchone()[0])
                    self.assertEqual(pack.DATABASE_VERSION, db.execute("PRAGMA user_version").fetchone()[0])
                    stored = db.execute("SELECT value FROM dictionary_meta WHERE key='manifest'").fetchone()[0]
                    self.assertEqual(manifest, json.loads(stored))
                    restored = {key: json.loads(payload) for key, payload in db.execute("SELECT entry_id,payload_json FROM entries")}
                    self.assertEqual(entries, restored)
                    self.assertEqual("ok", db.execute("PRAGMA integrity_check").fetchone()[0])
                    self.assertEqual([], db.execute("PRAGMA foreign_key_check").fetchall())
                    with self.assertRaises(sqlite3.OperationalError):
                        db.execute("DELETE FROM entries")

    def test_lookup_preserves_polyphony_forms_kana_and_ambiguity(self):
        source = self.source_copy()
        manifest, entries, _ = pack.read_source(source)
        ambiguous = copy.deepcopy(entries["fa"])
        ambiguous["id"] = "fa.another-source"
        entries[ambiguous["id"]] = ambiguous
        database = self.root / "lookup.sqlite"
        pack.build_database(database, manifest, entries)
        with closing(sqlite3.connect(database.as_uri() + "?mode=ro", uri=True)) as db:
            for form in ("发", "發", "髮"):
                rows = db.execute("SELECT entry_id FROM lookup_keys WHERE lookup_key=? ORDER BY entry_id", (form,)).fetchall()
                self.assertEqual([("fa",), ("fa.another-source",)], rows)
            entry = json.loads(db.execute("SELECT payload_json FROM entries WHERE entry_id='zhong'").fetchone()[0])
            self.assertEqual(["zhong1", "zhong4"], [r["id"] for r in entry["readings"]])
            self.assertEqual([["zhong1"], ["zhong4"]], [s["readingIds"] for s in entry["senses"]])
        _, japanese, _ = pack.read_source(self.examples / "ja-zh")
        self.assertIn("てがみ", pack.lookup_keys(japanese["tegami"]))
        self.assertNotIn("テガミ", pack.lookup_keys(japanese["tegami"]))

    def test_stable_normalization_without_compatibility_folding(self):
        self.assertEqual("café", pack.key_for("\u3000CAFe\u0301\u00a0"))
        self.assertEqual("cafÉ", pack.key_for("CAFÉ"))
        self.assertEqual("Ａ", pack.key_for("Ａ"))
        self.assertEqual("İ", pack.key_for("İ"))
        self.assertEqual("發", pack.key_for("發"))

    def test_extension_character_and_many_to_many_reading_links(self):
        _, entries, _ = pack.read_source(self.examples / "zh-zh")
        entry = copy.deepcopy(entries["zhong"])
        entry["headword"] = "𠮷"
        entry["character"] = {"radical": "口", "strokes": 6}
        entry["senses"][0]["readingIds"] = ["zhong1", "zhong4"]
        entry["senses"][1]["readingIds"] = []
        pack.validate_entry(entry, {"example"})
        self.assertEqual(entry, pack.load_json(pack.json_bytes(entry)))
        entry["headword"] = "两个"
        with self.assertRaises(pack.FormatError):
            pack.validate_entry(entry, {"example"})

    def test_rejects_dangling_references_duplicates_and_invalid_fields(self):
        _, entries, _ = pack.read_source(self.examples / "zh-zh")
        original = entries["zhong"]
        cases = []
        for field, value in (("sourceRefs", ["missing"]), ("sourceRefs", []),
                             ("headword", " \u3000"), ("headword", "\ud800"), ("headword", "中\n"),
                             ("aliases", ["同", "同"]), ("unknown", 1)):
            entry = copy.deepcopy(original)
            entry[field] = value
            cases.append(entry)
        for target, field, value in (("senses", "readingIds", ["missing"]),
                                     ("senses", "partOfSpeech", None),
                                     ("readings", "scheme", []),
                                     ("readings", "region", None)):
            entry = copy.deepcopy(original)
            entry[target][0][field] = value
            cases.append(entry)
        for target in ("readings", "senses"):
            entry = copy.deepcopy(original)
            entry[target].append(copy.deepcopy(entry[target][0]))
            cases.append(entry)
        entry = copy.deepcopy(original)
        entry["character"]["strokes"] = True
        cases.append(entry)
        for number, entry in enumerate(cases):
            with self.subTest(case=number), self.assertRaises(pack.FormatError):
                pack.validate_entry(entry, {"example"})

    def test_rejects_unknown_versions_languages_and_license_paths(self):
        original, _, _ = pack.read_source(self.examples / "zh-zh")
        for field, value in (("formatVersion", 2), ("formatVersion", True), ("dataVersion", 0),
                             ("sourceLanguage", []), ("targetLanguage", "ja"), ("unexpected", 1)):
            manifest = copy.deepcopy(original)
            manifest[field] = value
            with self.subTest(field=field, value=value), self.assertRaises(pack.FormatError):
                pack.validate_manifest(manifest)
        for name in ("../outside.txt", "licenses/../outside.txt", "/licenses/a.txt", "licenses/nested/a.txt"):
            manifest = copy.deepcopy(original)
            manifest["sources"][0]["licenseFiles"] = [name]
            with self.subTest(name=name), self.assertRaises(pack.FormatError):
                pack.validate_manifest(manifest)

    def test_rejects_duplicate_ids_across_shards_with_line_context(self):
        source = self.source_copy()
        shutil.copyfile(source / "entries/basic.jsonl", source / "entries/second.jsonl")
        with self.assertRaisesRegex(pack.FormatError, "second.jsonl:1.*ID 重复"):
            pack.read_source(source)

    def test_rejects_duplicate_json_keys_nonfinite_numbers_and_blank_lines(self):
        for raw in ('{"id":"a","id":"b"}', '{"value":NaN}', '{"value":Infinity}'):
            with self.subTest(raw=raw), self.assertRaises(pack.FormatError):
                pack.load_json(raw)
        source = self.source_copy()
        with (source / "entries/basic.jsonl").open("ab") as stream:
            stream.write(b"\n")
        with self.assertRaisesRegex(pack.FormatError, "basic.jsonl:3"):
            pack.read_source(source)

    def test_rejects_oversized_line(self):
        source = self.source_copy()
        (source / "entries/basic.jsonl").write_bytes(b"x" * (pack.MAX_LINE_BYTES + 1))
        with self.assertRaisesRegex(pack.FormatError, "64 KiB"):
            pack.read_source(source)

    def test_failed_publication_keeps_existing_package(self):
        source = self.source_copy()
        output = self.root / "release.dictpack"
        pack.build(source, output)
        old_bytes = output.read_bytes()
        _, entries, _ = pack.read_source(source)
        entries["zhong"]["senses"][0]["readingIds"] = ["missing"]
        self.save_entries(source, entries.values())
        with self.assertRaises(pack.FormatError):
            pack.build(source, output)
        self.assertEqual(old_bytes, output.read_bytes())

    def test_new_full_package_can_remove_and_change_records(self):
        source = self.source_copy()
        output = self.root / "release.dictpack"
        pack.build(source, output)
        manifest, entries, _ = pack.read_source(source)
        manifest["dataVersion"] += 1
        (source / "manifest.json").write_bytes(pack.json_bytes(manifest))
        del entries["fa"]
        entries["zhong"]["senses"][0]["gloss"] = "修改后的格式示例。"
        self.save_entries(source, entries.values())
        result = pack.build(source, output)
        self.assertEqual(2, result["dataVersion"])
        self.assertEqual(1, result["entryCount"])
        database = self.unpack_database(output, self.root / "new-version")
        with closing(sqlite3.connect(database)) as db:
            rows = db.execute("SELECT payload_json FROM entries").fetchall()
        self.assertEqual([entries["zhong"]], [json.loads(row[0]) for row in rows])

    def test_reproducible_output_and_source_not_modified(self):
        source = self.source_copy()
        before = {str(p.relative_to(source)): p.read_bytes() for p in source.rglob("*") if p.is_file()}
        first, second = self.root / "a.dictpack", self.root / "b.dictpack"
        pack.build(source, first)
        pack.build(source, second)
        self.assertEqual(first.read_bytes(), second.read_bytes())
        self.assertEqual(before, {str(p.relative_to(source)): p.read_bytes() for p in source.rglob("*") if p.is_file()})
        with self.assertRaises(pack.FormatError):
            pack.build(source, source / "out.dictpack")


if __name__ == "__main__":
    unittest.main()
