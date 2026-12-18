import copy
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_source_fields as codec
import dictionary_workspace as workspace


class SourceFieldsTest(unittest.TestCase):
    def record(self):
        data = dict.fromkeys(codec.ECDICT_FIELDS, '')
        data.update(word='book', phonetic='bʊk', translation='n. 书\\nv. 预订', bnc='12')
        return {'source': 'ecdict', 'headword': 'book', 'word': 'book', 'data': data,
                'isExcluded': True, 'reviewStatus': 'ignored-by-user',
                'entry': {'headword': 'book', 'readings': [{'scheme': 'phonetic', 'text': 'bʊk'}],
                          'senses': [{'partOfSpeech': 'n.', 'gloss': '书'},
                                     {'partOfSpeech': 'v.', 'gloss': '预订'}]}}

    def test_duplicates_round_trip_and_keep_flags(self):
        original = self.record(); snapshot = copy.deepcopy(original)
        compact = codec.compact(original)
        self.assertNotIn('translation', compact['data'])
        self.assertNotIn('phonetic', compact['data'])
        self.assertNotIn('headword', compact)
        self.assertEqual({'bnc': '12'}, compact['data'])
        self.assertEqual(codec.expand(compact), original)
        self.assertEqual(snapshot, original)
        self.assertTrue(compact['isExcluded'])
        self.assertEqual(codec.compact(compact), compact)

    def test_unique_text_and_source_formatting_survive(self):
        for field, value in [('translation', 'n. 书\\nEnglish-only line'),
                             ('translation', 'n. 书\nv. 预订'), ('phonetic', ' bʊk '),
                             ('definition', 'A set of written pages'), ('word', 'Book')]:
            with self.subTest(field=field, value=value):
                original = self.record(); original['data'][field] = value
                result = codec.compact(original)
                self.assertEqual(value, result['data'][field])
                self.assertEqual(codec.expand(result), original)

    def test_no_entry_and_unknown_columns(self):
        original = self.record(); original['entry'] = None
        self.assertEqual(codec.expand(codec.compact(original)), original)
        original['data']['unexpected'] = ''
        self.assertEqual(codec.compact(original), original)

    def test_workspace_reader_restores_compressed_source_fields(self):
        original = self.record()
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/'source.jsonl.gz'
            workspace.write_records(path, [codec.compact(original)])
            self.assertEqual([original], list(workspace.records(path)))

    def test_zdic_retains_distinct_urls_and_response_evidence(self):
        original = {'source': 'zdic', 'isExcluded': False, 'response':
                    {'url': 'https://zdic.net/hans/书', 'requestedUrl': 'https://zdic.net/hans/书',
                     'resolvedUrl': 'https://www.zdic.net/hans/書', 'status': 200, 'sha256': 'test'}}
        result = codec.compact(original)
        self.assertNotIn('requestedUrl', result['response'])
        self.assertIn('resolvedUrl', result['response'])
        self.assertEqual(codec.expand(result), original)


if __name__ == '__main__':
    unittest.main()
