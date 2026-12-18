import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import prune_dictionary_process_records as prune


class ProcessPruneTest(unittest.TestCase):
    def test_page_attribution_and_pronunciation_notes_survive(self):
        row={"entryId":"entry.a","language":"zh","title":"字","url":"https://zh.wiktionary.org/wiki/字",
             "pronunciationNotes":[{"raw_tags":["注音说明"]}],"line":42,"recordSha256":"hash",
             "readingIds":["r_a"],"senseIds":["s_a"],"omittedSenses":[{"reason":"placeholder"}]}
        result=prune.trim_source_record(row)
        self.assertEqual({"entryId","language","title","url","pronunciationNotes"},set(result))
        self.assertEqual(row["pronunciationNotes"],result["pronunciationNotes"])
        self.assertIn("line",row)

    def test_cleanup_cannot_escape_maintenance_directory(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            with self.assertRaisesRegex(ValueError,"越界"):prune.safe_target(root,"../outside")
            with self.assertRaisesRegex(ValueError,"越界"):prune.safe_target(root,".")


if __name__=="__main__":unittest.main()
