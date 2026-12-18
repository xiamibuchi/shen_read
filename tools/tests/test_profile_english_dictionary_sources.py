import csv
import gzip
import sqlite3
import sys
import tempfile
import unittest
from contextlib import closing
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import profile_english_dictionary_sources as profile


class ProfileTest(unittest.TestCase):
    def test_counts_duplicate_headwords_and_numeric_missing_values(self):
        with tempfile.TemporaryDirectory() as tmp, closing(sqlite3.connect(":memory:")) as db:
            path = Path(tmp) / "fixture.csv"
            fields = ["word", "phonetic", "definition", "translation", "pos", "collins", "oxford", "tag", "bnc", "frq", "exchange"]
            with path.open("w", encoding="utf8", newline="") as f:
                writer = csv.DictWriter(f, fieldnames=fields)
                writer.writeheader()
                writer.writerow({"word": "book", "translation": "书", "phonetic": "bʊk", "oxford": "1", "bnc": "0"})
                writer.writerow({"word": "book", "translation": "book", "oxford": "0", "bnc": "100"})
            result = profile.ecdict(path, db)
            self.assertEqual((2, 1, 1), (result["rows"], result["uniqueHeadwords"], result["duplicateExtraRows"]))
            self.assertEqual(1, result["fields"]["oxford"]["count"])
            self.assertEqual(1, result["fields"]["bnc"]["count"])
            self.assertEqual(1, result["translationContainsHan"]["count"])

    def test_cedict_distinguishes_plain_words_and_descriptive_glosses(self):
        with tempfile.TemporaryDirectory() as tmp, closing(sqlite3.connect(":memory:")) as db:
            path = Path(tmp) / "fixture.gz"
            with gzip.open(path, "wt", encoding="utf8") as f:
                f.write("書 书 [shu1] /book/letter of credit/\n")
                f.write("書 书 [shu4] /see 書|书[shu1]/\n")
            result = profile.cedict(path, db)
            self.assertEqual(2, result["rows"])
            self.assertEqual(1, result["uniqueSimplifiedHeadwords"])
            self.assertEqual(1, result["simpleEnglishGlosses"])
            self.assertEqual(1, result["nonRedirectGloss"]["count"])


if __name__ == "__main__":
    unittest.main()
