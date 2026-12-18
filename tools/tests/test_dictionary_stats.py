"""Counting contracts: Unicode scalars, repeated headwords, and bounded JSONL."""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_pack as pack
import dictionary_stats as statistics


class DictionaryStatsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.folder = self.root / "dictionary"
        (self.folder / "entries").mkdir(parents=True)
        manifest = {"format": "basic-dictionary", "formatVersion": 1, "dictionaryId": "fixture.zh-en",
                    "name": "Self-authored fixture", "dataVersion": 1, "sourceLanguage": "zh", "targetLanguage": "en",
                    "sources": [{"id": "fixture", "name": "Fixture", "license": "CC0-1.0", "attribution": "Self-authored",
                                 "licenseFiles": ["licenses/CC0.txt"]}]}
        (self.folder / "manifest.json").write_bytes(pack.json_bytes(manifest))
        self.report = self.root / "report.json"

    def entry(self, word, index):
        return {"id": f"entry.{index}", "headword": word, "aliases": ["别名"], "readings": [],
                "senses": [{"id": "sense.1", "readingIds": [], "gloss": "self-authored fixture"}], "sourceRefs": ["fixture"]}

    def write(self, words):
        (self.folder / "entries/part-0001.jsonl").write_bytes(
            b"".join(pack.json_bytes(self.entry(word, index)) for index, word in enumerate(words)))

    def test_unicode_characters_distinct_words_and_aliases_are_separate(self):
        self.write(["中", "中", "\U00020000", "A", "7", "。", "+", "〇", "苹果", "苹果", "一二三", "e\u0301"])
        result = statistics.stats(self.folder, self.report)
        self.assertEqual({"entries": 12, "singleCharacterEntries": 8, "multiCharacterEntries": 4,
                          "distinctHeadwords": 10, "distinctSingleCharacterHeadwords": 7,
                          "distinctMultiCharacterHeadwords": 3}, result["counts"])
        self.assertEqual({"entries": 4, "distinctHeadwords": 3}, result["singleCharacterKinds"]["han"])
        self.assertEqual([1, 2, 3], [row["codePoints"] for row in result["lengthDistribution"]])
        self.assertEqual(result, json.loads(self.report.read_text(encoding="utf-8")))

    def test_absent_single_or_multiple_category_counts_as_zero(self):
        for words, single, multiple in ((["苹果"], 0, 1), (["中"], 1, 0)):
            self.write(words)
            counts = statistics.stats(self.folder, self.report)["counts"]
            self.assertEqual((single, multiple), (counts["singleCharacterEntries"], counts["multiCharacterEntries"]))

    def test_repeated_id_in_another_shard_is_rejected_and_report_preserved(self):
        self.write(["中"])
        self.report.write_text("keep", encoding="utf-8")
        (self.folder / "entries/part-0002.jsonl").write_bytes(pack.json_bytes(self.entry("另", 0)))
        with self.assertRaisesRegex(ValueError, "词条 ID 重复"):
            statistics.stats(self.folder, self.report)
        self.assertEqual("keep", self.report.read_text(encoding="utf-8"))

    def test_report_cannot_modify_source_and_bad_lines_are_rejected(self):
        self.write(["中"])
        with self.assertRaisesRegex(ValueError, "不能写入"):
            statistics.stats(self.folder, self.folder / "report.json")
        path = self.folder / "entries/part-0001.jsonl"
        for content in (b"\n", b"x" * (pack.MAX_LINE_BYTES + 1) + b"\n", b'{"id":"broken"}\n', b""):
            path.write_bytes(content)
            with self.assertRaises(ValueError):
                statistics.stats(self.folder, self.report)


if __name__ == "__main__":
    unittest.main()
