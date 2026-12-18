import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import build_english_dictionaries as b
import merge_english_inflections as m


def entry(word, translation, reading="", exchange=""):
    return b.make_entry({"word": word, "headword": word, "isExcluded": False,
                         "data": {"word": word, "translation": translation, "phonetic": reading, "exchange": exchange}})


class InflectionMergeTest(unittest.TestCase):
    def test_pure_form_keeps_specific_pronunciation_and_kind(self):
        base = entry("go", "v. 去", "gou", "p:went/i:going")
        form = entry("went", "go的过去式", "went", "0:go/1:p")
        self.assertEqual("只有词形说明", m.merge_reason(base, form))
        result = m.merge_entry(base, [(form, ["past"], "只有词形说明")])
        self.assertEqual([{"text": "went", "kinds": ["past"]}], result["forms"])
        self.assertEqual("went", result["readings"][1]["form"])
        self.assertEqual("went", result["readings"][1]["text"])
        self.assertEqual("去", result["senses"][0]["gloss"])

    def test_distinct_meanings_are_never_treated_as_inflection_only(self):
        self.assertIsNone(m.merge_reason(entry("good", "a. 好的"), entry("goods", "n. 商品")))
        self.assertIsNone(m.merge_reason(entry("read", "v. 阅读"), entry("reading", "n. 阅读, 读物")))
        self.assertIsNone(m.merge_reason(entry("book", "n. 书"), entry("books", "n. 书评；书籍（book的复数）")))

    def test_subset_is_only_valid_when_every_gloss_and_pos_match(self):
        self.assertEqual("完全相同的释义", m.merge_reason(entry("book", r"n. 书\nv. 预订"), entry("books", "n. 书")))
        self.assertIsNone(m.merge_reason(entry("book", "n. 书"), entry("books", "v. 书")))


if __name__ == "__main__":
    unittest.main()
