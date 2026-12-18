"""Self-authored fixtures only: complete counts, stable ranks and source receipts."""

import base64
import csv
import hashlib
import io
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import common_reference_sources as common
import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources
from dictionary_fixtures import create_fixture


class ReferenceSourcesTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def unihan(self, rows):
        path = self.root / "unihan.zip"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("Unihan_DictionaryLikeData.txt", "# Self-authored fixture\n" + "\n".join(rows))
        return path

    def test_unihan_complete_unique_ranks_select_correct_levels_not_dictionary_property(self):
        rows = [f"U+{0x4E00+i:04X}\tkTGH\t2013:{i+1}" for i in range(8105)]
        rows.append("U+9FFF\tkTGHZ2013\t000.000:example")
        result = common.unihan_characters(self.unihan(rows))
        self.assertEqual(8105, len(result))
        self.assertEqual([3500, 3000, 1605], [sum(row["level"] == n for row in result) for n in (1, 2, 3)])
        self.assertEqual(chr(0x4E00), result[0]["headword"])
        self.assertEqual(chr(0x4E00 + 8104), result[-1]["headword"])

    def test_unihan_rejects_other_year_duplicate_rank_and_incomplete_data(self):
        for rows in (["U+4E00\tkTGH\t2014:1"],
                     ["U+4E00\tkTGH\t2013:1", "U+4E01\tkTGH\t2013:1"],
                     ["U+4E00\tkTGH\t2013:1"]):
            with self.subTest(rows=rows), self.assertRaises(ValueError):
                common.unihan_characters(self.unihan(rows))

    def test_small_download_hash_is_of_flushed_content_and_cache_does_not_request(self):
        calls = []
        class Response(io.BytesIO):
            code = 200
            headers = {"Content-Type": "text/plain"}
            def geturl(self):
                return "https://example.org/list"
        def opener(request, timeout):
            calls.append(request.full_url)
            return Response(b"self-authored content")
        path, meta = common.fetch("https://example.org/list", self.root, opener=opener)
        self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(), meta["sha256"])
        common.fetch("https://example.org/list", self.root, opener=opener)
        self.assertEqual(1, len(calls))
        path.write_bytes(b"tampered")
        with self.assertRaises(ValueError):
            common.fetch("https://example.org/list", self.root, opener=opener)

    def test_source_downloader_cannot_bypass_han_dian_collector(self):
        for url in ("https://zdic.net/hans/中", "https://www.zdic.net./hans/中", "http://example.org/"):
            with self.subTest(url=url), self.assertRaises(ValueError):
                common.check_download_url(url)
        handler = common.ReferenceRedirect()
        with self.assertRaises(ValueError):
            handler.redirect_request(None, None, 302, "Found", {}, "https://zdic.net/hans/中")

    def test_import_relative_paths_cannot_escape_even_for_pending_references(self):
        for path in ("../escaped.jsonl", str(self.root.parent / "escaped.jsonl"), "."):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, "路径越界"):
                common.relative_file(self.root, path)
        self.assertEqual(self.root / "nested/words.jsonl", common.relative_file(self.root, "nested/words.jsonl"))

    def word_fixture(self, profile, changes=None):
        changes = changes or {}
        path = self.root / (profile + ".body")
        delimiter, rank_field, word_field = common.WORD_PROFILES[profile]
        with path.open("w", encoding="utf8", newline="") as stream:
            writer = csv.writer(stream, delimiter=delimiter)
            writer.writerow([rank_field, word_field, "自编拼音字段"])
            for rank in range(1, 56791):
                word = "自编" + chr(0x4E00 + rank % 10000) + chr(0x4E00 + rank // 10000)
                writer.writerow([rank, changes.get(rank, word), "不得借入的拼音"])
        raw = path.read_bytes()
        sources.write_json(path.with_suffix(".json"), {"url": "https://example.org/" + profile,
            "status": 200, "bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest(),
            "gitBlobSha": hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest(),
            "sourcePage": "https://example.org/" + profile})
        return path

    def test_complete_word_import_preserves_primary_rank_duplicates_provenance_and_license(self):
        mcc = self.word_fixture("mcc", {1: "另一候选", 2: "同词", 3: " 空白修整 "})
        zispace = self.word_fixture("zispace", {1: "同词", 2: "同词", 3: "空白修整"})
        promax = self.word_fixture("promax", {1: "同词", 2: "同词", 3: "空白修整"})
        audit = self.root / "audit"
        result = common.audit_words(mcc, zispace, promax, audit)
        self.assertEqual(1, result["counts"]["different"])
        self.assertEqual(56789, result["selectedUniqueHeadwords"])
        report = json.loads((audit / "summary.json").read_text(encoding="utf8"))
        self.assertEqual("zispace", report["primary"])
        self.assertEqual(1, len(report["sourceMetadata"]["mcc"]["normalizations"]))
        reference = self.root / "reference"
        reference.mkdir()
        manifest_path = reference / "manifest.json"
        manifest = {"format": "dictionary-common-reference", "formatVersion": 1, "sources": [
            {"id": "test-chars", "name": "自编字表", "kind": "characters", "status": "pending",
             "version": "2013", "sourceUrl": "https://example.org/char", "expectedRecords": 8105},
            {"id": "test-words", "name": "自编完整词表", "kind": "words", "status": "pending",
             "version": "2021-2", "sourceUrl": "https://example.org/word", "expectedRecords": 56790, "dataFile": "words.jsonl"}]}
        sources.write_json(manifest_path, manifest)
        readme = self.root / "readme.json"
        sources.write_json(readme, {"content": base64.b64encode("自编测试 第2版 2021".encode()).decode()})
        imported = common.import_words(zispace, audit, manifest_path, readme)
        self.assertEqual("ready", imported["status"])
        self.assertEqual("NOASSERTION", imported["license"])
        _, checked = catalog.reference_manifest(manifest_path)
        self.assertEqual("not-verified", checked["sources"][1]["redistributionStatus"])
        records = [row for _, row in catalog.records(reference / "words.jsonl")]
        self.assertEqual({"headword": "同词", "rank": 1}, records[0])
        self.assertEqual("同词", records[1]["headword"])
        self.assertTrue(all(set(row) == {"headword", "rank"} for row in records))
        self.assertTrue((reference / "provenance/words-2021-2-differences.jsonl").is_file())
        # A regular coverage export carries the standard's notice instead of declaring CC0.
        folder = create_fixture(self.root / "dictionary", "zh-zh")
        result = catalog.build(folder, manifest_path, self.root / "coverage")
        self.assertEqual("NOASSERTION", result["standards"][1]["license"])
        self.assertTrue((self.root / "coverage/licenses/COMMON-WORDS-SOURCE-NOTICE.txt").is_file())
        self.assertEqual(56789, result["counts"]["targets"])

    def test_word_table_incomplete_or_modified_source_is_rejected(self):
        path = self.root / "partial.body"
        path.write_bytes(b"index,word\n1,abc\n")
        sources.write_json(path.with_suffix(".json"), {"status": 200, "bytes": path.stat().st_size,
            "sha256": sources.sha256_file(path), "gitBlobSha": "self-authored"})
        with self.assertRaisesRegex(ValueError, "连续完整"):
            common.word_table(path, "mcc")
        path.write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "下载凭据"):
            common.word_table(path, "mcc")


if __name__ == "__main__":
    unittest.main()
