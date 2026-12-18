"""Small self-authored Wiktextract-shaped fixtures; never download a corpus in tests."""

import gzip
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import convert_wiktionary as wiki
import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources


def row(word, gloss=None, **fields):
    return {"word": word, "lang_code": "zh", "pos": "noun", "senses": [{"glosses": [gloss]}] if gloss else [], **fields}


def sound(text, **fields):
    return {"zh_pron": text, "tags": ["Mandarin", "Pinyin", "Standard-Chinese"], **fields}


class WiktionaryConverterTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.path = self.root / "wiki.jsonl.gz"
        refs = self.root / "references"
        refs.mkdir()
        self.references = refs / "manifest.json"
        self.standard = {"format": "dictionary-common-reference", "formatVersion": 1, "sources": [
            {"id": "fixture-chars", "kind": "characters", "name": "Self-authored", "version": "test",
             "sourceUrl": "https://example.org/characters", "status": "pending", "expectedRecords": 3},
            {"id": "fixture-words", "kind": "words", "name": "Self-authored", "version": "test",
             "sourceUrl": "https://example.org/words", "status": "pending", "expectedRecords": 2}]}
        self.references.write_bytes(pack.json_bytes(self.standard))

    def convert(self, rows, name="out", **kwargs):
        with gzip.open(self.path, "wb") as stream:
            for value in rows:
                stream.write(pack.json_bytes(value))
        output = self.root / name
        result = wiki.convert(self.path, output, 1, references=self.references, **kwargs)
        manifest, entries, _ = pack.read_source(output)
        return output, result, {entry["headword"]: entry for entry in entries.values()}

    def test_basic_content_explicit_forms_labels_and_no_invented_metadata(self):
        word = row("書", "self-authored", sounds=[sound("shū (shu¹)"), sound("shū"), {"audio": "sample.ogg"},
            sound("su¹", tags=["Mandarin", "Pinyin", "Sichuanese"])],
            forms=[{"form": "书", "tags": ["Simplified-Chinese"]}, {"form": "子", "tags": ["canonical"]}],
            senses=[{"glosses": ["写下的符号", "装订的读物"], "raw_tags": ["旧义"], "tags": ["archaic"]}])
        output, result, entries = self.convert([word])
        entry = entries["書"]
        self.assertEqual(["书"], entry["aliases"])
        self.assertEqual({"simplified": ["书"]}, entry["character"])
        self.assertEqual(["shū"], [r["text"] for r in entry["readings"]])
        self.assertRegex(entry["readings"][0]["id"], r"^r_[a-z2-7]{12}$")
        self.assertEqual("（旧义；archaic）写下的符号；装订的读物", entry["senses"][0]["gloss"])
        self.assertEqual([], entry["senses"][0]["readingIds"])
        self.assertEqual(1, result["commonScope"]["counts"]["unclassified"])
        self.assertEqual("incomplete-references", result["commonScope"]["status"])
        records = list(catalog.records(output / "provenance/records.jsonl"))
        self.assertEqual(wiki.page_url("書"), records[0][1]["url"])
        checksums = json.loads((output / "checksums.json").read_text())
        for file, info in checksums["files"].items():
            self.assertEqual(info["sha256"], sources.sha256_file(output / file))

    def test_scope_multiple_pos_and_duplicate_senses(self):
        rows = [row("重", sounds=[sound("zhòng")], senses=[{"glosses": ["分量大"]}]),
                row("重", sounds=[sound("chóng")], pos="verb", senses=[{"glosses": ["再次"], "sounds": [sound("chóng")]}])]
        _, result, entries = self.convert(rows + rows[:1])
        entry = entries["重"]
        self.assertEqual(2, len(entry["senses"]))
        readings = {r["id"]: r["text"] for r in entry["readings"]}
        by_gloss = {s["gloss"]: s for s in entry["senses"]}
        self.assertEqual([], by_gloss["分量大"]["readingIds"])
        self.assertEqual(["chóng"], [readings[rid] for rid in by_gloss["再次"]["readingIds"]])
        self.assertEqual("verb", by_gloss["再次"]["partOfSpeech"])
        self.assertEqual(1, result["counts"]["duplicateSenses"])

    def test_redirect_chains_multiple_targets_cycles_and_unresolved(self):
        rows = [row("發", "发生"), row("髮", "头发"), row("发", pos="soft-redirect", redirects=["發", "髮"]),
                row("另", pos="soft-redirect", redirects=["发"]), row("甲", redirects=["乙"]),
                row("乙", redirects=["甲"]), row("未", redirects=["不存在"])]
        output, result, entries = self.convert(rows)
        self.assertEqual({"發", "髮"}, set(entries))
        self.assertEqual(sorted(["另", "发"]), entries["發"]["aliases"])
        redirects = {r["headword"]: r for _, r in catalog.records(output / "provenance/redirects.jsonl")}
        self.assertEqual(2, len(redirects["发"]["targetEntryIds"]))
        self.assertEqual([], redirects["甲"]["targetEntryIds"])
        self.assertEqual(3, result["counts"]["unresolvedRedirectHeadwords"])

    def test_rendered_forwarding_templates_become_lookups_and_explicit_character_forms(self):
        def forwarding(word, target, relation="簡化字"):
            return "__NOTITLECONVERT__\n 關於「" + word + "」的發音和釋義，請見「" + target + "（说明）」。\n（此字是「" + target + "」的" + relation + "。）"
        output, result, entries = self.convert([row("書", "装订的读物"), row("书", forwarding("书", "書")),
            row("無", "没有"), row("无", forwarding("无", "無", "簡體字和異體字")),
            row("空", "空间"), row("零", "数字零"), row("〇", forwarding("〇", "零", "異體字") + "\n" + forwarding("〇", "空", "異體字"))])
        self.assertEqual(["书"], entries["書"]["aliases"])
        self.assertEqual(["书"], entries["書"]["character"]["simplified"])
        self.assertEqual(["書"], entries["书"]["character"]["traditional"])
        self.assertEqual([], entries["书"]["senses"])
        self.assertIn("〇", entries["空"]["aliases"])
        self.assertIn("〇", entries["零"]["aliases"])
        self.assertNotIn("〇", entries)
        self.assertEqual(3, result["counts"]["renderedRedirectSenses"])
        traces = [r for _, r in catalog.records(output / "provenance/records.jsonl")]
        self.assertEqual("rendered-redirect", traces[1]["omittedSenses"][0]["reason"])

    def test_language_filter_empty_titles_reading_only_and_strokes(self):
        rows = [row("中", sounds=[sound("zhōng")]), row("拼", lang_code="cmn", gloss="拼接"),
                row("zhōng", lang_code="cmn", gloss="中的拼音"), row("日", lang_code="ja", gloss="天"),
                row("綵", lang_code="mul", categories=["总笔画14画"]), row("空", lang_code="mul"),
                row("符", lang_code="mul", gloss="符号", categories=["总笔画8画", "總筆畫9畫"])]
        _, result, entries = self.convert(rows)
        self.assertEqual({"中", "拼", "綵", "符"}, set(entries))
        self.assertEqual(1, result["counts"]["readingOnlyEntries"])
        self.assertEqual({"strokes": 14}, entries["綵"]["character"])
        self.assertNotIn("character", entries["符"])
        self.assertEqual(1, result["counts"]["conflictingStrokeCounts"])

    def test_stable_entries_readings_and_senses_when_source_reordered(self):
        rows = [row("中", "中央", sounds=[sound("zhōng")]), row("中", "命中", sounds=[sound("zhòng")])]
        _, _, before = self.convert(rows)
        _, _, after = self.convert(list(reversed(rows)), "after")
        for entries in (before, after):
            for entry in entries.values():
                entry["senses"].sort(key=lambda s: s["id"])
        self.assertEqual(before, after)

    def test_placeholders_are_not_definitions_and_reference_glosses_are_separate(self):
        rows = [row("空", "本詞語需要釋義。請移除{{rfdef}}模板。", sounds=[sound("kōng")]),
                row("异", senses=[{"glosses": ["另字的写法"], "tags": ["alt-of"], "alt_of": [{"word": "另"}]}]),
                row("纯标记", "__NOTITLECONVERT__")]
        output, result, entries = self.convert(rows)
        self.assertEqual([], entries["空"]["senses"])
        self.assertEqual(1, result["counts"]["placeholderSensesOmitted"])
        self.assertEqual(0, result["counts"]["entriesWithNonReferenceGloss"])
        self.assertNotIn("纯标记", entries)
        traces = [r for _, r in catalog.records(output / "provenance/records.jsonl")]
        self.assertEqual("missing-definition-placeholder", traces[0]["omittedSenses"][0]["reason"])

    def test_fallback_readings_are_exact_title_only_and_keep_baseline_sources(self):
        baseline, _, _ = self.convert([row("重", sounds=[sound("zhòng")]), row("中", sounds=[sound("zhōng")])], "baseline")
        manifest_path = baseline / "manifest.json"
        manifest = json.loads(manifest_path.read_text(encoding="utf8"))
        manifest["sources"][0]["id"] = "self-authored-baseline"
        manifest["sources"][0]["licenseFiles"] = ["licenses/SELF-AUTHORED.txt"]
        (baseline / "licenses/SELF-AUTHORED.txt").write_text("Self-authored fixture; CC0", encoding="utf8")
        manifest_path.write_bytes(pack.json_bytes(manifest))
        for path in (baseline / "entries").glob("*.jsonl"):
            entries = [e for _, e in catalog.records(path)]
            for entry in entries:
                entry["sourceRefs"] = ["self-authored-baseline"]
            path.write_bytes(b"".join(pack.json_bytes(e) for e in entries))
        output, result, entries = self.convert([row("重", "分量大"), row("中", "命中", sounds=[sound("zhòng")])],
                                               baseline=baseline, supplement_readings=True)
        self.assertEqual(1, result["counts"]["entriesWithSupplementedPinyin"])
        self.assertEqual(["zhòng"], [r["text"] for r in entries["重"]["readings"]])
        self.assertEqual(["zhòng"], [r["text"] for r in entries["中"]["readings"]])
        self.assertEqual(["self-authored-baseline", "zhwiktionary"], entries["重"]["sourceRefs"])
        supplements = [r for _, r in catalog.records(output / "provenance/reading-supplements.jsonl")]
        self.assertEqual(["重"], [r["headword"] for r in supplements])

    def test_common_master_missing_items_and_extensions_remain(self):
        fixtures = [[{"headword": "中", "level": 1}, {"headword": "生", "level": 2}, {"headword": "龘", "level": 3}],
                    [{"headword": "读书"}, {"headword": "学习"}]]
        for source, rows in zip(self.standard["sources"], fixtures):
            data = self.references.parent / (source["kind"] + ".jsonl")
            data.write_bytes(b"".join(pack.json_bytes(r) for r in rows))
            source.update(status="ready", dataFile=data.name, sha256=sources.sha256_file(data))
        self.references.write_bytes(pack.json_bytes(self.standard))
        output, result, entries = self.convert([row("中", "中央"), row("龘", "龙腾"), row("讀書", "阅读",
            forms=[{"form": "读书", "tags": ["Simplified-Chinese"]}])])
        counts = result["commonScope"]["counts"]
        self.assertEqual((1, 1, 1, 2), tuple(counts[k] for k in ("common-character", "common-word", "extension", "missingTargets")))
        missing = {r["headword"] for _, r in catalog.records(output / "provenance/common/missing.jsonl")}
        self.assertEqual({"生", "学习"}, missing)
        self.assertNotIn("生", entries)

    def test_baseline_comparison_counts_query_keys_not_just_headwords(self):
        baseline, _, _ = self.convert([row("書", "书籍", forms=[{"form": "书", "tags": ["Simplified-Chinese"]}]),
                                      row("中", sounds=[sound("zhōng")])], "baseline")
        output, result, _ = self.convert([row("書", "书籍", forms=[{"form": "书", "tags": ["Simplified-Chinese"]}]),
            row("中", "中央"), row("龘", "龙腾"), row("读书", sounds=[sound("dúshū")])], baseline=baseline)
        counts = result["coverage"]["counts"]
        self.assertEqual(3, counts["existing-lookup-key"])
        self.assertEqual(2, counts["new-lookup-key"])
        self.assertEqual(1, counts["newKeysWithGloss"])
        self.assertEqual(1, counts["newSingleHanKeysWithGloss"])
        self.assertEqual(1, counts["previouslyUnglossedKeysNowGlossed"])
        records = [r for _, r in catalog.records(output / "provenance/supplement.jsonl")]
        self.assertEqual({"龘", "读书"}, {r["lookupKey"] for r in records})

    def test_source_receipt_mismatch_never_publishes(self):
        self.path.with_suffix(".gz.meta.json").write_text('{"source":"kaikki-zh","sha256":"bad","bytes":0}')
        with self.assertRaisesRegex(ValueError, "下载凭据"):
            self.convert([row("中", "中央")])
        self.assertFalse((self.root / "out").exists())

    def test_same_input_build_is_reproducible(self):
        output, _, _ = self.convert([row("中", "中央")])
        second = self.root / "repeat"
        wiki.convert(self.path, second, 1, references=self.references)
        self.assertEqual(sources.sha256_file(output.with_name(output.name + ".source.zip")),
                         sources.sha256_file(second.with_name(second.name + ".source.zip")))

    def test_broken_or_truncated_gzip_publishes_nothing(self):
        for index, data in enumerate((b"not gzip", gzip.compress(pack.json_bytes(row("中", "中央")))[:-7])):
            self.path.write_bytes(data)
            output = self.root / f"bad-gzip-{index}"
            with self.assertRaises((OSError, EOFError)):
                wiki.convert(self.path, output, 1, references=self.references)
            self.assertFalse(output.exists())
            self.assertFalse(output.with_name(output.name + ".source.zip").exists())

    def test_invalid_or_oversized_source_is_not_silently_skipped(self):
        cases = [b'{bad json}\n', b'{"word":"a","word":"b"}\n', b'[]\n', b'x' * (sources.MAX_SOURCE_LINE + 1) + b'\n']
        for index, data in enumerate(cases):
            with self.subTest(index=index):
                with gzip.open(self.path, "wb") as stream:
                    stream.write(data)
                output = self.root / f"invalid-{index}"
                with self.assertRaises(ValueError):
                    wiki.convert(self.path, output, 1, references=self.references)
                self.assertFalse(output.exists())
                self.assertFalse(output.with_name(output.name + ".source.zip").exists())

    def test_never_truncates_overlong_gloss_or_entry(self):
        with self.assertRaisesRegex(ValueError, "过长"):
            self.convert([row("中", "一" * 4097)])
        senses = [{"glosses": [str(index) + "一" * 1000]} for index in range(30)]
        with self.assertRaisesRegex(ValueError, "64 KiB"):
            self.convert([row("中", senses=senses)], "big")

    def test_reading_id_collision_stops_conversion(self):
        original = wiki.identifier
        def collide(kind, *values, **kwargs):
            return "r_aaaaaaaaaaaa" if kind == "reading" else original(kind, *values, **kwargs)
        with patch.object(wiki, "identifier", side_effect=collide):
            with self.assertRaisesRegex(ValueError, "短 ID 冲突"):
                self.convert([row("中", "中央", sounds=[sound("zhōng")]), row("重", "重量", sounds=[sound("zhòng")])])

    def test_existing_output_is_preserved_and_runtime_pack_builds(self):
        output, _, _ = self.convert([row("中", "中央")])
        before = (output / "entries/part-0001.jsonl").read_bytes()
        with self.assertRaisesRegex(ValueError, "已存在"):
            wiki.convert(self.path, output, 2, references=self.references)
        self.assertEqual(before, (output / "entries/part-0001.jsonl").read_bytes())
        result = pack.build(output, self.root / "dictionary.dictpack")
        self.assertTrue((self.root / "dictionary.dictpack").exists())


if __name__ == "__main__":
    unittest.main()
