"""Standards stay the master list: missing targets must survive every coverage join."""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources


class DictionaryCatalogTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.reference_dir = self.root / "references"
        self.reference_dir.mkdir()
        self.reference = self.reference_dir / "manifest.json"
        self.standard = {"format": "dictionary-common-reference", "formatVersion": 1, "sources": []}
        fixture = {
            "characters": [{"headword": "中", "level": 1}, {"headword": "生", "level": 2}, {"headword": "龘", "level": 3}],
            "words": [{"headword": "读书", "rank": 1}, {"headword": "学习", "rank": 2},
                      {"headword": "书籍", "rank": 3}, {"headword": "行", "rank": 4}],
        }
        for kind, rows in fixture.items():
            path = self.reference_dir / (kind + ".jsonl")
            path.write_bytes(b"".join(pack.json_bytes(row) for row in rows))
            self.standard["sources"].append({"id": "self-authored-" + kind, "kind": kind, "name": "Self-authored fixture",
                                              "version": "fixture-v1", "sourceUrl": "https://example.org/fixture", "status": "ready",
                                              "dataFile": path.name, "expectedRecords": len(rows), "sha256": sources.sha256_file(path)})
        self.save_standard()
        self.folder = self.root / "dictionary"
        (self.folder / "entries").mkdir(parents=True)
        manifest = {"format": "basic-dictionary", "formatVersion": 1, "dictionaryId": "fixture.zh-en",
                    "name": "Self-authored fixture", "dataVersion": 1, "sourceLanguage": "zh", "targetLanguage": "en",
                    "sources": [{"id": "fixture", "name": "Fixture", "license": "CC0-1.0", "attribution": "Self-authored",
                                 "licenseFiles": ["licenses/CC0.txt"]}]}
        (self.folder / "manifest.json").write_bytes(pack.json_bytes(manifest))
        self.words = [("中", []), ("中", []), ("書籍", ["书籍"]), ("读书", []), ("独孤", []), ("龘", [])]
        self.write_dictionary()

    def save_standard(self):
        self.reference.write_bytes(pack.json_bytes(self.standard))

    def write_dictionary(self):
        rows = [{"id": f"entry.{index}", "headword": word, "aliases": aliases, "readings": [],
                 "senses": [{"id": "sense.1", "readingIds": [], "gloss": "self-authored fixture"}], "sourceRefs": ["fixture"]}
                for index, (word, aliases) in enumerate(self.words)]
        (self.folder / "entries/part-0001.jsonl").write_bytes(b"".join(pack.json_bytes(row) for row in rows))

    def build(self, name="out"):
        output = self.root / name
        summary = catalog.build(self.folder, self.reference, output)
        targets = {row["headword"]: row for _, row in catalog.records(output / "targets.jsonl")}
        return summary, targets, output

    def test_missing_targets_remain_and_only_levels_one_two_and_multiword_targets_are_selected(self):
        summary, targets, output = self.build()
        self.assertEqual("complete", summary["status"])
        self.assertEqual({"中", "生", "读书", "学习", "书籍"}, set(targets))
        self.assertEqual({"status": "missing", "entryIds": []}, targets["生"]["coverage"])
        self.assertEqual("common-character", targets["生"]["category"])
        self.assertEqual(2, targets["生"]["standardRefs"][0]["level"])
        self.assertEqual(["entry.0", "entry.1"], targets["中"]["coverage"]["entryIds"])
        self.assertEqual(["entry.2"], targets["书籍"]["coverage"]["entryIds"])
        self.assertEqual({"生", "学习"}, {row["headword"] for _, row in catalog.records(output / "missing.jsonl")})
        self.assertEqual({"entries": 6, "common-character": 2, "common-word": 2, "extension": 2, "unclassified": 0,
                          "targets": 5, "matchedTargets": 3, "missingTargets": 2}, summary["counts"])
        self.assertNotIn("senses", targets["学习"])

    def test_later_supplement_or_removal_changes_coverage_not_target_membership(self):
        _, before, _ = self.build("before")
        self.words = [("生", []), ("学习", []), ("读书", [])]
        self.write_dictionary()
        _, after, _ = self.build("after")
        self.assertEqual(set(before), set(after))
        self.assertEqual("matched", after["生"]["coverage"]["status"])
        self.assertEqual("matched", after["学习"]["coverage"]["status"])
        self.assertEqual("missing", after["中"]["coverage"]["status"])

    def test_missing_word_list_does_not_turn_unknown_words_into_extensions(self):
        self.standard["sources"][1]["status"] = "pending"
        self.save_standard()
        summary, targets, _ = self.build()
        self.assertEqual("incomplete-references", summary["status"])
        self.assertEqual(3, summary["counts"]["unclassified"])
        self.assertEqual(1, summary["counts"]["extension"])
        self.assertEqual({"中", "生"}, set(targets))

    def test_no_reference_data_publishes_nothing(self):
        for source in self.standard["sources"]:
            source["status"] = "pending"
        self.save_standard()
        with self.assertRaisesRegex(ValueError, "均未就绪"):
            self.build()
        self.assertFalse((self.root / "out").exists())

    def test_incomplete_or_changed_reference_data_publishes_nothing(self):
        self.standard["sources"][1]["expectedRecords"] += 1
        self.save_standard()
        with self.assertRaisesRegex(ValueError, "记录数不符"):
            self.build("partial")
        self.assertFalse((self.root / "partial").exists())
        self.standard["sources"][1]["expectedRecords"] -= 1
        (self.reference_dir / "words.jsonl").write_text("changed", encoding="utf-8")
        self.save_standard()
        with self.assertRaisesRegex(ValueError, "散列"):
            self.build("hash")
        self.assertFalse((self.root / "hash").exists())

    def test_existing_output_and_source_are_preserved(self):
        self.build()
        marker = self.root / "out/keep.txt"
        marker.write_text("keep", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "已存在"):
            self.build()
        self.assertEqual("keep", marker.read_text(encoding="utf-8"))
        with self.assertRaisesRegex(ValueError, "重叠"):
            catalog.build(self.folder, self.reference, self.folder / "classification")


if __name__ == "__main__":
    unittest.main()
