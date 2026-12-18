"""Summarize opt-in reader diagnostics without loading source book text."""
import argparse
import json
from pathlib import Path


def summarize(data):
    events = sorted(data['events'], key=lambda event: event['startNanos'])
    def first(name, after=0):
        return next((event['startNanos'] for event in events
                     if event['name'] == name and event['startNanos'] >= after), None)

    click = first('reader.shelf.click')
    committed = first('epub.first-frame.commit', click or 0)
    result = {'referenceBytes': data.get('referenceBytes'),
              'referenceChapters': data.get('referenceChapters'),
              'notes': [
                  'clickToFirstCommit includes automated touch dispatch before reader.open.request.',
                  'readerOpen starts at the reader open request, not app process launch.',
                  'coldGesture includes all injected moves and settling; it is not first-frame latency.',
                  'referenceCold uses a new book copy in an already warm parser process; OS caches are not flushed.',
                  'Nested spans overlap. Do not add their durations together.',
              ]}
    windows = [('clickToFirstCommit', click, committed),
               ('readerOpen', first('reader.open.request', click or 0), committed),
               ('coldGesture', first('reader.cold-turn.request'), first('reference.cold.start')),
               ('referenceCold', first('reference.cold.start'), first('reference.cold.ready')),
               ('referenceCached', first('reference.cached.start'), first('reference.cached.ready'))]
    for name, start, end in windows:
        if start is None or end is None:
            continue
        selected = [event for event in events if start <= event['startNanos'] <= end]
        spans = [{'stage': event['name'],
                  'offsetMs': round((event['startNanos'] - start) / 1e6, 2),
                  'durationMs': round(event['durationMs'], 2), 'thread': event['thread']}
                 for event in selected if event['durationMs'] > 0]
        milestones = [{'stage': event['name'],
                       'offsetMs': round((event['startNanos'] - start) / 1e6, 2)}
                      for event in selected if event['durationMs'] == 0]
        frames = sorted(frame['totalMs'] for frame in data.get('frames', [])
                        if start <= frame['startNanos'] <= end)
        result[name] = {'elapsedMs': round((end - start) / 1e6, 2),
                        'spans': spans, 'milestones': milestones, 'frameCount': len(frames),
                        'maxFrameMs': round(max(frames), 2) if frames else None,
                        'p95FrameMs': round(frames[min(len(frames)-1, int(len(frames)*.95))], 2)
                        if frames else None}
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('input', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    result = json.dumps(summarize(json.loads(args.input.read_text(encoding='utf-8'))),
                        ensure_ascii=False, indent=2)
    if args.output:
        args.output.write_text(result, encoding='utf-8')
    else:
        print(result)
