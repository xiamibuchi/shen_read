"""Self-authored contract fixtures, materialized only in test temporary directories."""
import json
from pathlib import Path

FIXTURES = {'en-zh': {'manifest': {'format': 'basic-dictionary',
                        'formatVersion': 1,
                        'dictionaryId': 'example.en-zh',
                        'name': 'en-zh 格式样例（非正式词库）',
                        'dataVersion': 1,
                        'versionName': 'sample-1',
                        'sourceLanguage': 'en',
                        'targetLanguage': 'zh',
                        'sampleData': True,
                        'sources': [{'id': 'example',
                                     'name': '自编格式示例',
                                     'license': 'LicenseRef-Format-Example',
                                     'attribution': '本项目自编的格式演示数据，不代表正式词库。',
                                     'licenseFiles': ['licenses/example.txt']}]},
           'entries': [{'id': 'book',
                        'headword': 'book',
                        'aliases': [],
                        'readings': [{'id': 'uk', 'scheme': 'ipa', 'text': 'bʊk'}],
                        'senses': [{'id': 'volume',
                                    'readingIds': ['uk'],
                                    'gloss': '装订成册、供阅读的书。',
                                    'partOfSpeech': '名词'},
                                   {'id': 'reserve',
                                    'readingIds': ['uk'],
                                    'gloss': '预订。',
                                    'partOfSpeech': '动词'}],
                        'sourceRefs': ['example']},
                       {'id': 'read',
                        'headword': 'read',
                        'aliases': [],
                        'readings': [{'id': 'present', 'scheme': 'ipa', 'text': 'riːd'},
                                     {'id': 'past', 'scheme': 'ipa', 'text': 'red'}],
                        'senses': [{'id': 'present',
                                    'readingIds': ['present'],
                                    'gloss': '阅读；读出。',
                                    'partOfSpeech': '动词'},
                                   {'id': 'past',
                                    'readingIds': ['past'],
                                    'gloss': 'read 的过去式和过去分词。',
                                    'partOfSpeech': '动词'}],
                        'sourceRefs': ['example']}],
           'license': '格式样例数据使用说明\n'
                      '\n'
                      '这些记录为本项目自编的格式演示数据，不是从第三方词典摘录的正式语料。\n'
                      '允许任何人复制、修改和再分发这些示例记录及本说明。请保留本说明，避免将示例误称为完整或权威词库。\n'
                      '本说明只覆盖本目录的示例记录，不代表任何第三方词库授权。\n'},
 'ja-zh': {'manifest': {'format': 'basic-dictionary',
                        'formatVersion': 1,
                        'dictionaryId': 'example.ja-zh',
                        'name': 'ja-zh 格式样例（非正式词库）',
                        'dataVersion': 1,
                        'versionName': 'sample-1',
                        'sourceLanguage': 'ja',
                        'targetLanguage': 'zh',
                        'sampleData': True,
                        'sources': [{'id': 'example',
                                     'name': '自编格式示例',
                                     'license': 'LicenseRef-Format-Example',
                                     'attribution': '本项目自编的格式演示数据，不代表正式词库。',
                                     'licenseFiles': ['licenses/example.txt']}]},
           'entries': [{'id': 'nama',
                        'headword': '生',
                        'aliases': [],
                        'readings': [{'id': 'nama', 'scheme': 'kana', 'text': 'なま'},
                                     {'id': 'sei', 'scheme': 'kana', 'text': 'せい'}],
                        'senses': [{'id': 'raw', 'readingIds': ['nama'], 'gloss': '未煮熟；未经加工。'},
                                   {'id': 'life', 'readingIds': ['sei'], 'gloss': '生命；生活。'}],
                        'sourceRefs': ['example']},
                       {'id': 'tegami',
                        'headword': '手紙',
                        'aliases': [],
                        'readings': [{'id': 'tegami', 'scheme': 'kana', 'text': 'てがみ'}],
                        'senses': [{'id': 'letter',
                                    'readingIds': ['tegami'],
                                    'gloss': '书信。',
                                    'partOfSpeech': '名词'}],
                        'sourceRefs': ['example']}],
           'license': '格式样例数据使用说明\n'
                      '\n'
                      '这些记录为本项目自编的格式演示数据，不是从第三方词典摘录的正式语料。\n'
                      '允许任何人复制、修改和再分发这些示例记录及本说明。请保留本说明，避免将示例误称为完整或权威词库。\n'
                      '本说明只覆盖本目录的示例记录，不代表任何第三方词库授权。\n'},
 'zh-en': {'manifest': {'format': 'basic-dictionary',
                        'formatVersion': 1,
                        'dictionaryId': 'example.zh-en',
                        'name': 'zh-en 格式样例（非正式词库）',
                        'dataVersion': 1,
                        'versionName': 'sample-1',
                        'sourceLanguage': 'zh',
                        'targetLanguage': 'en',
                        'sampleData': True,
                        'sources': [{'id': 'example',
                                     'name': '自编格式示例',
                                     'license': 'LicenseRef-Format-Example',
                                     'attribution': '本项目自编的格式演示数据，不代表正式词库。',
                                     'licenseFiles': ['licenses/example.txt']}]},
           'entries': [{'id': 'shu',
                        'headword': '书',
                        'aliases': ['書'],
                        'readings': [{'id': 'shu1', 'scheme': 'pinyin', 'text': 'shū'}],
                        'senses': [{'id': 'book',
                                    'readingIds': ['shu1'],
                                    'gloss': 'book; a written or printed work.',
                                    'partOfSpeech': 'noun'}],
                        'sourceRefs': ['example']},
                       {'id': 'dushu',
                        'headword': '读书',
                        'aliases': ['讀書'],
                        'readings': [{'id': 'dushu', 'scheme': 'pinyin', 'text': 'dú shū'}],
                        'senses': [{'id': 'read',
                                    'readingIds': ['dushu'],
                                    'gloss': 'to read; to study.',
                                    'partOfSpeech': 'verb'}],
                        'sourceRefs': ['example']}],
           'license': '格式样例数据使用说明\n'
                      '\n'
                      '这些记录为本项目自编的格式演示数据，不是从第三方词典摘录的正式语料。\n'
                      '允许任何人复制、修改和再分发这些示例记录及本说明。请保留本说明，避免将示例误称为完整或权威词库。\n'
                      '本说明只覆盖本目录的示例记录，不代表任何第三方词库授权。\n'},
 'zh-zh': {'manifest': {'format': 'basic-dictionary',
                        'formatVersion': 1,
                        'dictionaryId': 'example.zh-zh',
                        'name': 'zh-zh 格式样例（非正式词库）',
                        'dataVersion': 1,
                        'versionName': 'sample-1',
                        'sourceLanguage': 'zh',
                        'targetLanguage': 'zh',
                        'sampleData': True,
                        'sources': [{'id': 'example',
                                     'name': '自编格式示例',
                                     'license': 'LicenseRef-Format-Example',
                                     'attribution': '本项目自编的格式演示数据，不代表正式词库。',
                                     'licenseFiles': ['licenses/example.txt']}]},
           'entries': [{'id': 'zhong',
                        'headword': '中',
                        'aliases': [],
                        'readings': [{'id': 'zhong1', 'scheme': 'pinyin', 'text': 'zhōng'},
                                     {'id': 'zhong4', 'scheme': 'pinyin', 'text': 'zhòng'}],
                        'senses': [{'id': 'middle', 'readingIds': ['zhong1'], 'gloss': '位置在内部或两端之间。'},
                                   {'id': 'hit', 'readingIds': ['zhong4'], 'gloss': '达到目标；符合。'}],
                        'sourceRefs': ['example'],
                        'character': {'radical': '丨',
                                      'strokes': 4,
                                      'structure': '独体',
                                      'simplified': ['中'],
                                      'traditional': ['中']}},
                       {'id': 'fa',
                        'headword': '发',
                        'aliases': [],
                        'readings': [{'id': 'fa1', 'scheme': 'pinyin', 'text': 'fā'},
                                     {'id': 'fa4', 'scheme': 'pinyin', 'text': 'fà'}],
                        'senses': [{'id': 'send', 'readingIds': ['fa1'], 'gloss': '送出；产生。'},
                                   {'id': 'hair', 'readingIds': ['fa4'], 'gloss': '头发。'}],
                        'sourceRefs': ['example'],
                        'character': {'radical': '又',
                                      'strokes': 5,
                                      'structure': '独体',
                                      'simplified': ['发'],
                                      'traditional': ['發', '髮']}}],
           'license': '格式样例数据使用说明\n'
                      '\n'
                      '这些记录为本项目自编的格式演示数据，不是从第三方词典摘录的正式语料。\n'
                      '允许任何人复制、修改和再分发这些示例记录及本说明。请保留本说明，避免将示例误称为完整或权威词库。\n'
                      '本说明只覆盖本目录的示例记录，不代表任何第三方词库授权。\n'}}


def create_fixture(root, pair="zh-zh"):
    folder = Path(root)
    fixture = FIXTURES[pair]
    (folder / "entries").mkdir(parents=True)
    (folder / "licenses").mkdir()
    (folder / "manifest.json").write_text(
        json.dumps(fixture["manifest"], ensure_ascii=False), encoding="utf8", newline="\n")
    (folder / "entries/basic.jsonl").write_text(
        "".join(json.dumps(row, ensure_ascii=False) + "\n" for row in fixture["entries"]),
        encoding="utf8", newline="\n")
    (folder / "licenses/example.txt").write_text(fixture["license"], encoding="utf8", newline="\n")
    return folder


def create_fixtures(root):
    for pair in FIXTURES:
        create_fixture(Path(root) / pair, pair)
    return Path(root)
