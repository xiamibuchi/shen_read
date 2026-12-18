"""Self-authored fixtures for field provenance and safe fallback semantics."""
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_pack as pack
import dictionary_sources as sources
import audit_merged_dictionary as audit
import merge_common_dictionary as merge


def entry(word, entry_id, source, readings=(), senses=(), character=None, aliases=()):
    value = {"id": entry_id, "headword": word, "aliases": list(aliases),
        "readings": list(readings), "senses": list(senses), "sourceRefs": [source]}
    if character:
        value["character"] = character
    return value


def local(dictionary_id, value):
    return {"dictionaryId": dictionary_id, "dataVersion": 1, "entry": value}


def candidate(value):
    return {"entry": value, "response": {"url": "https://zdic.net/hans/test", "sha256": "pagehash"}, "termsSha256": "termshash"}


class MergeCommonTest(unittest.TestCase):
    def test_user_supplements_keep_reading_and_independent_source(self):
        base = entry("饹", "entry.z", "zdic", [{"id": "r_g", "scheme": "pinyin", "text": "gē"}])
        supplements = {"饹": [{"reading": "le", "gloss": "自编测试释义甲"},
                              {"reading": "gē", "gloss": "自编测试释义乙"}]}
        result, trace = merge.merge_entry("饹", "common-character", "parsed", candidate(base), [], set(), supplements)
        manual = [row for row in trace["senses"] if row["source"] == merge.MANUAL]
        self.assertEqual(2, len(manual))
        self.assertIn(merge.MANUAL, result["sourceRefs"])
        readings = {row["id"]: row["text"] for row in result["readings"]}
        self.assertEqual({"gē", "le"}, {readings[s["readingIds"][0]] for s in result["senses"]})

    def test_excluded_rare_ren_variant_is_not_reintroduced_from_wiktionary(self):
        wikientry = entry("人", "entry.w", "zhwiktionary", character={"simplified": ["𱎚"], "strokes": 2})
        result, trace = merge.merge_entry("人", "common-character", "pending", None, [local(merge.WIKI, wikientry)], set())
        self.assertEqual({"strokes": 2}, result["character"])
        self.assertNotIn("character.simplified", trace["fields"])

    def setUp(self):
        self.zreading = {"id": "r_z", "scheme": "pinyin", "text": "zhōng"}
        self.wreading = {"id": "r_w", "scheme": "pinyin", "text": "zhōng"}
        self.creading = {"id": "r_c", "scheme": "pinyin", "text": "zhōng"}
        self.zsense = {"id": "s_z", "readingIds": ["r_z"], "gloss": "汉典自编解释"}
        self.wsense = {"id": "s_w", "readingIds": ["r_w"], "gloss": "维基自编解释"}
        self.csense = {"id": "s_c", "readingIds": ["r_c"], "gloss": "English definition"}
        self.zdic = entry("中", "entry.z", "zdic", [self.zreading], [self.zsense], {"strokes": 4})
        self.wiki = entry("中", "entry.w", "zhwiktionary", [self.wreading], [self.wsense], {"strokes": 9, "radical": "丨"})
        self.cedict = entry("中", "entry.c", "cc-cedict", [self.creading], [self.csense])

    def test_han_dian_wins_conflicts_and_local_only_fills_missing_character_fields(self):
        result, trace = merge.merge_entry("中", "common-character", "parsed", candidate(self.zdic),
            [local(merge.WIKI, self.wiki), local(merge.CEDICT, self.cedict)], set())
        self.assertEqual(4, result["character"]["strokes"])
        self.assertEqual("丨", result["character"]["radical"])
        self.assertEqual([self.zsense], result["senses"])
        self.assertEqual([self.zreading], result["readings"])
        self.assertEqual("zdic", trace["fields"]["character.strokes"]["source"])
        self.assertEqual("zhwiktionary", trace["fields"]["character.radical"]["source"])
        self.assertEqual("han-dian-and-local", trace["result"])
        pack.validate_entry(result, {"zdic", "zhwiktionary", "cc-cedict"})

    def test_uses_wiktionary_for_unfetched_chinese_definition_preserving_source(self):
        result, trace = merge.merge_entry("中", "common-character", "pending", None,
            [local(merge.WIKI, self.wiki), local(merge.CEDICT, self.cedict)], set())
        self.assertEqual("local-fill", trace["result"])
        self.assertEqual("pending", trace["acquisitionStatus"])
        self.assertEqual("维基自编解释", result["senses"][0]["gloss"])
        self.assertEqual("entry.w", trace["senses"][0]["entryId"])
        self.assertEqual("s_w", trace["senses"][0]["senseId"])
        self.assertEqual([result["readings"][0]["id"]], result["senses"][0]["readingIds"])
        self.assertNotIn("English definition", str(result))

    def test_fill_sense_does_not_guess_mismatched_reading(self):
        self.zdic["senses"] = []
        self.wiki["readings"][0]["text"] = "zhòng"
        result, trace = merge.merge_entry("中", "common-character", "parsed", candidate(self.zdic),
            [local(merge.WIKI, self.wiki)], set())
        self.assertEqual([], result["senses"][0]["readingIds"])
        self.assertEqual(["r_w"], trace["senses"][0]["unmappedReadingIds"])
        self.assertEqual("r_z", result["readings"][0]["id"])

    def test_cedict_fills_pinyin_but_never_chinese_definition(self):
        result, trace = merge.merge_entry("中", "common-character", "not-found", None,
            [local(merge.CEDICT, self.cedict)], set())
        self.assertEqual([], result["senses"])
        self.assertEqual("cc-cedict", trace["readings"][0]["source"])
        self.assertFalse(trace["hasChineseExplanation"])
        self.assertEqual("entry.c", trace["readings"][0]["entryId"])

    def test_wiki_reading_that_was_originally_supplemented_is_marked_cedict(self):
        result, trace = merge.merge_entry("中", "common-character", "pending", None,
            [local(merge.WIKI, self.wiki)], {("entry.w", "r_w")})
        self.assertEqual("cc-cedict", trace["readings"][0]["source"])
        self.assertEqual(merge.WIKI, trace["readings"][0]["dictionaryId"])
        self.assertEqual({"cc-cedict", "zhwiktionary"}, set(result["sourceRefs"]))

    def test_glyph_metadata_is_not_copied_through_alias(self):
        self.wiki.update(headword="書", aliases=["书"], character={"strokes": 10})
        result, trace = merge.merge_entry("书", "common-character", "pending", None,
            [local(merge.WIKI, self.wiki)], set())
        self.assertNotIn("character", result)
        self.assertEqual("explicit-alias", trace["senses"][0]["match"])
        self.assertEqual("書", trace["localMatches"][0]["headword"])

    def test_missing_is_recorded_without_empty_entry(self):
        result, trace = merge.merge_entry("空", "common-character", "pending", None, [], set())
        self.assertIsNone(result)
        self.assertEqual("missing", trace["result"])
        self.assertEqual("pending", trace["acquisitionStatus"])

    def test_audit_checks_each_field_after_checksum_is_recomputed(self):
        result, trace = merge.merge_entry("中", "common-character", "pending", None,
            [local(merge.WIKI, self.wiki)], set())
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for name in ("entries", "licenses", "provenance"):
                (root / name).mkdir()
            manifest = {"format": "basic-dictionary", "formatVersion": 1, "dictionaryId": "self.zh-zh",
                "name": "自编测试", "dataVersion": 1, "sourceLanguage": "zh", "targetLanguage": "zh", "sampleData": True,
                "sources": [{"id": "zhwiktionary", "name": "自编", "license": "CC0-1.0",
                    "attribution": "self-authored", "licenseFiles": ["licenses/test.txt"]}]}
            sources.write_json(root / "manifest.json", manifest)
            (root / "licenses/test.txt").write_text("self-authored", encoding="utf8")
            (root / "entries/part-0001.jsonl").write_bytes(pack.json_bytes(result))
            sources.write_json(root / "provenance/source.json", {"counts": {"targets": 1, "entries": 1}})
            trace_path = root / "provenance/fields.jsonl"
            candidate_path = root / "provenance/local-candidates.jsonl"
            candidate_path.write_bytes(pack.json_bytes({"dictionaryId": merge.WIKI, "dataVersion": 1, "entry": self.wiki}))
            def write_checksums():
                files = {p.relative_to(root).as_posix(): {"bytes": p.stat().st_size, "sha256": sources.sha256_file(p)}
                         for p in root.rglob("*") if p.is_file() and p.name != "checksums.json"}
                sources.write_json(root / "checksums.json", {"algorithm": "sha256", "files": files})
            trace_path.write_bytes(pack.json_bytes(trace))
            write_checksums()
            self.assertTrue(audit.audit(root)["verified"])
            changed = dict(self.wiki)
            changed["id"] = "entry.different"
            candidate_path.write_bytes(pack.json_bytes({"dictionaryId": merge.WIKI, "dataVersion": 1, "entry": changed}))
            write_checksums()
            with self.assertRaisesRegex(ValueError, "本地候选追溯缺失"):
                audit.audit(root)
            candidate_path.write_bytes(pack.json_bytes({"dictionaryId": merge.WIKI, "dataVersion": 1, "entry": self.wiki}))
            trace["readings"] = []
            trace_path.write_bytes(pack.json_bytes(trace))
            write_checksums()
            with self.assertRaisesRegex(ValueError, "读音来源不完整"):
                audit.audit(root)


if __name__ == "__main__":
    unittest.main()
