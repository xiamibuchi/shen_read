"""No network: staged requests, exact retry limit, deletion evidence and barriers."""
import json
import sqlite3
import sys
import tempfile
import unittest
import urllib.error
import urllib.parse
import urllib.robotparser
from contextlib import closing
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import dictionary_pack as pack
import dictionary_sources as sources
import merge_common_dictionary as merge
import zdic_dictionary as zdic
import zdic_priority_collection as priority
import test_zdic_dictionary as fixtures


class PriorityTest(unittest.TestCase):
    def setUp(self):
        self.fixture = fixtures.ZdicTest("test_network_error_is_logged_without_automatic_retry")
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.client, self.work, self.server = self.fixture.client, self.fixture.work, self.fixture.server
        original = self.fixture.plan()
        with closing(zdic.connect(self.work)) as db:
            for word in ("中", "重", "书"):
                result = zdic.parse_page(word, fixtures.character_html(word))
                result.update(response={"url": zdic.word_url(word), "sha256": "old-page"}, termsSha256="old-terms", robotsSha256="old-robots")
                db.execute("UPDATE queue SET status='parsed',candidate=? WHERE word=?", (pack.json_bytes(result), word))
            db.commit()
        snap = self.fixture.root / "snapshot"
        (snap / "provenance").mkdir(parents=True)
        trace = []
        for word in ("中", "重", "书"):
            trace.append({"word": word, "category": "common-character", "result": "han-dian-and-local",
                "fields": {"character.traditional": {"source": "zhwiktionary"}}, "readings": [], "senses": []})
        trace.append({"word": "龘", "category": "common-character", "result": "missing"})
        (snap / "provenance/fields.jsonl").write_bytes(b"".join(pack.json_bytes(row) for row in trace))
        sources.write_json(snap / "provenance/source.json", {"snapshotPlanSha256": original["planSha256"],
            "counts": {"result_han-dian-and-local": 3, "result_missing": 1}})
        sources.write_json(snap / "manifest.json", {"dataVersion": 1})
        names = ("provenance/fields.jsonl", "provenance/source.json")
        sources.write_json(snap / "checksums.json", {"files": {name: {"bytes": (snap / name).stat().st_size,
            "sha256": sources.sha256_file(snap / name)} for name in names}})
        self.snapshot = snap
        self.plan = priority.create_plan(self.work, snap)
        self.rules = {"terms": {"sha256": "terms"}, "robotsSha256": "robots"}
        self.robots = urllib.robotparser.RobotFileParser()
        self.robots.parse(["User-agent: *", "Disallow: /api/"])

    def process(self, word, phase, required):
        with closing(zdic.connect(self.work)) as db:
            return priority.process_one(self.client, db, word, phase, required, self.rules, self.robots)

    def test_plan_whitelist_and_phase_one_gate_leave_phase_two_unvisited(self):
        self.assertEqual(3, self.plan["phase1Targets"])
        self.assertEqual(1, self.plan["phase2Targets"])
        receipt = priority.execute(self.client, trial=True)
        self.assertTrue(receipt["passed"])
        self.assertEqual(3, len(receipt["examples"]))
        result = priority.execute(self.client)
        self.assertEqual("paused-incomplete", result["worker"]["state"])
        self.assertEqual(3, result["phase1Incomplete"])
        self.assertEqual({"pending": 1}, result["phases"]["phase2"])
        self.assertFalse(any("/hans/龘" in urllib.parse.unquote(url) for url, _ in self.server.calls))
        with self.assertRaisesRegex(ValueError, "优先任务尚未结束"):
            zdic.run(self.client)

    def test_phase_two_starts_only_when_phase_one_fully_completed(self):
        with closing(zdic.connect(self.work)) as db:
            db.execute("UPDATE priority_tasks SET required=? WHERE phase=1", (pack.json_bytes(["character.strokes"]),))
            db.commit()
        self.server.overrides["/hans/龘"] = (b"not found", 404)
        receipt = priority.execute(self.client, trial=True)
        self.assertTrue(receipt["passed"])
        self.assertTrue(all(row["outcome"] == "complete" for row in receipt["examples"]))
        result = priority.execute(self.client)
        self.assertEqual("paused-unverified", result["worker"]["state"])
        self.assertEqual({"complete": 3}, result["phases"]["phase1"])
        self.assertEqual({"unverified": 1}, result["phases"]["phase2"])
        self.assertEqual(0, result["excluded"])

    def test_second_phase_trial_allows_404_and_keeps_it_unverified(self):
        with closing(zdic.connect(self.work)) as db:
            db.execute("UPDATE priority_tasks SET phase=2,status='pending' WHERE word IN ('中','重','书')")
            db.commit()
        self.server.overrides["/hans/中"] = (b"route snapshot missing", 404)
        receipt = priority.execute(self.client, trial=True)
        self.assertTrue(receipt["passed"])
        self.assertTrue(any(x["responseStatus"] == 404 and x["outcome"] == "unverified" for x in receipt["examples"]))
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual(0, db.execute("SELECT count(*) FROM priority_exclusions").fetchone()[0])
            self.assertTrue(db.execute("SELECT 1 FROM priority_uncertain WHERE word='中'").fetchone())

    def test_502_one_retry_obeys_five_second_interval_and_recovers(self):
        path = "/hans/中"
        original = self.server.open
        count = 0
        def opener(request, timeout):
            nonlocal count
            if urllib.parse.unquote(urllib.parse.urlsplit(request.full_url).path) == path:
                count += 1
                if count == 1:
                    self.server.overrides[path] = (b"502", 502)
                else:
                    self.server.overrides.pop(path, None)
            return original(request, timeout)
        self.client.opener = opener
        outcome, _ = self.process("中", 1, ["character.traditional"])
        self.assertEqual("incomplete", outcome)
        self.assertEqual(2, count)
        self.assertGreaterEqual(self.server.calls[-1][1] - self.server.calls[-2][1], 5.01 - 1e-8)
        self.assertEqual(0, zdic.rate_audit(self.work)["violations"])

    def test_two_502_pause_without_excluding_or_erasing_previous_data(self):
        self.server.overrides["/hans/中"] = (b"502", 502)
        with closing(zdic.connect(self.work, readonly=True)) as db:
            before = db.execute("SELECT candidate FROM queue WHERE word='中'").fetchone()[0]
        with self.assertRaisesRegex(ValueError, "失败两次"):
            self.process("中", 1, ["character.traditional"])
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual(("failed", 2), db.execute("SELECT status,attempts FROM priority_tasks WHERE word='中'").fetchone())
            self.assertEqual(before, db.execute("SELECT candidate FROM queue WHERE word='中'").fetchone()[0])
            self.assertEqual(0, db.execute("SELECT count(*) FROM priority_exclusions").fetchone()[0])
        self.assertEqual(2, len(self.server.calls))

    def test_404_phase_two_is_unverified_with_recoverable_evidence(self):
        self.server.overrides["/hans/龘"] = (b"self-authored missing", 404)
        outcome, detail = self.process("龘", 2, [])
        self.assertEqual("unverified", outcome)
        self.assertEqual("http-404", detail["evidence"])
        self.assertTrue((self.work / "priority-evidence" / (detail["evidenceBodySha256"] + ".html.gz")).is_file())
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual("unverified", db.execute("SELECT status FROM queue WHERE word='龘'").fetchone()[0])
            self.assertTrue(db.execute("SELECT 1 FROM targets WHERE word='龘'").fetchone())
            self.assertEqual(0, db.execute("SELECT count(*) FROM priority_exclusions").fetchone()[0])
            self.assertTrue(db.execute("SELECT 1 FROM priority_uncertain WHERE word='龘'").fetchone())

    def test_forged_502_cannot_pass_exclusion_export(self):
        with closing(zdic.connect(self.work)) as db:
            db.execute("INSERT INTO priority_exclusions VALUES (?,?,?)", ("龘", pack.json_bytes({"word": "龘",
                "evidence": "http-404", "response": {"status": 502}, "evidenceBodySha256": "0" * 64}), 0))
            db.commit()
            with self.assertRaisesRegex(ValueError, "不是明确未找到"):
                merge.export_exclusion(db, self.work, self.fixture.root, "龘")

    def test_phase_one_404_preserves_old_han_dian_candidate(self):
        self.server.overrides["/hans/中"] = (b"self-authored missing", 404)
        with closing(zdic.connect(self.work, readonly=True)) as db:
            old = db.execute("SELECT candidate FROM queue WHERE word='中'").fetchone()[0]
        outcome, _ = self.process("中", 1, ["character.traditional"])
        self.assertEqual("incomplete", outcome)
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual(old, db.execute("SELECT candidate FROM queue WHERE word='中'").fetchone()[0])
            self.assertEqual(0, db.execute("SELECT count(*) FROM priority_exclusions").fetchone()[0])

    def test_thinner_new_page_does_not_erase_prior_han_dian_fields(self):
        with closing(zdic.connect(self.work)) as db:
            raw = db.execute("SELECT candidate FROM queue WHERE word='中'").fetchone()[0]
            prior = pack.load_json(raw.decode())
            prior["entry"]["character"]["traditional"] = ["中"]
            db.execute("UPDATE queue SET candidate=? WHERE word='中'", (pack.json_bytes(prior),))
            db.commit()
        outcome, detail = self.process("中", 1, ["character.traditional"])
        self.assertEqual("complete", outcome)
        self.assertTrue(detail["retainedPrevious"])
        self.assertIn("character.traditional", detail["missingFromNewPage"])
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual(prior, pack.load_json(db.execute("SELECT candidate FROM queue WHERE word='中'").fetchone()[0].decode()))

    def test_two_timeouts_do_not_become_missing_or_excluded(self):
        self.server.overrides["/hans/龘"] = urllib.error.URLError("self-authored timeout")
        with self.assertRaisesRegex(ValueError, "失败两次"):
            self.process("龘", 2, [])
        self.assertEqual(2, len(self.server.calls))
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual("pending", db.execute("SELECT status FROM queue WHERE word='龘'").fetchone()[0])
            self.assertEqual(0, db.execute("SELECT count(*) FROM priority_exclusions").fetchone()[0])

    def test_unrecognizable_page_retries_once_then_pauses_without_exclusion(self):
        self.server.overrides["/hans/龘"] = (b"<html>unexpected layout</html>", 200)
        with self.assertRaisesRegex(ValueError, "失败两次"):
            self.process("龘", 2, [])
        self.assertEqual(2, len(self.server.calls))
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual("pending", db.execute("SELECT status FROM queue WHERE word='龘'").fetchone()[0])
            self.assertEqual(0, db.execute("SELECT count(*) FROM priority_exclusions").fetchone()[0])

    def test_policy_429_retry_obeys_server_delay(self):
        original = self.server.open
        calls = 0
        def opener(request, timeout):
            nonlocal calls
            if urllib.parse.urlsplit(request.full_url).path == "/robots.txt":
                calls += 1
                if calls == 1:
                    self.server.overrides["/robots.txt"] = (b"limited", 429, {"Retry-After": "600"})
                else:
                    self.server.overrides.pop("/robots.txt", None)
            return original(request, timeout)
        self.client.opener = opener
        priority.checked_rules(self.client)
        self.assertEqual(2, calls)
        robots_calls = [when for url, when in self.server.calls if urllib.parse.urlsplit(url).path == "/robots.txt"]
        self.assertGreaterEqual(robots_calls[1] - robots_calls[0], 600)

    def test_stop_during_retry_wait_does_not_consume_unsent_attempt(self):
        self.server.overrides["/hans/中"] = (b"502", 502)
        def stop_during_wait(seconds):
            self.fixture.clock.sleep(seconds)
            (self.work / "STOP").write_text("stop")
        self.client.sleep = stop_during_wait
        with self.assertRaises(zdic.StopRequested):
            self.process("中", 1, ["character.traditional"])
        with closing(zdic.connect(self.work, readonly=True)) as db:
            self.assertEqual(("pending", 1), db.execute("SELECT status,attempts FROM priority_tasks WHERE word='中'").fetchone())
        self.assertEqual(1, len(self.server.calls))

    def test_retry_after_is_respected(self):
        path = "/hans/中"
        original = self.server.open
        calls = 0
        def opener(request, timeout):
            nonlocal calls
            if urllib.parse.unquote(urllib.parse.urlsplit(request.full_url).path) == path:
                calls += 1
                if calls == 1:
                    self.server.overrides[path] = (b"limited", 429, {"Retry-After": "600"})
                else:
                    self.server.overrides.pop(path, None)
            return original(request, timeout)
        self.client.opener = opener
        self.process("中", 1, ["character.traditional"])
        self.assertGreaterEqual(self.server.calls[-1][1] - self.server.calls[-2][1], 600)


if __name__ == "__main__":
    unittest.main()
