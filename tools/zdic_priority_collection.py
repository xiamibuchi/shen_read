"""Serial two-stage HanDian work based on a verified merged-source snapshot."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import os
import shutil
import sqlite3
import sys
import tempfile
import time
import urllib.error
from collections import Counter
from contextlib import closing
from pathlib import Path

import dictionary_catalog as catalog
import dictionary_pack as pack
import dictionary_sources as sources
import zdic_dictionary as zdic

DEFAULT_SNAPSHOT = Path("build/dictionaries/common-merged-zh-zh-v2-verified")
MAX_ATTEMPTS = 2  # initial request plus exactly one retry


class RequestFailure(Exception):
    pass


def local_requirements(trace):
    result = [field for field, value in trace["fields"].items() if value["source"] != "zdic"]
    if any(row["source"] != "zdic" and not row.get("deduplicated") for row in trace["readings"]):
        result.append("readings")
    if any(row["source"] != "zdic" for row in trace["senses"]):
        result.append("senses")
    return sorted(set(result))


def missing_requirements(entry, required):
    missing = []
    for field in required:
        if field.startswith("character."):
            exists = field.split(".", 1)[1] in entry.get("character", {})
        elif field in ("readings", "senses"):
            exists = bool(entry.get(field))
        else:
            raise ValueError(f"未知的待补字段：{field}")
        if not exists:
            missing.append(field)
    return missing


def lost_prior_data(previous, current):
    """Never replace a successful older page with a thinner new page silently."""
    lost = ["character." + key for key in previous.get("character", {}) if key not in current.get("character", {})]
    for field in ("readings", "senses"):
        previous_ids = {item["id"] for item in previous[field]}
        current_ids = {item["id"] for item in current[field]}
        if not previous_ids <= current_ids:
            lost.append(field)
    if not set(previous["aliases"]) <= set(current["aliases"]):
        lost.append("aliases")
    return sorted(lost)


def create_plan(workspace, snapshot=DEFAULT_SNAPSHOT):
    workspace, snapshot = Path(workspace), Path(snapshot).resolve()
    summary_path = snapshot / "provenance/source.json"
    trace_path = snapshot / "provenance/fields.jsonl"
    checksums = pack.load_json((snapshot / "checksums.json").read_text(encoding="utf8"))
    for name, file in (("provenance/source.json", summary_path), ("provenance/fields.jsonl", trace_path)):
        record = checksums["files"][name]
        pack.require(file.is_file() and file.stat().st_size == record["bytes"] and sources.sha256_file(file) == record["sha256"],
                     "合并快照来源文件校验失败")
    summary = pack.load_json(summary_path.read_text(encoding="utf8"))
    with closing(zdic.connect(workspace)) as db:
        plan = zdic.require_common_plan(db)
        pack.require(plan["planSha256"] == summary["snapshotPlanSha256"], "合并快照与当前汉典计划不一致")
        pack.require(not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='priority_tasks'").fetchone(),
                     "已有优先任务；请使用 status 查看或按记录续跑")
        db.executescript("""BEGIN IMMEDIATE;
            CREATE TABLE priority_meta(key TEXT PRIMARY KEY,value BLOB) WITHOUT ROWID;
            CREATE TABLE priority_tasks(word TEXT PRIMARY KEY,phase INTEGER NOT NULL,required BLOB NOT NULL,
                status TEXT NOT NULL DEFAULT 'pending',attempts INTEGER NOT NULL DEFAULT 0,
                result BLOB,error TEXT,checked_at REAL) WITHOUT ROWID;
            CREATE INDEX priority_order ON priority_tasks(phase,status,word);
            CREATE TABLE priority_exclusions(word TEXT PRIMARY KEY,evidence BLOB NOT NULL,excluded_at REAL NOT NULL) WITHOUT ROWID;
            CREATE TABLE priority_uncertain(word TEXT PRIMARY KEY,evidence BLOB NOT NULL,original_excluded_at REAL NOT NULL,reclassified_at REAL NOT NULL) WITHOUT ROWID;
        """)
        counts = Counter()
        for _, trace in catalog.records(trace_path):
            if trace["result"] == "han-dian-and-local":
                phase, required = 1, local_requirements(trace)
                pack.require(required, "混合来源词条没有识别到本地字段")
            elif trace["result"] == "missing":
                phase, required = 2, []
            else:
                continue
            word = trace["word"]
            queue = db.execute("SELECT category,status FROM queue WHERE word=?", (word,)).fetchone()
            pack.require(queue and queue[0] == trace["category"], "快照词头不属于当前标准目标")
            if phase == 1:
                pack.require(queue[1] == "parsed", "混合来源项不再具有汉典结果，需重新生成快照")
            else:
                pack.require(queue[1] != "parsed", "缺项现已有汉典内容；请重新生成合并快照，不能按旧快照删除")
            db.execute("INSERT INTO priority_tasks(word,phase,required) VALUES (?,?,?)", (word, phase, pack.json_bytes(required)))
            counts[str(phase)] += 1
        pack.require(counts["1"] == summary["counts"]["result_han-dian-and-local"] and
                     counts["2"] == summary["counts"]["result_missing"], "快照目标数量与来源统计不一致")
        metadata = {"format": "zdic-priority-plan", "version": 1, "snapshotPlanSha256": plan["planSha256"],
            "snapshotSourceSha256": sources.sha256_file(summary_path), "snapshotTraceSha256": sources.sha256_file(trace_path),
            "snapshotDataVersion": pack.load_json((snapshot / "manifest.json").read_text(encoding="utf8"))["dataVersion"],
            "phase1Targets": counts["1"], "phase2Targets": counts["2"], "intervalSeconds": zdic.MIN_INTERVAL,
            "maximumAttempts": MAX_ATTEMPTS, "activeSeconds": zdic.ACTIVE_SECONDS, "restSeconds": zdic.REST_SECONDS,
            "note": "阶段一所有本地补充字段均由汉典补齐后进入阶段二；未补齐时保留原值并暂停。阶段二明确未找到才排除，保留证据和标准原表。"}
        metadata["sha256"] = hashlib.sha256(pack.json_bytes(metadata)).hexdigest()
        db.execute("INSERT INTO priority_meta VALUES (?,?)", ("plan", pack.json_bytes(metadata)))
        db.commit()
    sources.write_json(workspace / "priority-plan.json", metadata)
    return metadata


def status(workspace):
    with closing(zdic.connect(workspace, readonly=True)) as db:
        plan = pack.load_json(db.execute("SELECT value FROM priority_meta WHERE key='plan'").fetchone()[0].decode())
        phases = {"phase1": {}, "phase2": {}}
        for phase, state, count in db.execute("SELECT phase,status,count(*) FROM priority_tasks GROUP BY phase,status"):
            phases[f"phase{phase}"][state] = count
        exclusions = db.execute("SELECT count(*) FROM priority_exclusions").fetchone()[0]
        errors = [{"word": word, "phase": phase, "attempts": attempts, "error": error}
                  for word, phase, attempts, error in db.execute("SELECT word,phase,attempts,error FROM priority_tasks WHERE status='failed' ORDER BY phase,word LIMIT 5")]
        incomplete = db.execute("SELECT count(*) FROM priority_tasks WHERE phase=1 AND status='incomplete'").fetchone()[0]
        unresolved = [{"word": word, "remainingFields": pack.load_json(raw.decode()).get("remainingFields", [])}
                      for word, raw in db.execute("SELECT word,result FROM priority_tasks WHERE phase=1 AND status='incomplete' ORDER BY word LIMIT 5")]
    worker_path = Path(workspace) / "priority-worker-status.json"
    worker = pack.load_json(worker_path.read_text(encoding="utf8")) if worker_path.exists() else None
    global_path = Path(workspace) / "worker-status.json"
    if worker and global_path.exists():
        current = pack.load_json(global_path.read_text(encoding="utf8"))
        if current.get("pid") == worker.get("pid") and current.get("state") == "resting":
            worker = {**worker, "state": "resting", "restUntil": current["restUntil"], "reason": current["reason"]}
    network = zdic.rate_audit(workspace)
    previous, minimum, requests, violations = None, None, 0, 0
    log = Path(workspace) / "requests.jsonl"
    if log.exists():
        with log.open(encoding="utf8") as stream:
            for line in stream:
                record = json.loads(line)
                if previous is not None and record.get("minimumIntervalSeconds", 0) >= 5:
                    gap = record["startedAt"] - previous
                    minimum = gap if minimum is None else min(minimum, gap)
                    requests += 1
                    violations += gap < 5 - 0.000001
                previous = record["finishedAt"]
    network["fiveSecondPolicy"] = {"requests": requests, "minimumGapAfterCompletionSeconds": minimum, "violations": violations}
    return {"plan": plan, "phases": phases, "excluded": exclusions, "phase1Incomplete": incomplete,
            "failedExamples": errors, "incompleteExamples": unresolved, "worker": worker, "network": network}


def worker_status(client, state, **details):
    value = {"state": state, "pid": os.getpid(), "updatedAt": client.clock(), "intervalSeconds": client.interval,
             "activeSeconds": zdic.ACTIVE_SECONDS, "restSeconds": zdic.REST_SECONDS, **details}
    sources.write_json(client.directory / "priority-worker-status.json", value)
    zdic.set_worker_status(client, state, priority=True, **details)


def fetch_result(client, word, rules, robots):
    url = zdic.word_url(word)
    pack.require(robots.can_fetch(zdic.USER_AGENT, url), f"robots.txt 禁止查询 {word}")
    data, meta = client.fetch(url, refresh=True, allowed=lambda target: robots.can_fetch(zdic.USER_AGENT, target))
    if meta["status"] in (403, 429, 503):
        # Respect explicit server backoff and keep the site's protective gate intact.
        delay = zdic.protective_backoff(client, meta)
        raise RequestFailure(f"HTTP {meta['status']}，按站点保护规则至少等待 {int(delay)} 秒")
    if meta["status"] == 404:
        result = {"status": "not-found", "word": word, "evidence": "http-404"}
    elif meta["status"] == 200:
        pack.require("html" in meta["contentType"].lower(), "词条未返回 HTML，停止运行")
        result = zdic.parse_page(word, data)
        if result["status"] == "not-found":
            result["evidence"] = "explicit-no-result-page"
    else:
        raise RequestFailure(f"HTTP {meta['status']}")
    result.update(response=meta, termsSha256=rules["terms"]["sha256"], robotsSha256=rules["robotsSha256"])
    if result["status"] == "not-found":
        evidence_dir = client.directory / "priority-evidence"
        evidence_dir.mkdir(parents=True, exist_ok=True)
        evidence_path = evidence_dir / (meta["sha256"] + ".html.gz")
        if evidence_path.exists():
            pack.require(hashlib.sha256(gzip.decompress(evidence_path.read_bytes())).hexdigest() == meta["sha256"], "缺项证据缓存散列不符")
        else:
            with tempfile.TemporaryDirectory(prefix="evidence-", dir=evidence_dir) as temp:
                staged = Path(temp) / "body.gz"
                staged.write_bytes(gzip.compress(data, mtime=0))
                staged.replace(evidence_path)
        result["evidenceBodySha256"] = meta["sha256"]
    return result


def process_one(client, db, word, phase, required, rules, robots):
    """Persist the attempt count before opening the socket, including across crashes."""
    while True:
        attempts = db.execute("SELECT attempts FROM priority_tasks WHERE word=?", (word,)).fetchone()[0]
        pack.require(attempts < MAX_ATTEMPTS, "该项已达到两次请求上限，停止等待人工检查")
        attempts += 1
        db.execute("UPDATE priority_tasks SET attempts=?,error=NULL WHERE word=?", (attempts, word))
        db.commit()
        requests_before = client.network_requests_started
        try:
            result = fetch_result(client, word, rules, robots)
            break
        except zdic.StopRequested:
            if client.network_requests_started == requests_before:
                db.execute("UPDATE priority_tasks SET attempts=attempts-1 WHERE word=?", (word,))
                db.commit()
            raise
        except (RequestFailure, urllib.error.URLError, TimeoutError, OSError, ValueError) as error:
            text = str(error)
            if attempts == MAX_ATTEMPTS:
                db.execute("UPDATE priority_tasks SET status='failed',error=?,checked_at=? WHERE word=?", (text, client.clock(), word))
                db.commit()
                raise ValueError(f"{word} 请求失败两次，已暂停：{text}") from error
            db.execute("UPDATE priority_tasks SET error=? WHERE word=?", (text, word))
            db.commit()
            worker_status(client, "retrying", word=word, phase=phase, attempts=attempts, error=text)
            print(f"{word} 请求失败，等待限速后仅重试一次：{text}", flush=True)
    if phase == 1:
        # A transient 404 must not erase the prior successful HanDian candidate.
        prior_raw = db.execute("SELECT candidate FROM queue WHERE word=? AND status='parsed'", (word,)).fetchone()
        pack.require(prior_raw and prior_raw[0], "第一阶段原汉典数据缺失，停止以避免覆盖")
        prior = pack.load_json(prior_raw[0].decode())
        retained, lost = False, []
        if result["status"] == "parsed":
            lost = lost_prior_data(prior["entry"], result["entry"])
            retained = bool(lost)
            selected = prior["entry"] if retained else result["entry"]
            remaining = missing_requirements(selected, required)
            if not retained:
                comparison = zdic.compare_candidate(db, word, result["entry"])
                db.execute("UPDATE queue SET status='parsed',candidate=?,comparison=?,error=NULL,checked_at=? WHERE word=?",
                           (pack.json_bytes(result), pack.json_bytes(comparison), client.clock(), word))
        else:
            retained = True
            remaining = required
        outcome = "complete" if not remaining else "incomplete"
        details = {"status": result["status"], "remainingFields": remaining, "attempts": attempts,
                   "response": result["response"], "evidence": result.get("evidence"),
                   "retainedPrevious": retained, "missingFromNewPage": lost}
    elif result["status"] == "not-found":
        outcome = "unverified"
        details = {"word": word, "status": "unverified", "reason": "路由返回未找到，仍需核实网页搜索和本地释义", "evidence": result["evidence"],
                   "response": result["response"], "evidenceBodySha256": result["evidenceBodySha256"],
                   "termsSha256": result["termsSha256"], "robotsSha256": result["robotsSha256"]}
        now = client.clock()
        db.execute("CREATE TABLE IF NOT EXISTS priority_uncertain(word TEXT PRIMARY KEY,evidence BLOB NOT NULL,original_excluded_at REAL NOT NULL,reclassified_at REAL NOT NULL) WITHOUT ROWID")
        db.execute("INSERT INTO priority_uncertain VALUES (?,?,?,?)", (word, pack.json_bytes(details), now, now))
        db.execute("UPDATE queue SET status='unverified',error=NULL,checked_at=? WHERE word=?", (now, word))
    else:
        outcome = "complete"
        details = {"status": result["status"], "attempts": attempts, "response": result["response"]}
        comparison = zdic.compare_candidate(db, word, result["entry"])
        db.execute("UPDATE queue SET status='parsed',candidate=?,comparison=?,error=NULL,checked_at=? WHERE word=?",
                   (pack.json_bytes(result), pack.json_bytes(comparison), client.clock(), word))
    db.execute("UPDATE priority_tasks SET status=?,result=?,error=NULL,checked_at=? WHERE word=?",
               (outcome, pack.json_bytes(details), client.clock(), word))
    db.commit()
    return outcome, details


def checked_rules(client):
    """Retry one transient policy-page failure, while preserving the normal gate."""
    for attempt in range(MAX_ATTEMPTS):
        try:
            return zdic.worker_rules(client, refresh=attempt > 0)
        except zdic.StopRequested:
            raise
        except (urllib.error.URLError, TimeoutError, OSError, ValueError) as error:
            message = str(error)
            transient = not isinstance(error, ValueError) or "HTTP " in message
            if not transient or attempt + 1 == MAX_ATTEMPTS:
                raise
            worker_status(client, "retrying-policy", attempts=attempt + 1, error=message)
            print(f"站点规则请求失败，按限速仅重试一次：{message}", flush=True)
    raise AssertionError("unreachable")


def execute(client, *, trial=False, max_items=None):
    receipt_path = client.directory / "priority-trial.json"
    pack.require(not (client.directory / "STOP").exists(), "存在停止标记，未开始优先采集")
    if max_items is not None:
        pack.integer(max_items, "max-items")
    with closing(zdic.connect(client.directory)) as db:
        zdic.require_common_plan(db)
        plan = pack.load_json(db.execute("SELECT value FROM priority_meta WHERE key='plan'").fetchone()[0].decode())
        if not trial:
            pack.require(receipt_path.is_file(), "必须先对优先任务进行小批试运行")
            receipt = pack.load_json(receipt_path.read_text(encoding="utf8"))
            pack.require(receipt.get("passed") and receipt.get("planSha256") == plan["sha256"]
                         and receipt.get("workerSha256") == sources.sha256_file(Path(__file__))
                         and receipt.get("adapterSha256") == sources.sha256_file(Path(zdic.__file__)),
                         "优先任务计划或工具已变化，必须重新试运行")
        failed = db.execute("SELECT word FROM priority_tasks WHERE status='failed' LIMIT 1").fetchone()
        pack.require(not failed, "优先任务存在已暂停的失败项，请先检查错误；不会自动开始新一轮重试")
        if trial:
            pending1 = db.execute("SELECT count(*) FROM priority_tasks WHERE phase=1 AND status='pending'").fetchone()[0]
            pending2 = db.execute("SELECT count(*) FROM priority_tasks WHERE phase=2 AND status='pending'").fetchone()[0]
            incomplete1 = db.execute("SELECT count(*) FROM priority_tasks WHERE phase=1 AND status='incomplete'").fetchone()[0]
            pack.require(pending1 >= 3 or (pending1 == 0 and incomplete1 == 0 and pending2 >= 3), "试运行需要同一阶段至少 3 个待处理项")
            sources.write_json(receipt_path, {"passed": False, "state": "running"})
        worker_status(client, "checking-policy", trial=trial)
        try:
            rules, robots = checked_rules(client)
        except Exception as error:
            worker_status(client, "failed", error=str(error), reason="站点规则检查失败")
            raise
        policy_checked = client.monotonic()
        count, outcomes, examples = 0, Counter(), []
        cache_bytes = sum(path.stat().st_size for path in (client.directory / "pages").rglob("*") if path.is_file())
        cache_delta = client.cache_delta
        limit = 3 if trial else max_items
        worker_status(client, "trial-running" if trial else "running", checkedThisRun=0)
        print(f"优先任务开始：5 秒间隔；每 10 分钟休息 1 分钟；每项最多请求两次；PID {os.getpid()}", flush=True)
        try:
            while limit is None or count < limit:
                if (client.directory / "STOP").exists():
                    worker_status(client, "stopped", checkedThisRun=count, reason="收到停止标记")
                    return status(client.directory)
                pack.require(cache_bytes <= 5 * 1024**3, "页面缓存达到 5 GiB 上限，停止")
                pack.require(shutil.disk_usage(client.directory).free > 512 * 1024**2, "工作磁盘剩余不足 512 MiB，停止")
                if client.monotonic() - policy_checked >= 23 * 3600:
                    rules, robots = checked_rules(client)
                    policy_checked = client.monotonic()
                row = db.execute("SELECT word,phase,required FROM priority_tasks WHERE phase=1 AND status='pending' ORDER BY word LIMIT 1").fetchone()
                if row is None:
                    incomplete = db.execute("SELECT count(*) FROM priority_tasks WHERE phase=1 AND status='incomplete'").fetchone()[0]
                    if incomplete:
                        worker_status(client, "paused-incomplete", checkedThisRun=count, phase1Incomplete=incomplete,
                                      reason="第一阶段仍有本地字段无法从汉典补齐；按顺序暂停，尚未进入第二阶段")
                        return status(client.directory)
                    row = db.execute("SELECT word,phase,required FROM priority_tasks WHERE phase=2 AND status='pending' ORDER BY word LIMIT 1").fetchone()
                    if row is None:
                        unverified = db.execute("SELECT count(*) FROM priority_tasks WHERE status='unverified'").fetchone()[0]
                        marked = db.execute("SELECT count(*) FROM priority_tasks WHERE status='excludable'").fetchone()[0]
                        if unverified or marked:
                            worker_status(client, "paused-unverified", checkedThisRun=count, unverified=unverified, excludable=marked,
                                          reason="待核实及可排除标记均已保留，已完成本轮可采集项目")
                        else:
                            worker_status(client, "completed", checkedThisRun=count)
                        return status(client.directory)
                word, phase, raw_required = row
                outcome, details = process_one(client, db, word, phase, pack.load_json(raw_required.decode()), rules, robots)
                count += 1
                outcomes[outcome] += 1
                cache_bytes += client.cache_delta - cache_delta
                cache_delta = client.cache_delta
                if trial:
                    examples.append({"word": word, "phase": phase, "outcome": outcome,
                                     "responseStatus": details["response"]["status"], "remainingFields": details.get("remainingFields", [])})
                worker_status(client, "trial-running" if trial else "running", word=word, phase=phase, checkedThisRun=count, lastResult=outcome)
                if count % 50 == 0:
                    print(f"本次已处理 {count} 项；阶段 {phase}：{word}（{outcome}）", flush=True)
            if trial:
                audit = zdic.rate_audit(client.directory)
                pack.require(count == 3 and all(x["responseStatus"] in (200, 404) for x in examples), "试运行未取得三个可验证页面，禁止开始全量")
                pack.require(audit["violations"] == 0, "请求间隔审计异常，禁止开始全量")
                receipt = {"passed": True, "planSha256": plan["sha256"], "workerSha256": sources.sha256_file(Path(__file__)),
                    "adapterSha256": sources.sha256_file(Path(zdic.__file__)), "examples": examples, "network": audit,
                    "intervalSeconds": client.interval, "activeSeconds": zdic.ACTIVE_SECONDS, "restSeconds": zdic.REST_SECONDS}
                sources.write_json(receipt_path, receipt)
                worker_status(client, "trial-passed", checkedThisRun=count)
                return receipt
            worker_status(client, "paused-budget", checkedThisRun=count, reason="达到本次处理上限")
            return status(client.directory)
        except zdic.StopRequested:
            worker_status(client, "stopped", checkedThisRun=count, reason="收到停止标记")
            return status(client.directory)
        except Exception as error:
            if trial:
                sources.write_json(receipt_path, {"passed": False, "error": str(error), "examples": examples})
            worker_status(client, "failed", checkedThisRun=count, error=str(error))
            raise


def main(argv=None):
    parser = argparse.ArgumentParser(description="汉典优先采集：先补齐 937 项，再核查 7126 项缺项")
    parser.add_argument("--workspace", type=Path, default=Path("build/dictionary-sources/zdic"))
    sub = parser.add_subparsers(dest="command", required=True)
    plan = sub.add_parser("plan")
    plan.add_argument("--snapshot", type=Path, default=DEFAULT_SNAPSHOT)
    sub.add_parser("trial")
    run = sub.add_parser("run")
    run.add_argument("--max-items", type=int)
    run.add_argument("--export-on-complete", type=Path, help="两个阶段都完成后生成排除缺项的新词库")
    run.add_argument("--data-version", type=int, help="新词库的递增数据版本")
    run.add_argument("--wiki", type=Path, default=Path("build/dictionaries/zhwiktionary-zh-zh-v1-release"))
    run.add_argument("--cedict", type=Path, default=Path("build/dictionaries/cc-cedict-zh-en-v2-verified"))
    run.add_argument("--references", type=Path, default=zdic.DEFAULT_REFERENCES)
    sub.add_parser("status")
    sub.add_parser("stop")
    args = parser.parse_args(argv)
    try:
        if args.command == "status":
            result = status(args.workspace)
        elif args.command == "stop":
            pack.require((args.workspace / "queue.sqlite").is_file(), "该目录没有采集计划")
            sources.write_json(args.workspace / "STOP", {"requestedAt": time.time()})
            result = {"state": "stop-requested", "message": "当前请求完成后停止"}
        else:
            with zdic.single_process(zdic.CONTROL):
                client = zdic.Client(args.workspace)
                if args.command == "plan":
                    result = create_plan(args.workspace, args.snapshot)
                else:
                    if args.command == "run":
                        pack.require(bool(args.export_on_complete) == bool(args.data_version), "自动导出须同时指定目录和数据版本")
                        if args.export_on_complete:
                            pack.integer(args.data_version, "dataVersion")
                            target = args.export_on_complete.resolve()
                            pack.require(not target.exists() and not target.with_name(target.name + ".source.zip").exists()
                                         and not target.with_name(target.name + ".dictpack").exists(), "自动导出目标已存在")
                    result = execute(client, trial=args.command == "trial", max_items=getattr(args, "max_items", None))
                    if args.command == "run" and args.export_on_complete and result.get("worker", {}).get("state") == "completed":
                        import merge_common_dictionary as merge
                        worker_status(client, "building-output", reason="两阶段已完成，正在生成新词库")
                        try:
                            exported = merge.build(args.workspace, args.wiki, args.cedict, args.references,
                                                   args.export_on_complete, args.data_version)
                        except Exception as error:
                            worker_status(client, "failed-output", error=str(error), reason="采集已完成，词库导出失败")
                            raise
                        worker_status(client, "completed", output=exported["output"], runtime=exported["runtime"],
                                      excluded=exported["counts"].get("excludedTargets", 0))
                        result = status(args.workspace)
                        result["export"] = exported
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return 0
    except KeyboardInterrupt:
        print("优先采集已中断，已保留进度。", file=sys.stderr)
        return 130
    except (ValueError, OSError, urllib.error.URLError, sqlite3.Error, KeyError, TypeError) as error:
        print(f"优先采集停止：{error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
