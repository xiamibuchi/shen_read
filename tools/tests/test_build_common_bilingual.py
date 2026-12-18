import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import build_common_bilingual as common
import dictionary_pack as pack


class CommonBilingualTest(unittest.TestCase):
    def test_compaction_preserves_readings_senses_and_aliases(self):
        entry = {"id": "entry.long", "headword": "书", "aliases": ["書"], "sourceRefs": ["cc-cedict"],
                 "readings": [{"id": "r_long", "scheme": "pinyin", "text": "shū"}],
                 "senses": [{"id": "sense.long", "readingIds": ["r_long"], "gloss": "book"}]}
        result = common.compact(entry)
        self.assertEqual(entry["headword"], result["headword"])
        self.assertEqual(entry["aliases"], result["aliases"])
        self.assertEqual("shū", result["readings"][0]["text"])
        self.assertEqual("book", result["senses"][0]["gloss"])
        self.assertEqual([result["readings"][0]["id"]], result["senses"][0]["readingIds"])
        self.assertEqual("entry.long", entry["id"])
        pack.validate_entry(result, {"cc-cedict"})


if __name__ == "__main__":
    unittest.main()
