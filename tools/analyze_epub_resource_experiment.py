"""Summarize opt-in EPUB experiments; frame windows exclude memory dumps and diagnostic GC."""

import argparse
import json
import statistics
from pathlib import Path


def summarize(path):
    report = json.loads(path.read_text(encoding="utf-8-sig"))
    rows = report["rows"]
    memory = [dict(elapsedMs=r["elapsedMs"], **r["value"]) for r in rows if r["kind"] == "memory"]
    frame_windows = [r["value"] for r in rows if r["kind"] == "frames"]
    traversals = [r["value"] for r in rows if r["kind"] == "traversal"]
    references = [r["value"] for r in rows if r["kind"] == "weakReferences"]
    navigation = [t for traversal in traversals for t in traversal["navigationMs"]]
    return {
        "input": path.name,
        "case": report["case"],
        "success": report.get("success", False),
        "durationSeconds": round(max((r["elapsedMs"] for r in rows), default=0) / 1000, 1),
        "sampledTotalPssMaxMiB": max((r["totalPssMiB"] for r in memory), default=None),
        "memorySamples": memory,
        "frameWindows": frame_windows,
        "traversals": len(traversals),
        "navigationCount": len(navigation),
        "navigationMedianMs": statistics.median(navigation) if navigation else None,
        "releasedReferences": references,
        "limits": [
            "Sampled PSS is not a continuously observed peak or an allocation limit.",
            "Android window frame durations do not measure the full Chromium compositor pipeline.",
            "Finite reference collection and memory recovery do not prove absence of every leak.",
        ],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs", type=Path, nargs="+")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    result = json.dumps([summarize(p) for p in args.inputs], ensure_ascii=False, indent=2)
    if args.output:
        args.output.write_text(result, encoding="utf-8")
    else:
        print(result)
