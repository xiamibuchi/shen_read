"""Keep only final dictionary entries, applying exclusions before removing metadata."""
import argparse
import json
import shutil
import tempfile
from pathlib import Path

import dictionary_pack as pack
import dictionary_sources as sources
import dictionary_workspace as workspace
import prune_dictionary_process_records as safety
import verify_dictionary_release as release_check


def final_rows(rows):
    for row in rows:
        if row.get('isExcluded', False) or not row['entry']['senses']:
            continue
        yield {'entry': row['entry']}


def retain(data, release, archive):
    root = workspace.ROOT
    data, release, archive = data.resolve(), release.resolve(), archive.resolve()
    for path in (data, release):
        pack.require(path.is_relative_to(root) and path != root, '数据路径越界')
        safety.safe_target(root, path.relative_to(root))
    pack.require(archive.is_relative_to(release), '备份路径越界')
    pack.require(not data.is_relative_to(release) and not release.is_relative_to(data), '目录重叠')
    workspace.verify(data)
    original_manifest = pack.load_json((data/'manifest.json').read_text(encoding='utf8'))
    original_index = (release/'index.json').read_bytes()
    index = pack.load_json(original_index.decode('utf8'))
    before = safety.directory_bytes(data)
    with tempfile.TemporaryDirectory(prefix='dictionary-final-only-', dir=root/'build') as tmp:
        stage = Path(tmp); newdata = stage/'data'; newdata.mkdir()
        manifest = {'format': original_manifest['format'], 'version': original_manifest['version'],
                    'maintenanceProfile': 'final-dictionaries-only',
                    'scope': list(original_manifest['dictionaries']), 'dictionaries': {}, 'files': {}}
        counts = {}
        for key, info in original_manifest['dictionaries'].items():
            print('仅保留最终词条：' + key, flush=True)
            folder = data/info['path']; target = newdata/info['path']
            shutil.copytree(folder/'licenses', target/'licenses')
            shutil.copy2(folder/'manifest.json', target/'manifest.json')
            count = 0
            for path in sorted((folder/'entries').glob('*.jsonl.gz')):
                meta = workspace.write_records(target/'entries'/path.name, final_rows(workspace.records(path)))
                count += meta['rows']
            pack.require(count == index['dictionaries'][key]['entries'], '最终条数与当前发布包不同：'+key)
            counts[key] = count
            manifest['dictionaries'][key] = {'path': info['path']}
        sources.write_json(newdata/'manifest.json', manifest)
        workspace.refresh(newdata)
        workspace.verify(newdata)
        print('重新生成并验证三本词典……', flush=True)
        rebuilt = workspace.build(newdata, stage/'rebuilt', index['dataVersion'])
        for key, info in index['dictionaries'].items():
            pack.require(rebuilt['dictionaries'][key]['sha256'] == info['sha256'], '最终词典发生变化：'+key)
        release_check.verify(newdata, stage/'rebuilt')
        print('生成仅含最终词典的维护备份……', flush=True)
        newarchive = stage/'new.source.zip'
        workspace.archive(newdata, newarchive)
        release_check.verify(newdata, stage/'rebuilt', newarchive)
        olddata = stage/'old-data'; oldarchive = stage/'old.source.zip'
        moved = []
        try:
            data.replace(olddata); newdata.replace(data)
            archive.replace(oldarchive); newarchive.replace(archive)
            # No ID mappings, source candidates, or editorial history are kept
            # beside the reduced maintenance workspace or in its backup.
            candidates = [release/'provenance',
                          root/'dictionaries/maintenance/cc-cedict-entry-merges.jsonl',
                          root/'dictionaries/maintenance/editorial-decisions.json',
                          root/'dictionaries/maintenance/manual-chinese-supplements.json']
            for number, path in enumerate(candidates):
                safety.safe_target(root, path.relative_to(root))
                if path.exists():
                    saved = stage/f'old-extra-{number}'
                    path.replace(saved); moved.append((path, saved))
            sources.write_json(release/'index.json', rebuilt)
            release_check.verify(data, release, archive)
        except BaseException:
            if olddata.exists():
                if data.exists(): shutil.rmtree(safety.safe_target(root, data.relative_to(root)))
                olddata.replace(data)
            if oldarchive.exists():
                if archive.exists(): archive.unlink()
                oldarchive.replace(archive)
            for path, saved in reversed(moved):
                saved.replace(path)
            (release/'index.json').write_bytes(original_index)
            raise
        return {'dictionaryEntries': counts, 'sourceBytesBefore': before,
                'sourceBytesAfter': safety.directory_bytes(data), 'backupBytes': archive.stat().st_size,
                'allPackagesByteIdentical': True, 'removedSourceAndReviewData': True}


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--data', type=Path, default=workspace.DEFAULT_DATA)
    parser.add_argument('--release', type=Path, default=workspace.DEFAULT_OUTPUT)
    parser.add_argument('--archive', type=Path, default=workspace.DEFAULT_OUTPUT/'maintenance-v4.source.zip')
    args = parser.parse_args()
    print(json.dumps(retain(args.data, args.release, args.archive), ensure_ascii=False, indent=2))
