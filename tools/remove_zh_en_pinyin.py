"""Remove headword pinyin from the maintained Chinese-English dictionary."""
import argparse
import json
import tempfile
from pathlib import Path

import dictionary_workspace as workspace


def remove_pinyin(row):
    entry = row["entry"]
    removed = {reading["id"] for reading in entry["readings"] if reading["scheme"] == "pinyin"}
    if not removed:
        return 0
    entry["readings"] = [reading for reading in entry["readings"] if reading["id"] not in removed]
    for sense in entry["senses"]:
        sense["readingIds"] = [identifier for identifier in sense["readingIds"] if identifier not in removed]
    return len(removed)


def run(data, apply=False):
    workspace.verify(data, deep=False)
    manifest = workspace.pack.load_json((data / "manifest.json").read_text(encoding="utf8"))
    folder = data / manifest["dictionaries"]["zh-en"]["path"] / "entries"
    paths = sorted(folder.glob("*.jsonl.gz"))
    if not paths:
        raise ValueError("汉英词典没有数据分片")
    counts = {"entriesChanged": 0, "readingsRemoved": 0}
    with tempfile.TemporaryDirectory(prefix="zh-en-pinyin-") as temporary:
        staged = Path(temporary)
        for path in paths:
            def transformed():
                for row in workspace.records(path):
                    removed = remove_pinyin(row)
                    counts["entriesChanged"] += int(removed > 0)
                    counts["readingsRemoved"] += removed
                    yield row
            workspace.write_records(staged / path.name, transformed())
        if apply and counts["readingsRemoved"]:
            for path in paths:
                # Replace each file on its own filesystem, after every shard has been prepared.
                temporary_file = path.with_suffix(path.suffix + ".new")
                temporary_file.write_bytes((staged / path.name).read_bytes())
                temporary_file.replace(path)
            workspace.refresh(data)
            workspace.verify(data, deep=False)
    return {**counts, "applied": apply}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=workspace.DEFAULT_DATA)
    parser.add_argument("--apply", action="store_true", help="write changes; default is preview only")
    args = parser.parse_args()
    print(json.dumps(run(args.data, args.apply), ensure_ascii=False))


if __name__ == "__main__":
    main()
