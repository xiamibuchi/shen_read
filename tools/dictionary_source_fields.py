"""Lossless source-field deduplication, independent of release entry schemas."""
import copy

ECDICT_FIELDS = ('audio', 'bnc', 'collins', 'definition', 'detail', 'exchange',
                 'frq', 'oxford', 'phonetic', 'pos', 'tag', 'translation', 'word')
ENCODING = 'shared-source-fields-v1'


def translation(entry):
    return '\\n'.join((sense.get('partOfSpeech', '') + ' ' if sense.get('partOfSpeech') else '')
                      + sense['gloss'] for sense in entry['senses'])


def phonetic(entry):
    return next((r['text'] for r in entry['readings'] if r['scheme'] == 'phonetic'), '')


def expand(record):
    row = copy.deepcopy(record)
    if row.get('fieldEncoding') != ENCODING:
        return row
    del row['fieldEncoding']
    if row['source'] == 'ecdict':
        entry = row.get('entry')
        if 'headword' not in row:
            row['headword'] = entry['headword']
        row.setdefault('word', row['headword'])
        data = row['data']
        data.setdefault('word', row['word'])
        data.setdefault('phonetic', phonetic(entry) if entry else '')
        data.setdefault('translation', translation(entry) if entry else '')
        for key in ECDICT_FIELDS:
            data.setdefault(key, '')
    elif row['source'] == 'zdic':
        response = row.get('response')
        if isinstance(response, dict):
            for key in row.pop('sharedResponseUrls', []):
                response[key] = response['url']
    else:
        raise ValueError('未知字段编码来源：' + row['source'])
    return row


def compact(record):
    if record.get('fieldEncoding') == ENCODING:
        return copy.deepcopy(record)
    row = copy.deepcopy(record)
    source = row.get('source')
    if source == 'ecdict':
        data = row['data']
        # Fixed raw CSV columns allow absent empty values to be restored exactly.
        # An unexpected schema must remain untouched rather than gain fields.
        if set(data) != set(ECDICT_FIELDS):
            return row
        entry = row.get('entry')
        if entry and row.get('headword') == entry['headword']:
            del row['headword']
        headword = row.get('headword', entry['headword'] if entry else None)
        if row.get('word') == headword:
            del row['word']
        word = row.get('word', headword)
        if data['word'] == word:
            del data['word']
        if data['phonetic'] == (phonetic(entry) if entry else ''):
            del data['phonetic']
        if data['translation'] == (translation(entry) if entry else ''):
            del data['translation']
        for key in ECDICT_FIELDS:
            if key not in ('word', 'phonetic', 'translation') and data.get(key) == '':
                del data[key]
    elif source == 'zdic':
        response = row.get('response')
        if not isinstance(response, dict) or not response.get('url'):
            return row
        shared = [key for key in ('requestedUrl', 'resolvedUrl', 'location')
                  if key in response and response[key] == response['url']]
        if not shared:
            return row
        for key in shared:
            del response[key]
        row['sharedResponseUrls'] = shared
    else:
        return row
    row['fieldEncoding'] = ENCODING
    if expand(row) != record:
        raise ValueError('来源字段精简不能准确还原：' + str(headword if source == 'ecdict' else source))
    return row
