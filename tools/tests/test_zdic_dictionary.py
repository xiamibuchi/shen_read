"""No network in tests: self-authored HTML, deterministic clocks and mock HTTP."""

import gzip
import json
import sqlite3
import sys
import tempfile
import unittest
import urllib.error
import urllib.parse
import zipfile
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources
import zdic_dictionary as zdic


def character_html(word="中", readings=("zhōng", "zhòng"), *, extra="", strokes=4):
    groups = "".join('<div class="jbjs-reading"><span class="jbjs-reading__py">' + text +
        '</span><ol><li><span class="jbjs-item__def">自编解释' + str(i) +
        '</span><span class="jbjs-item__eg">不应采集的例句</span></li></ol></div>' for i, text in enumerate(readings))
    return (f'<html><head><title>{word} - 自编测试</title></head><body><main id="main-content">'
        f'<img id="glyph-img" alt="{word}"><div class="char-meta"><div class="meta-row">'
        '<span class="meta-badge">部首</span><a class="meta-radical">丨</a>'
        f'<span class="meta-badge">总笔画</span><span class="meta-value">{strokes}</span></div>'
        '<div class="meta-row"><span class="meta-badge">字形结构</span><span class="meta-value">单一结构</span></div></div>'
        f'<section id="jbjs">{groups}{extra}</section><section class="gate-section"><span class="jbjs-item__def">不可采集</span></section>'
        '</main></body></html>').encode()


def word_html(word="读书"):
    return (f'<html><title>{word} - 自编测试</title><main id="main-content"><div class="word-headword-row">'
        f'<span class="dict-section__char">{word}</span><span class="word-headword-variant"><a title="繁体字形">讀書</a></span></div>'
        '<section id="xxjs"><div class="xxjs-reading-head"><span class="xxjs-reading__py">dú shū</span></div>'
        '<div class="xxjs-item__def">自编词义</div><div class="xxjs-citation">不采集引用</div></section>'
        '<section id="gyjs" class="gate-section"><div class="xxjs-item__def">付费内容</div></section></main></html>').encode()


class Clock:
    def __init__(self):
        self.value, self.sleeps = 1000.0, []

    def now(self):
        return self.value

    def sleep(self, seconds):
        self.sleeps.append(seconds)
        self.value += seconds


class Response:
    def __init__(self, server, body, status=200, headers=None):
        self.server, self.body, self.status = server, body, status
        self.headers = {"Content-Type": "text/html; charset=utf-8", **(headers or {})}

    def __enter__(self):
        self.server.active += 1
        assert self.server.active == 1, "overlapping network response"
        return self

    def __exit__(self, *args):
        self.server.active -= 1

    def read(self, maximum):
        self.server.clock.value += self.server.duration
        return self.body[:maximum]


class Server:
    def __init__(self, clock):
        self.clock, self.active, self.duration = clock, 0, 0.01
        self.calls, self.overrides = [], {}

    def open(self, request, timeout):
        self.calls.append((request.full_url, self.clock.now()))
        path = urllib.parse.unquote(urllib.parse.urlsplit(request.full_url).path)
        if path in self.overrides:
            value = self.overrides[path]
            if isinstance(value, Exception):
                raise value
            return Response(self, *value)
        if path == "/robots.txt":
            return Response(self, b"User-agent: *\nDisallow: /api/\nDisallow: /member/\n", headers={"Content-Type": "text/plain"})
        if path == "/terms/":
            return Response(self, "<p>自编条款测试：汉典奉行 CC0 1.0 公约。</p>".encode())
        if path == "/":
            return Response(self, b"<html>Self-authored fixture</html>")
        word = path.removeprefix("/hans/")
        return Response(self, character_html(word) if len(word) == 1 else word_html(word))


