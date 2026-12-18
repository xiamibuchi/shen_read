"""Build NGSL common en-zh and losslessly compact existing common zh-en."""
import argparse
import base64
import hashlib
import json
import shutil
import tempfile
import zipfile
from collections import Counter
from pathlib import Path

import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources

ROOT = Path(__file__).resolve().parents[1]


def load_list(path):
    response = json.loads(path.read_text(encoding="utf8"))
    text = base64.b64decode(response["content"]).decode("utf-8-sig")
    rows = [x.split("\t") for x in text.splitlines() if x and not x.startswith("#")]
    return text, rows


def short_id(prefix, value):
    return prefix + hashlib.sha256(value.encode("utf8")).hexdigest()[:16]


def compact(entry):
    value = json.loads(json.dumps(entry, ensure_ascii=False))
    old = value["id"]
    value["id"] = short_id("e_", old)
    ids = {r["id"]: short_id("r_", r["id"]) for r in value["readings"]}
    pack.require(len(set(ids.values())) == len(ids), "读音 ID 冲突")
    for r in value["readings"]:
        r["id"] = ids[r["id"]]
    for s in value["senses"]:
        s["id"] = short_id("s_", s["id"])
        s["readingIds"] = [ids[x] for x in s["readingIds"]]
    return value


def build(lists, english, chinese, output, version):
    output = output.resolve()
    pack.require(not output.exists(), "输出已存在")
    texts, rows = zip(*(load_list(p) for p in lists))
    forms = {r[0].casefold() for r in rows[0]}
    lemmas = {r[0].casefold() for r in rows[2]}
    targets = forms | lemmas
    core_lemmas = {r[1].casefold() for r in rows[1]} | {r[0].casefold() for r in rows[0] if len(r) > 1 and r[1] == '0'}
    output.parent.mkdir(parents=True, exist_ok=True)
    counts = Counter()
    matched = set()
    chosen = []
    seen_ids = set()
    # Match listed headwords and source-confirmed form aliases, retaining all
    # distinct entries for ambiguous forms and avoiding heuristic lemmatization.
    for folder in (english / "en-zh-words", english / "en-zh-terms"):
        for path in sorted((folder / "entries").glob("*.jsonl")):
            for _, entry in catalog.records(path):
                keys = {entry["headword"].casefold(), *(x.casefold() for x in entry["aliases"])}
                found = keys & targets
                if found:
                    pack.require(entry["id"] not in seen_ids, "英文词条 ID 重复")
                    seen_ids.add(entry["id"])
                    matched.update(found)
                    chosen.append(entry)
                    counts["englishEntries"] += 1
                    counts["englishWithPhonetic"] += bool(entry["readings"])
    missing = sorted(targets - matched)
    with tempfile.TemporaryDirectory(prefix="common-bilingual-", dir=output.parent) as tmp:
        staged = Path(tmp) / "result"
        en, zh = staged / "en-zh", staged / "zh-en"
        for folder in (en, zh):
            (folder / "entries").mkdir(parents=True)
        shutil.copytree(english / "en-zh-words/licenses", en / "licenses")
        shutil.copy2(ROOT / "tools/licenses/CC-BY-SA-4.0.txt", en / "licenses/NGSL-CC-BY-SA-4.0.txt")
        (en / "licenses/NGSL-NOTICE.txt").write_text("NGSL by Charles Browne, Brent Culligan and Joseph Phillips; adapted lists by TextMeter. https://www.newgeneralservicelist.com/new-general-service-list ; https://github.com/InternetEnzyme/textmeter-ngsl . CC BY-SA 4.0. Used for selecting headwords and matching explicit forms.\n",encoding="utf8")
        manifest = pack.load_json((english / "en-zh-words/manifest.json").read_text(encoding="utf8"))
        manifest.update(dictionaryId="ngsl-common.en-zh", name="常用英汉词典 NGSL", dataVersion=version, sampleData=True)
        manifest["sources"].append({"id":"ngsl", "name":"NGSL / TextMeter", "url":"https://www.newgeneralservicelist.com/new-general-service-list", "license":"CC-BY-SA-4.0", "attribution":"Charles Browne, Brent Culligan, Joseph Phillips; TextMeter adaptations", "licenseFiles":["licenses/NGSL-CC-BY-SA-4.0.txt", "licenses/NGSL-NOTICE.txt"]})
        sources.write_json(en / "manifest.json", manifest)
        with (en / "entries/part-0001.jsonl").open("wb") as stream:
            for entry in chosen:
                stream.write(pack.json_bytes(entry))
        (staged / "reference").mkdir()
        for name, text in zip(("ngsl12-forms.txt", "ngsl12-form-lemmas.txt", "ngsl31k-lemmas.txt"), texts):
            (staged / "reference" / name).write_text(text, encoding="utf8")
        (staged / "reference/missing-targets.jsonl").write_bytes(b"".join(pack.json_bytes({"headword":word,"coreForm":word in forms,"extendedLemma":word in lemmas,"status":"missing"}) for word in missing))
        shutil.copytree(chinese / "licenses", zh / "licenses")
        zh_manifest = pack.load_json((chinese / "manifest.json").read_text(encoding="utf8"))
        zh_manifest.update(dataVersion=version, name="常用汉英词典·精简预览", sampleData=True)
        sources.write_json(zh / "manifest.json", zh_manifest)
        with (zh / "entries/part-0001.jsonl").open("wb") as out:
            for file in (chinese / "entries").glob("*.jsonl"):
                for _, entry in catalog.records(file):
                    c = compact(entry)
                    pack.validate_entry(c, {"cc-cedict"})
                    out.write(pack.json_bytes(c))
                    counts["chineseEntries"] += 1
                    counts["chineseSingle" if len(c["headword"]) == 1 else "chineseWords"] += 1
        packages = {}
        for kind, folder in (("en-zh", en), ("zh-en", zh)):
            package = staged / (kind + ".dictpack")
            result = pack.build(folder, package)
            with zipfile.ZipFile(package) as z:
                pack.require(z.testzip() is None, "词典包损坏")
            packages[kind] = {"entries":result["entryCount"],"dictpackBytes":package.stat().st_size,"sqliteBytes":result["files"]["dictionary.sqlite"]["bytes"]}
        coverage = {"coreForms": {"total":len(forms),"matched":len(forms & matched)},
                    "coreDerivedLemmas": {"total":len(core_lemmas),"matched":len(core_lemmas & matched)},
                    "extendedLemmas": {"total":len(lemmas),"matched":len(lemmas & matched)},
                    "unionTargets": {"total":len(targets),"matched":len(matched),"missing":len(missing)}}
        result = {"counts":dict(counts),"coverage":coverage,"packages":packages,
                  "note":"词表词头及明确别名匹配，非语料覆盖率；核心原形从派生词形映射及补充表推导，可能不是完整官方原形表。汉英只缩短稳定 ID，不删除释义。",
                  "inputFiles":{str(p):sources.sha256_file(p) for p in [*lists]}}
        sources.write_json(staged / "build-report.json", result)
        staged.replace(output)
    return result


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--data-version", type=int, default=1)
    p.add_argument("--english", type=Path, default=Path("build/dictionaries/english-merged-preview-v3"))
    p.add_argument("--chinese", type=Path, default=Path("build/dictionaries/bilingual-english-preview-v2/zh-en"))
    a = p.parse_args()
    files = [Path(f"build/dictionary-reports/ngsl-list-{i}.json") for i in range(3)]
    print(json.dumps(build(files, a.english, a.chinese, a.output, a.data_version), ensure_ascii=False, indent=2))
