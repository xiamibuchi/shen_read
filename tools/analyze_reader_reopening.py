"""Summarize opt-in reopening probes; source book text is never loaded.

Measurements start at reader.open.request, not process startup or injected touch DOWN.
Nested spans overlap. The sampled round must be excluded from latency comparisons.
"""

import argparse
import json
from pathlib import Path


def summarize(data):
    results = []
    for round_data in data["rounds"]:
        start, end = round_data["startNanos"], round_data["endNanos"]
        events = sorted(
            (e for e in data["events"] if start <= e["startNanos"] <= end),
            key=lambda e: e["startNanos"],
        )

        def first(name):
            return next((e["startNanos"] for e in events if e["name"] == name), None)

        request = first("reader.open.request")
        commit = first("epub.first-frame.commit")
        if request is None or commit is None:
            results.append({"case": round_data["case"], "iteration": round_data["iteration"], "incomplete": True})
            continue

        def elapsed(begin, finish):
            a, b = first(begin), first(finish)
            return round((b - a) / 1e6, 2) if a is not None and b is not None else None

        def frame_summary(low, high):
            frames = [f for f in data["frames"] if low <= f["startNanos"] < high]
            worst = max(frames, key=lambda f: f["totalMs"], default=None)
            return {
                "count": len(frames),
                "over24ms": sum(f["totalMs"] > 24 for f in frames),
                "worst": {
                    **{k: round(v, 2) if isinstance(v, float) else v for k, v in worst.items() if k != "startNanos"},
                    "offsetFromRequestMs": round((worst["startNanos"] - request) / 1e6, 2),
                } if worst else None,
            }

        results.append({
            "case": round_data["case"], "iteration": round_data["iteration"],
            "readerOpenMs": round((commit - request) / 1e6, 2),
            "metadataCache": "hit" if first("epub.metadata.cache.hit") is not None else
                "miss" if first("epub.metadata.cache.miss") is not None else None,
            "readingCache": "memory" if first("epub.reading-cache.memory.hit") is not None else
                "disk" if first("epub.reading-cache.disk.hit") is not None else
                "miss" if first("epub.reading-cache.miss") is not None else None,
            "positionsComputed": first("epub.positions.compute") is not None,
            "engineMs": elapsed("epub.engine.start", "epub.engine.ready"),
            "bindToLoadedMs": elapsed("epub.navigator.bind", "epub.page.loaded"),
            "loadedToSettledMs": elapsed("epub.page.loaded", "epub.page.settled"),
            "settledToCommitMs": elapsed("epub.page.settled", "epub.first-frame.commit"),
            "webViewIdentity": round_data["webViewIdentity"],
            "webViewCount": round_data["webViewCount"],
            "webViewsAfterBack": round_data["webViewsAfterBack"],
            "cacheBeforeCase": round_data["cacheBeforeCase"],
            "cacheAfterOpen": round_data["cacheAfterOpen"],
            "openingFrames": frame_summary(request, commit),
            "postFirstFrameFrames": frame_summary(commit, end),
            "spans": [
                {"name": e["name"], "durationMs": round(e["durationMs"], 2), "thread": e["thread"],
                 "offsetFromRequestMs": round((e["startNanos"] - request) / 1e6, 2),
                 "beforeFirstCommit": e["startNanos"] < commit}
                for e in events if e["durationMs"] > 0
            ],
        })
    return {"referenceBytes": data.get("referenceBytes"), "referenceChapters": data.get("referenceChapters"),
            "settings": data.get("settings"), "rounds": results}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    output = json.dumps(summarize(json.loads(args.input.read_text(encoding="utf-8"))), ensure_ascii=False, indent=2)
    if args.output:
        args.output.write_text(output, encoding="utf-8")
    else:
        print(output)
