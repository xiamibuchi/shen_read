"""Summarize app + attributable WebView PSS, using paired retained/released samples."""

import argparse
import json
import statistics
from pathlib import Path


def summarize(rows):
    rounds = []
    for row in rows:
        phases = {}
        for phase in ("before", "retained", "retainedWithoutBitmaps", "released"):
            samples = row[phase]
            totals = [sum(p["pssKiB"] for p in sample["processes"]) / 1024 for sample in samples]
            phases[phase] = {
                "totalPssMiB": round(statistics.median(totals), 3),
                "appPssMiB": round(statistics.median(
                    sum(p["pssKiB"] for p in s["processes"] if p["role"] == "app") / 1024 for s in samples), 3),
                "rendererPssMiB": round(statistics.median(
                    sum(p["pssKiB"] for p in s["processes"] if p["role"] == "webview") / 1024 for s in samples), 3),
                "rendererCounts": [sum(p["role"] == "webview" for p in s["processes"]) for s in samples],
            }
        rounds.append({
            "chapters": row["chapters"], "iteration": row["iteration"],
            "viewport": [row["viewportWidth"], row["viewportHeight"]],
            "webViews": row["webViews"], "preparedBitmapCount": row["pageBitmapCount"],
            "preparedBitmapMiB": round(row["pageBitmapBytes"] / 1048576, 3), "phases": phases,
            "extraRetainedMiB": round(phases["retained"]["totalPssMiB"] - phases["released"]["totalPssMiB"], 3),
            "extraWithoutBitmapsMiB": round(phases["retainedWithoutBitmaps"]["totalPssMiB"] - phases["released"]["totalPssMiB"], 3),
        })
    groups = []
    for chapters in sorted({r["chapters"] for r in rounds}):
        selected = [r for r in rounds if r["chapters"] == chapters]
        groups.append({"chapters": chapters, "rounds": len(selected), **{
            key: {"min": min(r[key] for r in selected), "median": statistics.median(r[key] for r in selected),
                  "max": max(r[key] for r in selected)}
            for key in ("extraRetainedMiB", "extraWithoutBitmapsMiB")
        }})
    return {"groups": groups, "rounds": rounds}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    output = json.dumps(summarize(json.loads(args.input.read_text(encoding="utf-8"))), indent=2)
    if args.output:
        args.output.write_text(output, encoding="utf-8")
    else:
        print(output)
