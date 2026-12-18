"""Large-input contracts exercised with tiny, self-authored local fixtures."""

import contextlib
import gzip
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_sources as sources


def entry(word, code="zh", gloss="自编格式示例。", **fields):
    return {"word": word, "lang_code": code, "lang": code, "pos": "noun",
            "senses": [{"glosses": [gloss]}], **fields}


class Response(io.BytesIO):
    def __init__(self, data, length=None):
        super().__init__(data)
        self.headers = {"Content-Length": str(len(data) if length is None else length),
                        "Last-Modified": "Tue, 10 Nov 2026 00:00:00 GMT", "ETag": '"fixture"'}

    def geturl(self):
        return sources.SOURCES["kaikki-zh"]["url"]

    def read(self, size=-1):
        if size <= 0 or size > sources.CHUNK_BYTES:
            raise AssertionError("Network downloads must use bounded reads")
        return super().read(size)


class DictionarySourcesTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def jsonl(self, records, name="input.jsonl.gz"):
        path = self.root / name
        data = b"".join((json.dumps(record, ensure_ascii=False) + "\n").encode("utf-8") for record in records)
        path.write_bytes(gzip.compress(data) if name.endswith(".gz") else data)
        return path

    def scan(self, path, **options):
        return sources.profile_source("kaikki-zh", path, self.root / "scratch", **options)

    def test_streaming_counts_distinct_words_without_merging_languages(self):
        records = [entry("中", sounds=[{"zh-pron": "zhōng"}]),
                   entry("中", gloss="达到目标。"), entry("中", code="cmn"),
                   entry("book", code="en"), entry("手紙", code="ja"), entry("bonjour", code="fr")]
        report = self.scan(self.jsonl(records))
        self.assertEqual(6, report["parsedRecords"])
        self.assertEqual(1, report["languageRecords"]["fr"])
        chinese = report["languages"]["zh"]["counts"]
        self.assertEqual(2, chinese["records"])
        self.assertEqual(1, chinese["distinctHeadwords"])
        self.assertEqual(1, chinese["distinctWithSounds"])
        self.assertEqual(1, report["languages"]["cmn"]["counts"]["distinctHeadwords"])
        self.assertTrue(report["complete"])
        self.assertEqual([], list((self.root / "scratch").iterdir()))

    def test_redirects_and_missing_glosses_are_not_counted_as_definitions(self):
        redirect = entry("發", gloss="发的另一种形式。")
        redirect["senses"][0]["form_of"] = [{"word": "发"}]
        no_gloss = entry("重", senses=[{"tags": ["no-gloss"]}])
        report = self.scan(self.jsonl([redirect, no_gloss, entry("中")]))
        counts = report["languages"]["zh"]["counts"]
        self.assertEqual(2, counts["withGloss"])
        self.assertEqual(1, counts["withNonRedirectGloss"])
        self.assertEqual(1, counts["distinctWithNonRedirectGloss"])
        self.assertEqual(1, counts["withoutGloss"])
        self.assertEqual(1, counts["redirectOnlyWithGloss"])

    def test_limits_and_preview_budget_do_not_change_totals(self):
        record = entry("book", code="en", gloss="示例" * 3000,
                       sounds=[{"ipa": "bʊk"}], categories=["x"] * 1000)
        report = self.scan(self.jsonl([record] * 40), sample_limit=2)
        self.assertEqual(40, report["probes"]["en"]["book"]["matches"])
        self.assertEqual(2, len(report["probes"]["en"]["book"]["samples"]))
        encoded = json.dumps(report, ensure_ascii=False).encode("utf-8")
        self.assertLess(len(encoded), 30000)
        self.assertLessEqual(report["previewBytes"], sources.MAX_PREVIEW_BYTES)
        self.assertNotIn("示例" * 1000, json.dumps(report, ensure_ascii=False))
        self.assertNotIn("示例", sources.summary(report))
        partial = self.scan(self.jsonl([entry("中")] * 3, "prefix.gz"), limit_lines=2, sample_limit=0)
        self.assertFalse(partial["complete"])
        self.assertEqual(2, partial["parsedRecords"])
        self.assertEqual([], partial["languages"]["zh"]["samples"])

    def test_preview_budget_is_global(self):
        report = {"previewBytes": sources.MAX_PREVIEW_BYTES, "previewsOmittedByBudget": 0}
        samples = []
        sources.add_preview(report, samples, {"line": 1, "record": "test"}, 2)
        self.assertEqual([], samples)
        self.assertEqual(1, report["previewsOmittedByBudget"])

    def test_audio_alone_is_not_a_text_reading_and_ruby_is_detected(self):
        record = entry("book", code="en", sounds=[{"audio": "example.ogg"}])
        self.assertFalse(sources.reading_signals(record, "en")["withReadingCandidate"])
        record["sounds"] = [{"ipa": "bʊk"}]
        self.assertTrue(sources.reading_signals(record, "en")["withReadingCandidate"])
        record = entry("中", sounds=[{"zh_pron": "zhōng", "tags": ["Mandarin", "Pinyin"]}])
        self.assertTrue(sources.reading_signals(record, "zh")["withReadingCandidate"])
        record["sounds"][0]["tags"] = ["Cantonese", "Pinyin"]
        self.assertFalse(sources.reading_signals(record, "zh")["withReadingCandidate"])
        record = entry("手紙", code="ja", forms=[{"form": "手紙", "ruby": [["手", "て"], ["紙", "がみ"]]}])
        self.assertTrue(sources.reading_signals(record, "ja")["withReadingCandidate"])

    def test_oversized_lines_are_drained_and_next_line_is_retained(self):
        stream = io.BytesIO(b"x" * 10000 + b"\n{}\n")
        self.assertEqual([(1, None), (2, b"{}\n")], list(sources.bounded_lines(stream, maximum=64)))

    def test_bad_lines_are_counted_without_dumping_raw_payload(self):
        path = self.root / "bad.jsonl"
        path.write_bytes(b"not-json-secret-payload\n[]\n{\"value\":NaN}\n" +
                         (json.dumps(entry("中"), ensure_ascii=False) + "\n").encode("utf-8"))
        report = self.scan(path)
        self.assertEqual(3, report["errors"]["invalidRecords"])
        self.assertEqual(1, report["parsedRecords"])
        self.assertNotIn("secret-payload", json.dumps(report))

    def test_corrupt_gzip_does_not_replace_previous_report(self):
        path = self.jsonl([entry("中")])
        path.write_bytes(path.read_bytes()[:-5])
        output = self.root / "report.json"
        output.write_bytes(b"previous-report")
        with contextlib.redirect_stderr(io.StringIO()), contextlib.redirect_stdout(io.StringIO()):
            result = sources.main(["profile", "--source", "kaikki-zh", "--input", str(path),
                                   "--output", str(output)])
        self.assertEqual(1, result)
        self.assertEqual(b"previous-report", output.read_bytes())

    def test_cedict_polyphony_comments_and_variant_references(self):
        path = self.root / "cedict.txt.gz"
        lines = "# 自编测试数据\n#! version=1\n中 中 [zhong1] /middle/center/\n中 中 [zhong4] /to hit/\n發 发 [[fa1]] /to send/\n髮 发 [fa4] /hair/\n髮 髪 [fa4] /variant of 髮|发[fa4]/\n"
        path.write_bytes(gzip.compress(lines.encode("utf-8")))
        report = sources.profile_source("cc-cedict", path, self.root / "scratch")
        self.assertEqual(5, report["parsedRecords"])
        self.assertEqual(2, report["counts"]["commentLines"])
        self.assertEqual(3, report["counts"]["distinctHeadwords"])
        self.assertEqual(2, report["counts"]["distinctWithNonRedirectGloss"])
        self.assertEqual(1, report["counts"]["version2ReadingRecords"])
        self.assertEqual(2, report["probes"]["zh"]["中"]["matches"])
        self.assertFalse(report["errors"])

    def test_download_cache_integrity_and_bounded_network_reads(self):
        data = gzip.compress(b"self-authored-test-data\n")
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            metadata = sources.fetch("kaikki-zh", self.root, opener=lambda *a, **k: Response(data))
            cached = sources.fetch("kaikki-zh", self.root, opener=lambda *a, **k: self.fail("unexpected network request"))
        self.assertEqual(metadata, cached)
        path = self.root / sources.SOURCES["kaikki-zh"]["filename"]
        self.assertEqual(data, path.read_bytes())
        path.write_bytes(data + b"tampered")
        with self.assertRaisesRegex(ValueError, "凭据"):
            sources.fetch("kaikki-zh", self.root)

    def test_failed_refresh_preserves_existing_snapshot_and_metadata(self):
        data = gzip.compress(b"self-authored-test-data\n")
        with contextlib.redirect_stdout(io.StringIO()):
            sources.fetch("kaikki-zh", self.root, opener=lambda *a, **k: Response(data))
        before = {p.name: p.read_bytes() for p in self.root.iterdir() if p.is_file()}
        with self.assertRaises(ValueError):
            sources.fetch("kaikki-zh", self.root, refresh=True,
                          opener=lambda *a, **k: Response(data[:-1], length=len(data)))
        self.assertEqual(before, {p.name: p.read_bytes() for p in self.root.iterdir() if p.is_file()})
        corrupted = data[:-8] + b"\0" * 8
        with self.assertRaises((OSError, EOFError)):
            sources.fetch("kaikki-zh", self.root, refresh=True,
                          opener=lambda *a, **k: Response(corrupted))
        self.assertEqual(before, {p.name: p.read_bytes() for p in self.root.iterdir() if p.is_file()})

    def test_unknown_probe_is_distinguished_from_zero_matches(self):
        report = self.scan(self.jsonl([entry("中")]))
        path = self.root / "report.json"
        sources.write_json(path, report)
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            result = sources.main(["show", "--report", str(path), "--word", "未采样词"])
        self.assertEqual(1, result)
        self.assertIn("未预设为探针", stderr.getvalue())
        self.assertEqual(0, report["probes"]["zh"]["行"]["matches"])

    def test_input_is_not_overwritten_by_report(self):
        path = self.jsonl([entry("中")])
        before = path.read_bytes()
        with contextlib.redirect_stderr(io.StringIO()):
            result = sources.main(["profile", "--source", "kaikki-zh", "--input", str(path),
                                   "--output", str(path)])
        self.assertEqual(1, result)
        self.assertEqual(before, path.read_bytes())


if __name__ == "__main__":
    unittest.main()
