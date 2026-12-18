import json
import sqlite3
import sys
import tempfile
import unittest
import zipfile
from contextlib import closing
from pathlib import Path

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import dictionary_workspace as w
import dictionary_pack as pack
import dictionary_sources as sources


class DictionaryWorkspaceTest(unittest.TestCase):
    def test_independent_build_aliases_flags_and_reading_relations(self):
        with tempfile.TemporaryDirectory() as t:
            root=Path(t);data=root/"data";folder=data/"dictionaries/en-zh"
            (folder/"licenses").mkdir(parents=True)
            (folder/"licenses/TEST.txt").write_text("Self-authored test",encoding="utf8")
            spec={"format":"basic-dictionary","formatVersion":1,"dictionaryId":"test.en-zh","name":"测试","dataVersion":1,
                "sourceLanguage":"en","targetLanguage":"zh","sources":[{"id":"test","name":"test","license":"CC0-1.0","attribution":"Self-authored","licenseFiles":["licenses/TEST.txt"]}]}
            sources.write_json(folder/"manifest.json",spec)
            entry={"id":"entry."+"a"*32,"headword":"cafe","aliases":["café"],"readings":[{"id":"reading."+"b"*32,"scheme":"phonetic","text":"kafe"}],
                "senses":[{"id":"sense."+"c"*32,"gloss":"咖啡馆","readingIds":["reading."+"b"*32]}],"sourceRefs":["test"]}
            excluded={**entry,"id":"other","headword":"unauthorize","aliases":[]}
            w.write_records(folder/"entries/part-0001.jsonl.gz",[{"entry":entry,"isExcluded":False},{"entry":excluded,"isExcluded":True}])
            sources.write_json(data/"manifest.json",{"dictionaries":{"en-zh":{"path":"dictionaries/en-zh"}},"files":{}})
            w.refresh(data)
            self.assertTrue(w.verify(data)["verified"])
            with self.assertRaisesRegex(ValueError,"维护主目录"):w.archive(data,data/"backup.zip")
            result=w.build(data,root/"release",4)
            self.assertEqual(1,result["dictionaries"]["en-zh"]["entries"])
            self.assertEqual(1,result["dictionaries"]["en-zh"]["omitted"])
            with zipfile.ZipFile(root/"release/en-zh.dictpack") as z:z.extract("dictionary.sqlite",root/"check")
            with closing(sqlite3.connect(root/"check/dictionary.sqlite")) as db:
                payload=db.execute("SELECT e.payload_json FROM lookup_keys k JOIN entries e ON e.entry_id=k.entry_id WHERE k.lookup_key='café'").fetchone()[0]
                generated=json.loads(payload)
                self.assertEqual(generated["readings"][0]["id"],generated["senses"][0]["readingIds"][0])
                self.assertEqual("咖啡馆",generated["senses"][0]["gloss"])
                self.assertEqual(0,db.execute("SELECT count(*) FROM lookup_keys WHERE lookup_key='unauthorize'").fetchone()[0])
            self.assertEqual("cafe",w.find(data,"en-zh","café")["matches"][0]["entry"]["headword"])
            w.archive(data,root/"maintenance.source.zip")
            with zipfile.ZipFile(root/"maintenance.source.zip") as z:z.extractall(root/"restored")
            self.assertTrue(w.verify(root/"restored")["verified"])
            edit=root/"entry.json";sources.write_json(edit,excluded)
            self.assertTrue(w.update(data,"en-zh",edit,None)["isExcluded"])
            self.assertFalse(w.update(data,"en-zh",edit,False)["isExcluded"])

    def test_corrupt_data_is_rejected_before_build(self):
        with tempfile.TemporaryDirectory() as t:
            data=Path(t);(data/"file.txt").write_text("a",encoding="utf8")
            sources.write_json(data/"manifest.json",{"dictionaries":{},"files":{}});w.refresh(data)
            (data/"file.txt").write_text("b",encoding="utf8")
            with self.assertRaisesRegex(ValueError,"校验失败"):w.verify(data)

    def test_source_shard_metadata_refresh_and_stale_detection(self):
        with tempfile.TemporaryDirectory() as t:
            data=Path(t)
            path=data/'sources/test/records/part-0001.jsonl.gz'
            w.write_records(path,[{'source':'test','value':'old'}])
            sources.write_json(data/'manifest.json',{'dictionaries':{},'sources':{'test':{}},'files':{}})
            first=w.refresh(data)
            self.assertTrue(w.verify(data)['verified'])
            w.write_records(path,[{'source':'test','value':'new value'}])
            refreshed=w.refresh(data)
            self.assertNotEqual(first['sources']['test']['shards'],refreshed['sources']['test']['shards'])
            self.assertTrue(w.verify(data)['verified'])
            refreshed['sources']['test']['shards']=first['sources']['test']['shards']
            sources.write_json(data/'manifest.json',refreshed)
            with self.assertRaisesRegex(ValueError,'来源分片元数据'):w.verify(data)


if __name__=="__main__":unittest.main()
