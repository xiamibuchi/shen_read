"""Migration verification must reject data loss even with updated file checksums."""

import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import convert_cedict as converter
import dictionary_pack as pack
import dictionary_sources as sources
import verify_cedict_update as migration


class VerifyMigrationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root / "fixture.txt"
        header = ("#! version=1\n#! charset=UTF-8\n#! format=ts\n"
                  f"#! license={converter.LICENSE_URL}\n#! entries=3\n")
        self.source.write_text(header + "甲 丙 [bing3] /fixture/\n乙 丙 [bing3] /fixture/\n參 参 [can1] /see 乙|丙[bing3]/\n", encoding="utf-8")
        self.after = self.root / "after"
        converter.convert(self.source, self.after, 2, bootstrap_merges=True)
        self.before = self.root / "before"
        (self.before / "entries").mkdir(parents=True)
        (self.before / "provenance").mkdir()
        shutil.copytree(self.after / "licenses", self.before / "licenses")
        def old_entry(traditional, simplified, pinyin, gloss):
            reading = converter.stable_id("reading", pinyin)
            return {"id": converter.stable_id("entry", traditional, simplified), "headword": simplified,
                    "aliases": [traditional], "sourceRefs": ["cc-cedict"],
                    "readings": [{"id": reading, "scheme": "pinyin", "text": converter.marked_pinyin(pinyin)}],
                    "senses": [{"id": converter.stable_id("sense", reading, gloss), "readingIds": [reading], "gloss": gloss}],
                    "character": {"simplified": [simplified], "traditional": [traditional]}}
        old = [old_entry("甲", "丙", "bing3", "fixture"), old_entry("乙", "丙", "bing3", "fixture"),
               old_entry("參", "参", "can1", "see 乙|丙[bing3]")]
        (self.before / "entries/part-0001.jsonl").write_bytes(b"".join(pack.json_bytes(e) for e in old))
        sources.write_json(self.before / "manifest.json", converter.make_manifest(1, "fixture", sources.sha256_file(self.source)))
        sources.write_json(self.before / "provenance/source.json", {"source": {"sha256": sources.sha256_file(self.source)}})
        ref = {"entryId": old[2]["id"], "senseId": old[2]["senses"][0]["id"], "traditional": "乙", "simplified": "丙",
               "targetReadingId": old[1]["readings"][0]["id"], "targetEntryIds": [old[1]["id"]]}
        (self.before / "provenance/references.jsonl").write_bytes(pack.json_bytes(ref))
        self.checksums(self.before)

    def checksums(self, folder):
        files = {p.relative_to(folder).as_posix(): {"bytes": p.stat().st_size, "sha256": sources.sha256_file(p)}
                 for p in folder.rglob("*") if p.is_file() and p.name != "checksums.json"}
        sources.write_json(folder / "checksums.json", {"algorithm": "sha256", "files": files})

    def verify(self):
        return migration.verify(self.before, self.after, self.source, self.root / "report.json")

    def test_valid_alias_and_id_migration(self):
        result = self.verify()
        self.assertEqual("passed", result["status"])
        self.assertEqual(3, result["counts"]["checkedEntryMigrations"])
        self.assertEqual(1, result["counts"]["redirectedEntries"])

    def test_lost_alias_is_rejected_even_with_valid_checksums(self):
        path = self.after / "entries/part-0001.jsonl"
        entries = list(migration.lines(path))
        merged = next(e for e in entries if e["headword"] == "丙")
        merged["aliases"].remove("乙")
        merged["character"]["traditional"].remove("乙")
        path.write_bytes(b"".join(pack.json_bytes(e) for e in entries))
        self.checksums(self.after)
        with self.assertRaisesRegex(ValueError, "查询入口丢失"):
            self.verify()

    def test_changed_sense_identity_is_rejected(self):
        path = self.after / "entries/part-0001.jsonl"
        entries = list(migration.lines(path))
        entries[0]["senses"][0]["id"] = "sense.changed"
        path.write_bytes(b"".join(pack.json_bytes(e) for e in entries))
        self.checksums(self.after)
        with self.assertRaisesRegex(ValueError, "稳定 ID"):
            self.verify()

    def test_dangling_reference_is_rejected(self):
        path = self.after / "provenance/references.jsonl"
        refs = list(migration.lines(path))
        refs[0]["targetEntryIds"] = ["entry.missing"]
        path.write_bytes(b"".join(pack.json_bytes(ref) for ref in refs))
        self.checksums(self.after)
        with self.assertRaisesRegex(ValueError, "引用目标"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
