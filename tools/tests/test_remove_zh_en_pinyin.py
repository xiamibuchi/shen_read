import copy
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from remove_zh_en_pinyin import remove_pinyin


class RemoveChineseEnglishPinyinTest(unittest.TestCase):
    def test_removes_only_pinyin_and_its_references(self):
        row = {"entry": {"readings": [{"id": "p", "scheme": "pinyin", "text": "zhǐ"},
                                      {"id": "i", "scheme": "ipa", "text": "x"}],
                         "senses": [{"gloss": "example [zhi3]", "readingIds": ["p", "i"]}]}}
        self.assertEqual(1, remove_pinyin(row))
        self.assertEqual([{"id": "i", "scheme": "ipa", "text": "x"}], row["entry"]["readings"])
        self.assertEqual({"gloss": "example [zhi3]", "readingIds": ["i"]}, row["entry"]["senses"][0])
        unchanged = copy.deepcopy(row)
        self.assertEqual(0, remove_pinyin(row))
        self.assertEqual(unchanged, row)


if __name__ == "__main__":
    unittest.main()
