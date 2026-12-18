import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_sources as sources
import dictionary_workspace as workspace
import verify_dictionary_release as release_check
from retain_final_dictionaries import final_rows


class FinalDictionaryTest(unittest.TestCase):
    def entry(self):
        return {'id':'book','headword':'book','aliases':['books'],
                'readings':[{'id':'r_book','scheme':'phonetic','text':'bʊk'}],
                'senses':[{'id':'s_book','gloss':'书','readingIds':['r_book']}], 'sourceRefs':['test']}

    def test_filter_excluded_before_dropping_flags_and_sources(self):
        entry=self.entry()
        rows=[{'entry':entry,'isExcluded':False,'sources':['test'],'reviewStatus':'reviewed'},
              {'entry':{**entry,'id':'excluded'},'isExcluded':True},
              {'entry':{**entry,'id':'empty','senses':[]},'isExcluded':False}]
        self.assertEqual([{'entry':entry}],list(final_rows(rows)))
        self.assertTrue(rows[1]['isExcluded'])

    def test_final_only_update_delete_and_build(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); data=root/'data'; folder=data/'dictionaries/en-zh'
            (folder/'licenses').mkdir(parents=True)
            (folder/'licenses/TEST.txt').write_text('Test data',encoding='utf8')
            spec={'format':'basic-dictionary','formatVersion':1,'dictionaryId':'test.en-zh',
                  'name':'测试','dataVersion':1,'sourceLanguage':'en','targetLanguage':'zh',
                  'sources':[{'id':'test','name':'test','license':'CC0-1.0','attribution':'Test',
                              'licenseFiles':['licenses/TEST.txt']}]}
            sources.write_json(folder/'manifest.json',spec)
            workspace.write_records(folder/'entries/part-0001.jsonl.gz',[{'entry':self.entry()}])
            sources.write_json(data/'manifest.json',{'maintenanceProfile':'final-dictionaries-only',
                              'dictionaries':{'en-zh':{'path':'dictionaries/en-zh'}},'files':{}})
            workspace.refresh(data)
            self.assertTrue(workspace.verify(data)['verified'])
            output=root/'release'; workspace.build(data,output,1)
            self.assertFalse((output/'provenance').exists())
            self.assertTrue(release_check.verify(data,output)['verified'])
            edit=root/'edit.json'; sources.write_json(edit,self.entry())
            self.assertFalse(workspace.update(data,'en-zh',edit,None)['removed'])
            rows=list(workspace.records(folder/'entries/part-0001.jsonl.gz'))
            self.assertEqual([{'entry':self.entry()}],rows)
            self.assertTrue(workspace.update(data,'en-zh',edit,True)['removed'])
            self.assertEqual([],list(workspace.records(folder/'entries/part-0001.jsonl.gz')))
            self.assertTrue(workspace.verify(data)['verified'])


if __name__=='__main__':unittest.main()