class ZdicTest(unittest.TestCase):
    def test_public_idiom_guoyu_and_labelled_traditional_are_extracted(self):
        html = (word_html().decode().replace('</main>',
            '<section id="cy"><div class="idiom-entry__line"><span class="idiom-entry__label">解释</span>'
            '<span class="idiom-entry__text">成语解释</span></div><div class="idiom-entry__line">'
            '<span class="idiom-entry__label">出处</span><span class="idiom-entry__text">不采集出处</span></div></section>'
            '<section id="gyjs"><div class="gy-reading"><span class="gy-reading__py">dú shū</span>'
            '<p class="gy-sense__def">国语解释</p><div class="gy-sense__cit">不采集书证</div></div></section></main>'))
        parsed = zdic.parse_page("读书", html.encode())["entry"]
        glosses = {s["gloss"] for s in parsed["senses"]}
        self.assertEqual({"自编词义", "成语解释", "国语解释"}, glosses)
        guoyu = next(s for s in parsed["senses"] if s["gloss"] == "国语解释")
        self.assertTrue(guoyu["readingIds"])
        character = character_html("中", extra='<div class="jbjs-reading"><header class="jbjs-reading__head">'
            '<span class="jbjs-ftz"><img title="繁体字">（忠）</span></header></div>')
        self.assertEqual(["忠"], zdic.parse_page("中", character)["entry"]["character"]["traditional"])

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.work = self.root / "work"
        self.control = self.root / "control"
        self.clock = Clock()
        self.server = Server(self.clock)
        self.client = self.new_client()
        self.reference = self.root / "references/manifest.json"
        self.reference.parent.mkdir()
        self.standards = {"format": "dictionary-common-reference", "formatVersion": 1, "sources": [
            {"id": "fixture-chars", "kind": "characters", "name": "自编名单", "version": "test", "sourceUrl": "https://example.org/char",
             "status": "pending", "expectedRecords": 3},
            {"id": "fixture-words", "kind": "words", "name": "自编名单", "version": "test", "sourceUrl": "https://example.org/word",
             "status": "pending", "expectedRecords": 2}]}
        # Entirely self-authored miniature standards; not claims about real membership.
        self.ready_reference("characters", [{"headword": w, "level": 1} for w in ("中", "重", "书", "龘")])
        self.ready_reference("words", [{"headword": "读书"}])
        self.reference.write_bytes(pack.json_bytes(self.standards))
        self.baseline = self.root / "baseline"
        (self.baseline / "entries").mkdir(parents=True)
        manifest = {"format": "basic-dictionary", "formatVersion": 1, "dictionaryId": "fixture.zh-en", "name": "Self-authored",
            "dataVersion": 1, "sourceLanguage": "zh", "targetLanguage": "en", "sources": [{"id": "fixture", "name": "fixture",
            "license": "CC0-1.0", "attribution": "Self-authored", "licenseFiles": ["licenses/FIXTURE.txt"]}]}
        (self.baseline / "manifest.json").write_bytes(pack.json_bytes(manifest))
        (self.baseline / "licenses").mkdir()
        (self.baseline / "licenses/FIXTURE.txt").write_text("Self-authored fixture", encoding="utf8")
        self.entries = [self.entry(word, i) for i, word in enumerate(("中", "重", "书", "读书", "龘"))]
        self.write_entries()

    def new_client(self):
        return zdic.Client(self.work, opener=self.server.open, clock=self.clock.now, monotonic=self.clock.now,
                           sleep=self.clock.sleep, control=self.control)

    def ready_reference(self, kind, rows):
        path = self.reference.parent / (kind + ".jsonl")
        path.write_bytes(b"".join(pack.json_bytes(row) for row in rows))
        source = next(s for s in self.standards["sources"] if s["kind"] == kind)
        source.update(status="ready", dataFile=path.name, sha256=sources.sha256_file(path), expectedRecords=len(rows))
        self.reference.write_bytes(pack.json_bytes(self.standards))

    def entry(self, word, i):
        return {"id": f"entry.{i}", "headword": word, "aliases": [], "readings": [],
            "senses": [{"id": "s_1", "readingIds": [], "gloss": "Self-authored English explanation"}], "sourceRefs": ["fixture"]}

    def write_entries(self):
        (self.baseline / "entries/part-0001.jsonl").write_bytes(b"".join(pack.json_bytes(e) for e in self.entries))

    def plan(self):
        return zdic.plan(self.work, [self.baseline], self.reference)

    def trial(self):
        self.plan()
        return zdic.trial(self.client, ["中", "重", "读书"])

    def test_fast_requests_slow_requests_and_restart_obey_five_seconds_after_completion(self):
        self.client.fetch(zdic.word_url("中"))
        self.client.fetch(zdic.word_url("重"))
        self.server.duration = 5
        self.new_client().fetch(zdic.word_url("书"))
        self.new_client().fetch(zdic.word_url("字"))
        audit = zdic.rate_audit(self.work)
        self.assertEqual(4, audit["networkRequests"])
        self.assertEqual(0, audit["violations"])
        self.assertGreaterEqual(audit["minimumGapAfterCompletionSeconds"], 5 - 1e-8)
        self.assertEqual(0, self.server.active)
        with self.assertRaises(ValueError):
            zdic.Client(self.work, interval=4.99)

    def test_workspace_change_cannot_bypass_shared_gate(self):
        self.client.fetch(zdic.word_url("中"))
        alternate = zdic.Client(self.root / "other", opener=self.server.open, clock=self.clock.now,
            monotonic=self.clock.now, sleep=self.clock.sleep, control=self.control)
        alternate.fetch(zdic.word_url("重"))
        self.assertAlmostEqual(5.01, self.server.calls[1][1] - self.server.calls[0][1])

    def test_new_five_second_policy_respects_last_old_one_second_request(self):
        self.control.mkdir(parents=True, exist_ok=True)
        finish = self.clock.now()
        sources.write_json(self.control / "rate.json", {"nextAllowedAt": finish + 1})
        (self.control / "requests.jsonl").write_bytes(pack.json_bytes({"startedAt": finish - 0.1,
            "finishedAt": finish, "status": 200, "minimumIntervalSeconds": 1}))
        self.new_client().fetch(zdic.word_url("中"))
        self.assertGreaterEqual(self.server.calls[0][1] - finish, 5)

    def test_ten_minute_boundary_pauses_one_minute_then_starts_new_cycle(self):
        self.assertEqual(600, zdic.ACTIVE_SECONDS)
        self.assertEqual(60, zdic.REST_SECONDS)
        self.client.fetch(zdic.word_url("中"))
        first = self.server.calls[0][1]
        self.clock.value = first + zdic.ACTIVE_SECONDS - 0.02
        self.client.fetch(zdic.word_url("重"))
        self.assertLess(self.server.calls[-1][1] - first, zdic.ACTIVE_SECONDS)
        self.clock.value = first + zdic.ACTIVE_SECONDS
        before = self.clock.now()
        self.client.fetch(zdic.word_url("书"))
        self.assertAlmostEqual(zdic.REST_SECONDS, self.server.calls[-1][1] - before)
        self.assertEqual(3, len(self.server.calls))
        self.assertLessEqual(max(self.clock.sleeps), 1)
        next_cycle = self.client.schedule["cycleStartedAt"]
        self.clock.value = next_cycle + zdic.ACTIVE_SECONDS
        self.client.fetch(zdic.word_url("字"))
        self.assertAlmostEqual(next_cycle + zdic.ACTIVE_SECONDS + zdic.REST_SECONDS, self.server.calls[-1][1])
        rests = (self.control / "rests.jsonl").read_text(encoding="utf8").splitlines()
        self.assertEqual(2, len(rests))

    def test_restart_and_alternate_workspace_preserve_due_cycle(self):
        self.client.fetch(zdic.word_url("中"))
        start = self.server.calls[0][1]
        self.clock.value = start + zdic.ACTIVE_SECONDS
        alternate = zdic.Client(self.root / "other", opener=self.server.open, clock=self.clock.now,
            monotonic=self.clock.now, sleep=self.clock.sleep, control=self.control)
        alternate.fetch(zdic.word_url("重"))
        self.assertAlmostEqual(start + zdic.ACTIVE_SECONDS + zdic.REST_SECONDS, self.server.calls[-1][1])

    def test_stop_during_periodic_rest_preserves_unfinished_rest_on_resume(self):
        self.client.fetch(zdic.word_url("中"))
        self.clock.value += zdic.ACTIVE_SECONDS
        pause_started = self.clock.now()
        def stopping_sleep(seconds):
            self.clock.sleep(seconds)
            (self.work / "STOP").write_text("stop")
        self.client.sleep = stopping_sleep
        with self.assertRaises(zdic.StopRequested):
            self.client.fetch(zdic.word_url("重"))
        self.assertEqual(1, len(self.server.calls))
        worker = pack.load_json((self.work / "worker-status.json").read_text(encoding="utf8"))
        self.assertEqual("resting", worker["state"])
        (self.work / "STOP").unlink()
        self.new_client().fetch(zdic.word_url("重"))
        self.assertAlmostEqual(pause_started + zdic.REST_SECONDS, self.server.calls[-1][1])

    def test_previous_longer_rest_is_not_shortened_by_schedule_change(self):
        self.client.fetch(zdic.word_url("中"))
        start = self.clock.now()
        sources.write_json(self.control / "schedule.json", {"cycleStartedAt": start - 1800,
            "restStartedAt": start, "restUntil": start + 120})
        self.new_client().fetch(zdic.word_url("重"))
        self.assertAlmostEqual(start + 120, self.server.calls[-1][1])

    def test_slow_request_crossing_cycle_boundary_finishes_before_full_rest(self):
        self.client.fetch(zdic.word_url("中"))
        self.clock.value = self.server.calls[0][1] + zdic.ACTIVE_SECONDS - 1
        self.server.duration = 5
        self.client.fetch(zdic.word_url("重"))
        finished = self.clock.now()
        self.client.fetch(zdic.word_url("书"))
        self.assertAlmostEqual(finished + zdic.REST_SECONDS, self.server.calls[-1][1])
        self.assertEqual(0, self.server.active)

    def test_crawl_delay_longer_than_five_seconds_is_preserved(self):
        self.server.overrides["/robots.txt"] = (b"User-agent: *\nCrawl-delay: 10\n",)
        zdic.worker_rules(self.client)
        self.assertEqual(10, self.client.interval)
        self.client.fetch(zdic.word_url("中"))
        self.client.fetch(zdic.word_url("重"))
        self.assertGreaterEqual(self.server.calls[-1][1] - self.server.calls[-2][1], 10.01 - 1e-8)
        self.assertEqual(0, zdic.rate_audit(self.work)["violations"])

    def test_rate_audit_retains_historical_two_second_rule(self):
        self.work.mkdir(exist_ok=True)
        rows = [{"startedAt": 10, "finishedAt": 10.1},
                {"startedAt": 11.6, "finishedAt": 11.7, "minimumIntervalSeconds": 1},
                {"startedAt": 12.7, "finishedAt": 12.8, "minimumIntervalSeconds": 1}]
        (self.work / "requests.jsonl").write_bytes(b"".join(pack.json_bytes(row) for row in rows))
        self.assertEqual(1, zdic.rate_audit(self.work)["violations"])

    def test_stop_during_cooldown_prevents_the_next_request(self):
        self.client.fetch(zdic.word_url("中"))
        def stopping_sleep(seconds):
            self.clock.sleep(seconds)
            (self.work / "STOP").write_text("stop")
        self.client.sleep = stopping_sleep
        with self.assertRaises(zdic.StopRequested):
            self.client.fetch(zdic.word_url("重"))
        self.assertEqual(1, len(self.server.calls))

    def test_single_process_lock_is_exclusive_and_releases(self):
        with zdic.single_process(self.control):
            with self.assertRaisesRegex(ValueError, "单进程"):
                with zdic.single_process(self.control):
                    self.fail("a second worker obtained the lock")
        with zdic.single_process(self.control):
            pass

    def test_cache_makes_no_request_and_tampering_is_rejected(self):
        self.client.fetch(zdic.word_url("中"))
        _, response = self.client.fetch(zdic.word_url("中"))
        self.assertTrue(response["cached"])
        self.assertEqual(1, len(self.server.calls))
        path = next((self.work / "pages").rglob("*.html.gz"))
        path.write_bytes(gzip.compress(b"changed"))
        with self.assertRaisesRegex(ValueError, "散列"):
            self.client.fetch(zdic.word_url("中"))

    def test_manual_redirects_are_rate_limited_and_protected_paths_never_requested(self):
        self.server.overrides["/hans/中"] = (b"", 301, {"Location": zdic.word_url("重")})
        _, meta = self.client.fetch(zdic.word_url("中"))
        self.assertEqual(zdic.word_url("重"), meta["resolvedUrl"])
        self.assertEqual(0, zdic.rate_audit(self.work)["violations"])
        self.server.overrides["/hans/书"] = (b"", 302, {"Location": "/api/private"})
        with self.assertRaisesRegex(ValueError, "超出"):
            self.client.fetch(zdic.word_url("书"))
        self.assertFalse(any("/api/" in url for url, _ in self.server.calls))
        for url in ("https://evil.example/", "http://zdic.net/", "https://zdic.net/hans/../member/"):
            with self.assertRaises(ValueError):
                self.client.fetch(url)

    def test_network_error_is_logged_without_automatic_retry(self):
        self.server.overrides["/hans/中"] = urllib.error.URLError("self-authored timeout")
        with self.assertRaises(urllib.error.URLError):
            self.client.fetch(zdic.word_url("中"))
        self.client.fetch(zdic.word_url("书"))
        self.assertEqual(2, len(self.server.calls))
        self.assertEqual(0, zdic.rate_audit(self.work)["violations"])

    def test_character_metadata_polyphony_and_member_examples_exclusion(self):
        hidden = '<div class="gate-section"><div class="jbjs-reading"><span class="jbjs-reading__py">secret</span><span class="jbjs-item__def">secret</span></div></div>'
        entry = zdic.parse_page("中", character_html(extra=hidden))["entry"]
        self.assertEqual({"radical": "丨", "strokes": 4, "structure": "单一结构"}, entry["character"])
        self.assertEqual(2, len(entry["senses"]))
        self.assertTrue(all(len(s["readingIds"]) == 1 for s in entry["senses"]))
        self.assertNotIn("secret", json.dumps(entry))
        self.assertNotIn("例句", json.dumps(entry, ensure_ascii=False))

    def test_word_variants_scoped_meaning_and_whitespace_pronunciation(self):
        entry = zdic.parse_page("读书", word_html())["entry"]
        self.assertEqual(["讀書"], entry["aliases"])
        self.assertEqual("dú shū", entry["readings"][0]["text"])
        self.assertEqual([entry["readings"][0]["id"]], entry["senses"][0]["readingIds"])
        self.assertNotIn("character", entry)
        self.assertEqual(1, len(entry["senses"]))

    def test_identity_layout_captcha_and_limits_stop_instead_of_faking_missing(self):
        for data in (character_html("重"), b"<html>changed layout</html>", '<title>安全验证</title>'.encode()):
            with self.assertRaises(ValueError):
                zdic.parse_page("中", data)
        with self.assertRaises(ValueError):
            zdic.parse_page("中", character_html(strokes=0))
        self.server.overrides["/hans/中"] = (b"x" * (zdic.MAX_PAGE_BYTES + 1),)
        with self.assertRaisesRegex(ValueError, "2 MiB"):
            self.client.fetch(zdic.word_url("中"))

    def test_plan_deduplicates_and_keeps_standard_missing_and_source_backlog(self):
        data = self.reference.parent / "characters.jsonl"
        data.write_bytes(b"".join(pack.json_bytes(r) for r in [{"headword": "中", "level": 1}, {"headword": "生", "level": 2}, {"headword": "龘", "level": 3}]))
        self.standards["sources"][0].update(status="ready", dataFile=data.name, sha256=sources.sha256_file(data), expectedRecords=3)
        self.reference.write_bytes(pack.json_bytes(self.standards))
        (self.baseline / "provenance").mkdir()
        (self.baseline / "provenance/records.jsonl").write_bytes(pack.json_bytes({"entryId": "not-yet-defined", "title": "𠮷"}))
        result = self.plan()
        self.assertEqual(3, result["targets"])
        with closing(zdic.connect(self.work, readonly=True)) as db:
            rows = dict(db.execute("SELECT word,category FROM queue"))
        self.assertEqual("common-character", rows["生"])
        self.assertEqual("common-word", rows["读书"])
        self.assertNotIn("龘", rows)
        self.assertNotIn("𠮷", rows)
        with self.assertRaisesRegex(ValueError, "已有计划"):
            self.plan()

    def test_robots_and_license_changes_stop_before_any_entry_requests(self):
        self.plan()
        self.server.overrides["/robots.txt"] = (b"User-agent: *\nDisallow: /hans/\n",)
        with self.assertRaisesRegex(ValueError, "robots"):
            zdic.trial(self.client, ["中", "重", "读书"])
        self.assertFalse(any("/hans/" in url for url, _ in self.server.calls))

    def test_non_cc0_terms_block_and_robots_redirect_target_is_checked(self):
        self.server.overrides["/terms/"] = (b"<p>Self-authored restrictive license fixture</p>",)
        with self.assertRaisesRegex(ValueError, "许可"):
            zdic.worker_rules(self.client)
        self.assertFalse(any("/hans/" in url for url, _ in self.server.calls))
        self.server.overrides["/hans/中"] = (b"", 302, {"Location": zdic.word_url("重")})
        with self.assertRaisesRegex(ValueError, "robots"):
            self.client.fetch(zdic.word_url("中"), allowed=lambda url: url != zdic.word_url("重"))
        self.assertFalse(any(url == zdic.word_url("重") for url, _ in self.server.calls))

    def test_404_is_retained_without_empty_dictionary_entry(self):
        self.trial()
        self.server.overrides["/hans/龘"] = (b"not found", 404)
        final = zdic.run(self.client)
        self.assertEqual(1, final["states"]["not-found"])
        zdic.export(self.work, self.root / "export", 1, references=self.reference)
        _, entries, _ = pack.read_source(self.root / "export")
        self.assertNotIn("龘", {e["headword"] for e in entries.values()})
        missing = [r for _, r in catalog.records(self.root / "export/provenance/not-found.jsonl")]
        self.assertEqual("龘", missing[0]["headword"])

    def test_trial_gate_resume_export_and_no_original_file_changes(self):
        original = sources.sha256_file(self.baseline / "entries/part-0001.jsonl")
        self.plan()
        with self.assertRaisesRegex(ValueError, "试运行"):
            zdic.run(self.client)
        self.assertEqual([], self.server.calls)
        receipt = zdic.trial(self.client, ["中", "重", "读书"])
        self.assertTrue(receipt["passed"])
        with self.assertRaisesRegex(ValueError, "尚未完成"):
            zdic.export(self.work, self.root / "not-complete", 1, references=self.reference)
        result = zdic.export(self.work, self.root / "preview", 1, references=self.reference, allow_partial=True)
        manifest, entries, licenses = pack.read_source(self.root / "preview")
        self.assertEqual(3, len(entries))
        self.assertTrue(manifest["sampleData"])
        self.assertIn("licenses/ZDIC-NOTICE.txt", licenses)
        self.assertEqual(6, result["counts"]["fieldsAvailableToFill"])
        first = zdic.run(self.client, max_items=1)
        self.assertEqual(1, first["states"]["pending"])
        final = zdic.run(self.new_client())
        self.assertEqual(5, final["states"]["parsed"])
        self.assertEqual("completed", final["worker"]["state"])
        zdic.export(self.work, self.root / "complete", 2, references=self.reference)
        full_manifest, full_entries, _ = pack.read_source(self.root / "complete")
        self.assertFalse(full_manifest["sampleData"])
        self.assertEqual(5, len(full_entries))
        self.assertEqual(original, sources.sha256_file(self.baseline / "entries/part-0001.jsonl"))
        self.assertEqual(0, final["network"]["violations"])

    def test_code_change_invalidates_trial_and_stop_prevents_requests(self):
        self.trial()
        (self.work / "STOP").write_text("stop")
        calls = len(self.server.calls)
        with self.assertRaisesRegex(ValueError, "停止标记"):
            zdic.run(self.client)
        (self.work / "STOP").unlink()
        with patch.object(zdic.sources, "sha256_file", return_value="changed"):
            with self.assertRaisesRegex(ValueError, "代码已变化"):
                zdic.run(self.client)
        self.assertEqual(calls, len(self.server.calls))

    def test_429_stops_once_and_manual_retry_obeys_retry_after(self):
        self.trial()
        with closing(zdic.connect(self.work)) as db:
            word = db.execute("SELECT word FROM queue WHERE status='pending' ORDER BY priority,word LIMIT 1").fetchone()[0]
        self.server.overrides["/hans/" + word] = (b"limited", 429, {"Retry-After": "600"})
        calls = len(self.server.calls)
        with self.assertRaisesRegex(ValueError, "429"):
            zdic.run(self.client)
        self.assertEqual(calls + 1, len(self.server.calls))
        with self.assertRaisesRegex(ValueError, "手动续跑"):
            zdic.run(self.client)
        last_start = self.server.calls[-1][1]
        del self.server.overrides["/hans/" + word]
        zdic.run(self.new_client(), retry_errors=True)
        self.assertGreaterEqual(self.server.calls[-2][1] - last_start, 600)
        self.assertEqual(0, zdic.rate_audit(self.work)["violations"])

    def test_conflicts_choose_zdic_and_alias_metadata_not_compared_to_wrong_glyph(self):
        self.entries = [self.entry("中", 0), self.entry("書", 1)]
        self.entries[0]["character"] = {"strokes": 9}
        self.entries[1].update(aliases=["书"], character={"strokes": 10})
        self.write_entries()
        self.plan()
        with closing(zdic.connect(self.work, readonly=True)) as db:
            diff = zdic.compare_candidate(db, "中", zdic.parse_page("中", character_html())["entry"])
            alias_diff = zdic.compare_candidate(db, "书", zdic.parse_page("书", character_html("书"))["entry"])
        self.assertEqual(9, diff["conflicts"][0]["current"][0])
        self.assertEqual(4, diff["conflicts"][0]["selected"])
        self.assertEqual("zdic", diff["conflicts"][0]["selectedSource"])
        self.assertEqual("zdic-preferred", diff["conflictPolicy"])
        self.assertEqual([], alias_diff["conflicts"])
        self.assertIn("character.strokes", [f["field"] for f in alias_diff["fillMissingFields"]])
        self.assertEqual(9, self.entries[0]["character"]["strokes"])

    def test_pending_standards_produce_no_targets_and_no_requests(self):
        for source in self.standards["sources"]:
            source["status"] = "pending"
        self.reference.write_bytes(pack.json_bytes(self.standards))
        result = self.plan()
        self.assertEqual(0, result["targets"])
        self.assertEqual("blocked-references", result["planningState"])
        for action in (lambda: zdic.trial(self.client), lambda: zdic.run(self.client),
                       lambda: zdic.probe(self.client, ["中"]),
                       lambda: zdic.export(self.work, self.root / "blocked", 1, references=self.reference, allow_partial=True)):
            with self.assertRaisesRegex(ValueError, "名单尚未就绪"):
                action()
        self.assertEqual([], self.server.calls)

    def test_restrict_legacy_queue_removes_rare_and_unknown_and_invalidates_trial(self):
        self.trial()
        with closing(zdic.connect(self.work)) as db:
            info = pack.load_json(db.execute("SELECT value FROM meta WHERE key='plan'").fetchone()[0].decode())
            info.pop("selection")
            db.execute("UPDATE meta SET value=? WHERE key='plan'", (pack.json_bytes(info),))
            db.execute("INSERT INTO queue(word,category,priority) VALUES ('𠮷','extension',100),('罕见词','unclassified',10100)")
            db.commit()
        with self.assertRaisesRegex(ValueError, "旧计划"):
            zdic.run(self.client)
        report = zdic.restrict_common(self.work, self.reference)
        self.assertEqual(2, report["removedTargets"])
        self.assertEqual(5, report["retainedTargets"])
        self.assertFalse(pack.load_json((self.work / "trial.json").read_text(encoding="utf8"))["passed"])
        with self.assertRaisesRegex(ValueError, "试运行"):
            zdic.run(self.client)
        zdic.trial(self.client, ["中", "重", "读书"])
        zdic.run(self.client)
        self.assertFalse(any("𠮷" in urllib.parse.unquote(u) or "罕见词" in urllib.parse.unquote(u) for u, _ in self.server.calls))

    def test_reference_refresh_retains_missing_targets_and_drops_removed_targets(self):
        self.trial()
        self.ready_reference("characters", [{"headword": w, "level": 1} for w in ("中", "重", "生")])
        report = zdic.restrict_common(self.work, self.reference)
        self.assertEqual(4, report["retainedTargets"])
        with closing(zdic.connect(self.work, readonly=True)) as db:
            rows = dict(db.execute("SELECT word,status FROM queue"))
        self.assertEqual("pending", rows["生"])
        self.assertEqual("parsed", rows["中"])
        self.assertNotIn("书", rows)
        calls = len(self.server.calls)
        self.standards["sources"][1]["status"] = "pending"
        self.reference.write_bytes(pack.json_bytes(self.standards))
        zdic.restrict_common(self.work, self.reference)
        with self.assertRaisesRegex(ValueError, "名单尚未就绪"):
            zdic.run(self.client)
        self.assertEqual(calls, len(self.server.calls))

    def test_export_uses_zdic_conflict_value_and_pinyin_and_definitions(self):
        self.entries[0]["character"] = {"strokes": 99}
        self.entries[0]["readings"] = [{"id": "r_old", "scheme": "pinyin", "text": "cuò"}]
        self.write_entries()
        self.trial()
        zdic.export(self.work, self.root / "preferred", 1, references=self.reference, allow_partial=True)
        _, entries, _ = pack.read_source(self.root / "preferred")
        entry = next(e for e in entries.values() if e["headword"] == "中")
        self.assertEqual(4, entry["character"]["strokes"])
        self.assertNotIn("cuò", [r["text"] for r in entry["readings"]])
        self.assertTrue(all(s["gloss"].startswith("自编解释") for s in entry["senses"]))
        report = [r for _, r in catalog.records(self.root / "preferred/provenance/comparison.jsonl") if r["word"] == "中"][0]
        self.assertEqual(4, report["conflicts"][0]["selected"])
        self.assertEqual([99], report["conflicts"][0]["current"])
        self.assertEqual("zdic-preferred", report["conflictPolicy"])
        runtime = self.root / "preferred.dictpack"
        release = pack.build(self.root / "preferred", runtime)
        self.assertTrue(release["sampleData"])
        with zipfile.ZipFile(runtime) as archive:
            database = self.root / "runtime.sqlite"
            database.write_bytes(archive.read("dictionary.sqlite"))
        with closing(sqlite3.connect(database)) as db:
            payload = pack.load_json(db.execute("SELECT payload_json FROM entries WHERE headword='中'").fetchone()[0])
        self.assertEqual(4, payload["character"]["strokes"])
        self.assertNotIn("cuò", [r["text"] for r in payload["readings"]])

    def test_unlisted_alias_is_not_an_extra_query_and_injected_queue_is_blocked(self):
        self.entries[2]["aliases"] = ["書"]
        self.write_entries()
        self.plan()
        with closing(zdic.connect(self.work)) as db:
            self.assertFalse(db.execute("SELECT 1 FROM queue WHERE word='書'").fetchone())
            db.execute("INSERT INTO queue(word,category,priority) VALUES ('𠮷','common-character',0)")
            db.commit()
        with self.assertRaisesRegex(ValueError, "未确认常用"):
            zdic.trial(self.client)
        self.assertEqual([], self.server.calls)


if __name__ == "__main__":
    unittest.main()
