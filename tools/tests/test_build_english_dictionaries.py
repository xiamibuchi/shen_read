import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import build_english_dictionaries as bilingual
import dictionary_pack as pack


def record(word, translation, phonetic="", exchange="", excluded=False):
    return {"word": word, "headword": word, "source": "ecdict", "isExcluded": excluded,
            "data": {"word": word, "translation": translation, "phonetic": phonetic, "exchange": exchange}}


class EnglishDictionaryTest(unittest.TestCase):
    def test_senses_and_legacy_phonetic_preserve_meaning_and_no_region_guess(self):
        row = record("book", r"n. 书, 书籍\nv. 登记, 预订", "buk", "s:books/d:booked/i:booking")
        entry = bilingual.make_entry(row)
        self.assertEqual(["书, 书籍", "登记, 预订"], [s["gloss"] for s in entry["senses"]])
        self.assertEqual(["n.", "v."], [s["partOfSpeech"] for s in entry["senses"]])
        self.assertEqual({"id": entry["readings"][0]["id"], "scheme": "phonetic", "text": "buk"}, entry["readings"][0])
        self.assertEqual(["booked", "booking", "books"], entry["aliases"])
        self.assertTrue(all(not s["readingIds"] for s in entry["senses"]))
        pack.validate_entry(entry, {"ecdict"})

    def test_inflected_lemma_and_absent_translation_are_not_guessed(self):
        entry = bilingual.make_entry(record("went", "v. 去", exchange="0:go/p:wrong"))
        self.assertEqual([], entry["aliases"])
        self.assertIsNone(bilingual.make_entry(record("book", "English only")))
        self.assertIsNone(bilingual.make_entry(record("book", "书", excluded=True)))


if __name__ == "__main__":
    unittest.main()
