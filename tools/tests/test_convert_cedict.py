"""CC-CEDICT conversion contracts; fixtures are self-authored, not upstream excerpts."""

import gzip
import hashlib
import json
import sqlite3
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch
from contextlib import closing, redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import convert_cedict as converter
import dictionary_pack as pack


class PinyinTest(unittest.TestCase):
    def test_tone_position_case_umlaut_neutral_and_syllabic_consonants(self):
        cases = {
            "Zhong1 guo2": "Zhōng guó", "zhong4": "zhòng", "hao3": "hǎo",
            "liu2": "liú", "gui4": "guì", "ou3": "ǒu", "shui3": "shuǐ",
            "nu:3": "nǚ", "lv4": "lǜ", "lü4": "lǜ", "lu:e4": "lüè",
            "Nu:3": "Nǚ", "de5": "de", "de0": "de", "r5": "r", "huar1": "huār",
            "m2": "ḿ", "n3": "ň", "ng4": "ǹg", "hm1": "hm̄", "hng2": "hńg",
            "ê2": "ế", "Xi1'an1": "Xī'ān", "A A zhi4": "A A zhì",
        }
        for raw, expected in cases.items():
            with self.subTest(raw=raw):
                self.assertEqual(expected, converter.marked_pinyin(raw))
        self.assertEqual(converter.numeric_pinyin("lv0"), converter.numeric_pinyin("lu:5"))

    def test_short_ids_use_canonical_pinyin_and_preserve_case(self):
        self.assertEqual("r_zkbzpntcawjl", converter.short_reading_id("ji1 jian1"))
        self.assertEqual(converter.short_reading_id("lv0"), converter.short_reading_id("lu:5"))
        self.assertNotEqual(converter.short_reading_id("Zhong1"), converter.short_reading_id("zhong1"))

    def test_unrecognized_tones_are_rejected_instead_of_guessed(self):
        for raw in ("hao6", "xyz3"):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                converter.marked_pinyin(raw)


class ConvertCedictTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def source(self, lines, name="input.txt.gz", **properties):
        attrs = {"version": "1", "charset": "UTF-8", "format": "ts",
                 "license": converter.LICENSE_URL, "entries": str(len(lines)), "date": "2026-11-10T00:00:00Z"}
        attrs.update(properties)
        text = "# Self-authored CC BY-SA 4.0 test fixture; not the upstream corpus.\n"
        text += "".join(f"#! {key}={value}\n" for key, value in attrs.items())
        text += "\n".join(lines) + "\n"
        path = self.root / name
        path.write_bytes(gzip.compress(text.encode("utf-8"), mtime=0) if name.endswith(".gz") else text.encode("utf-8"))
        return path

    def converted(self, lines, name="out", **options):
        path = self.source(lines)
        output = self.root / name
        if "merge_map" not in options:
            options["bootstrap_merges"] = True
        result = converter.convert(path, output, 1, shard_size=2, **options)
        manifest, entries, _ = pack.read_source(output)
        return result, manifest, entries

    def test_polyphony_keeps_gloss_links_and_source_order(self):
        result, manifest, entries = self.converted([
            "中 中 [zhong1] /middle/center/", "中 中 [zhong4] /to hit/",
            "書 书 [shu1] /book/",
        ])
        self.assertEqual("zh", manifest["sourceLanguage"])
        self.assertEqual("en", manifest["targetLanguage"])
        self.assertNotIn("sampleData", manifest)
        middle = next(e for e in entries.values() if e["headword"] == "中")
        reading_text = {r["id"]: r["text"] for r in middle["readings"]}
        self.assertEqual(["middle", "center", "to hit"], [s["gloss"] for s in middle["senses"]])
        self.assertEqual(["zhōng", "zhōng", "zhòng"],
                         [reading_text[s["readingIds"][0]] for s in middle["senses"]])
        self.assertEqual(3, result["counts"]["sourceRecords"])
        self.assertEqual(2, result["counts"]["entries"])

    def test_shared_simplified_character_preserves_distinct_traditional_words(self):
        _, manifest, entries = self.converted(["發 发 [fa1] /to send/", "髮 发 [fa4] /hair/"])
        self.assertEqual(2, len(entries))
        database = self.root / "lookup.sqlite"
        pack.build_database(database, manifest, entries)
        with closing(sqlite3.connect(database.as_uri() + "?mode=ro", uri=True)) as db:
            for word, expected in (("发", 2), ("發", 1), ("髮", 1)):
                self.assertEqual(expected, db.execute("SELECT count(*) FROM lookup_keys WHERE lookup_key=?", (word,)).fetchone()[0])
        self.assertEqual({"發", "髮"}, {e["character"]["traditional"][0] for e in entries.values()})

    def test_duplicate_senses_are_removed_but_case_and_readings_are_preserved(self):
        result, _, entries = self.converted([
            "中 中 [Zhong1] /China/", "中 中 [zhong1] /middle/middle/",
            "女 女 [nu:3] /female/", "女 女 [nv3] /female/",
        ])
        middle = next(e for e in entries.values() if e["headword"] == "中")
        self.assertEqual({"Zhōng", "zhōng"}, {r["text"] for r in middle["readings"]})
        female = next(e for e in entries.values() if e["headword"] == "女")
        self.assertEqual(1, len(female["readings"]))
        self.assertEqual(1, len(female["senses"]))
        self.assertEqual(2, result["counts"]["duplicateSenses"])

    def test_ids_survive_reordering_insertion_and_definition_changes(self):
        lines = ["中 中 [zhong1] /middle/", "中 中 [zhong4] /to hit/"]
        _, _, first = self.converted(lines, "first")
        _, _, second = self.converted(["書 书 [shu1] /book/", *reversed(lines)], "second")
        _, _, third = self.converted(["中 中 [zhong1] /in the middle/", lines[1]], "third")
        entry_id = next(iter(first))
        self.assertIn(entry_id, second)
        self.assertIn(entry_id, third)
        for key in ("readings", "senses"):
            self.assertEqual({v["id"] for v in first[entry_id][key]}, {v["id"] for v in second[entry_id][key]})
        self.assertEqual(first[entry_id]["readings"], third[entry_id]["readings"])
        preserved = next(s["id"] for s in first[entry_id]["senses"] if s["gloss"] == "to hit")
        self.assertIn(preserved, {s["id"] for s in third[entry_id]["senses"]})

    def test_archive_shards_checksums_notices_and_reproducibility(self):
        lines = ["中 中 [zhong1] /middle/", "書 书 [shu1] /book/", "女 女 [nu:3] /female/"]
        result, _, _ = self.converted(lines, "one")
        again, _, _ = self.converted(lines, "two")
        self.assertEqual(Path(result["archive"]).read_bytes(), Path(again["archive"]).read_bytes())
        with zipfile.ZipFile(result["archive"]) as archive:
            names = archive.namelist()
            self.assertEqual(2, len([n for n in names if n.startswith("entries/")]))
            self.assertIn("licenses/CC-BY-SA-4.0.txt", names)
            notice = archive.read("licenses/CC-CEDICT-NOTICE.txt").decode("utf-8")
            self.assertIn("Self-authored", notice)
            self.assertIn("Changes:", notice)
            checksums = json.loads(archive.read("checksums.json"))["files"]
            self.assertEqual(set(names), {"checksums.json", *checksums})
            for name, expected in checksums.items():
                raw = archive.read(name)
                self.assertEqual(len(raw), expected["bytes"])
                self.assertEqual(hashlib.sha256(raw).hexdigest(), expected["sha256"])
            for name in ("manifest.json", "provenance/source.json"):
                self.assertNotIn(str(self.root), archive.read(name).decode("utf-8"))

    def test_references_are_audited_without_replacing_the_original_glosses(self):
        result, _, entries = self.converted([
            "書 书 [shu1] /book/", "册 册 [ce4] /variant of 書|书[shu1]/CL:本[ben3]/",
        ])
        self.assertEqual(1, result["references"]["counts"]["resolved"])
        self.assertEqual(1, result["references"]["counts"]["unresolved"])
        variant = next(e for e in entries.values() if e["headword"] == "册")
        self.assertEqual(["variant of 書|书[shu1]", "CL:本[ben3]"], [s["gloss"] for s in variant["senses"]])

    def test_exact_duplicates_become_aliases_with_legacy_sense_ids(self):
        result, manifest, entries = self.converted([
            "甲 丙 [bing3] /first fixture meaning/second fixture meaning/",
            "乙 丙 [bing3] /second fixture meaning/first fixture meaning/",
        ])
        self.assertEqual(1, len(entries))
        entry = next(iter(entries.values()))
        self.assertEqual(min(converter.stable_id("entry", t, "丙") for t in ("甲", "乙")), entry["id"])
        self.assertEqual({"甲", "乙"}, set(entry["aliases"]))
        self.assertEqual({"甲", "乙"}, set(entry["character"]["traditional"]))
        self.assertEqual(1, result["counts"]["mergedGroups"])
        self.assertEqual(1, result["counts"]["mergedEntries"])
        old_reading = converter.stable_id("reading", "bing3")
        for sense in entry["senses"]:
            self.assertEqual(converter.stable_id("sense", old_reading, sense["gloss"]), sense["id"])
            self.assertEqual([converter.short_reading_id("bing3")], sense["readingIds"])
        database = self.root / "aliases.sqlite"
        pack.build_database(database, manifest, entries)
        with closing(sqlite3.connect(database)) as db:
            for form in ("甲", "乙", "丙"):
                self.assertEqual([(entry["id"],)], db.execute("SELECT entry_id FROM lookup_keys WHERE lookup_key=?", (form,)).fetchall())

    def test_new_alias_does_not_replace_a_persisted_canonical_id(self):
        forms = sorted("甲乙丁", key=lambda t: converter.stable_id("entry", t, "丙"))
        lines = [f"{t} 丙 [bing3] /fixture meaning/" for t in forms[1:]]
        first, _, before = self.converted(lines, "first")
        history = Path(first["output"]) / "provenance/entry-merges.jsonl"
        _, _, after = self.converted([f"{forms[0]} 丙 [bing3] /fixture meaning/", *reversed(lines)], "next", merge_map=history)
        self.assertEqual(set(before), set(after))
        self.assertEqual(set(forms), set(next(iter(after.values()))["aliases"]))

    def test_canonical_id_survives_removal_of_its_original_form(self):
        first, _, before = self.converted(["甲 丙 [bing3] /fixture meaning/", "乙 丙 [bing3] /fixture meaning/"], "first")
        history = Path(first["output"]) / "provenance/entry-merges.jsonl"
        canonical = next(iter(before))
        remaining = next(t for t in "甲乙" if converter.stable_id("entry", t, "丙") != canonical)
        _, _, after = self.converted([f"{remaining} 丙 [bing3] /fixture meaning/"], "next", merge_map=history)
        self.assertEqual({canonical}, set(after))
        self.assertEqual([remaining], after[canonical]["aliases"])

    def test_form_pair_references_and_outgoing_references_survive_merges(self):
        result, _, entries = self.converted([
            "甲 丙 [bing3] /fixture meaning/", "乙 丙 [bing3] /fixture meaning/",
            "參 参 [can1] /see 甲|丙[bing3] and 乙|丙[bing3] and 丙[bing3]/",
            "叁 参 [can1] /see 甲|丙[bing3] and 乙|丙[bing3] and 丙[bing3]/",
        ])
        target = next(e for e in entries.values() if e["headword"] == "丙")
        origin = next(e for e in entries.values() if e["headword"] == "参")
        refs = [json.loads(line) for line in (Path(result["output"]) / "provenance/references.jsonl").read_text(encoding="utf-8").splitlines()]
        self.assertEqual(3, len(refs))
        for ref in refs:
            self.assertEqual(origin["id"], ref["entryId"])
            self.assertEqual([target["id"]], ref["targetEntryIds"])
            self.assertEqual(target["readings"][0]["id"], ref["targetReadingId"])
        self.assertEqual(0, result["references"]["counts"]["ambiguous"])

    def test_identical_display_readings_with_different_identity_are_not_merged(self):
        _, _, entries = self.converted(["甲 丙 [de] /fixture meaning/", "乙 丙 [de5] /fixture meaning/"])
        self.assertEqual(2, len(entries))
        self.assertEqual({"de"}, {r["text"] for e in entries.values() for r in e["readings"]})

    def test_diverged_history_stops_publication_and_writes_review_report(self):
        first, _, entries = self.converted(["甲 丙 [bing3] /fixture meaning/", "乙 丙 [bing3] /fixture meaning/"], "first")
        history = Path(first["output"]) / "provenance/entry-merges.jsonl"
        with self.assertRaisesRegex(ValueError, "含义已分化"):
            self.converted(["甲 丙 [bing3] /changed meaning/", "乙 丙 [bing3] /fixture meaning/"], "split", merge_map=history)
        self.assertFalse((self.root / "split").exists())
        self.assertFalse((self.root / "split.source.zip").exists())
        report = json.loads((self.root / "split.merge-conflicts.json").read_text(encoding="utf-8"))
        self.assertEqual(next(iter(entries)), report["conflicts"][0]["canonicalEntryId"])

    def test_joining_two_published_groups_requires_explicit_resolution(self):
        first, _, _ = self.converted([
            "甲 丙 [bing3] /one meaning/", "乙 丙 [bing3] /one meaning/",
            "丁 丙 [bing3] /other meaning/", "戊 丙 [bing3] /other meaning/",
        ], "first")
        history = Path(first["output"]) / "provenance/entry-merges.jsonl"
        with self.assertRaisesRegex(ValueError, "多个主 ID"):
            self.converted([f"{t} 丙 [bing3] /same meaning/" for t in "甲乙丁戊"], "join", merge_map=history)

    def test_short_id_collision_stops_publication(self):
        with patch.object(converter, "short_reading_id", return_value="r_collision000"):
            with self.assertRaisesRegex(ValueError, "短 ID 冲突"):
                self.converted(["甲 甲 [jia3] /fixture one/", "乙 乙 [yi3] /fixture two/"], "collision")
        self.assertFalse((self.root / "collision").exists())

    def test_history_rejects_duplicate_members_and_tampered_identity(self):
        first, _, _ = self.converted(["甲 丙 [bing3] /fixture/", "乙 丙 [bing3] /fixture/"], "first")
        original = (Path(first["output"]) / "provenance/entry-merges.jsonl").read_text(encoding="utf-8")
        for index, change in enumerate(("duplicate", "tamper")):
            value = json.loads(original)
            if change == "duplicate":
                value["members"].append(value["members"][0])
            else:
                value["members"][0]["traditional"] = "假"
            history = self.root / f"bad-history-{index}.jsonl"
            history.write_text(json.dumps(value, ensure_ascii=False) + "\n", encoding="utf-8")
            with self.assertRaises(ValueError):
                self.converted(["甲 丙 [bing3] /fixture/"], f"bad-{index}", merge_map=history)

    def test_history_input_is_required_unless_explicitly_bootstrapping(self):
        source = self.source(["甲 甲 [jia3] /fixture/"])
        with self.assertRaisesRegex(ValueError, "merge-map"):
            converter.convert(source, self.root / "missing", 2)

    def test_existing_destination_is_preserved(self):
        path = self.source(["中 中 [zhong1] /middle/"])
        output = self.root / "existing"
        output.mkdir()
        marker = output / "keep.txt"
        marker.write_text("keep", encoding="utf-8")
        with self.assertRaises(ValueError):
            converter.convert(path, output, 1)
        self.assertEqual("keep", marker.read_text(encoding="utf-8"))

    def test_invalid_records_headers_and_corrupt_gzip_publish_nothing(self):
        cases = [(["not a record"], {}), (["中 中 [[zhong1]] /middle/"], {}),
                 (["中 中 [zhong1] //"], {}), (["中 中 [zhong6] /middle/"], {}),
                 (["中 中 [zhong1] /middle/"], {"version": "2"}),
                 (["中 中 [zhong1] /middle/"], {"entries": "99"}),
                 (["中 中 [zhong1] /middle/"], {"license": "unknown"})]
        for number, (lines, properties) in enumerate(cases):
            path = self.source(lines, **properties)
            output = self.root / f"invalid-{number}"
            with self.subTest(case=number), self.assertRaises(ValueError):
                converter.convert(path, output, 1, bootstrap_merges=True)
            self.assertFalse(output.exists())
            self.assertFalse(output.with_name(output.name + ".source.zip").exists())
        path = self.source(["中 中 [zhong1] /middle/"])
        path.write_bytes(path.read_bytes()[:-5])
        with redirect_stdout(StringIO()), redirect_stderr(StringIO()):
            result = converter.main(["--input", str(path), "--output", str(self.root / "corrupt"), "--data-version", "1", "--bootstrap-merges"])
        self.assertEqual(1, result)
        self.assertFalse((self.root / "corrupt").exists())

    def test_output_can_build_a_read_only_runtime_dictionary(self):
        result, _, _ = self.converted(["書 书 [shu1] /book/"])
        output = self.root / "runtime.dictpack"
        release = pack.build(Path(result["output"]), output)
        self.assertEqual(1, release["entryCount"])
        with zipfile.ZipFile(output) as archive:
            self.assertIn("dictionary.sqlite", archive.namelist())
            self.assertIn("licenses/CC-CEDICT-NOTICE.txt", archive.namelist())


if __name__ == "__main__":
    unittest.main()
