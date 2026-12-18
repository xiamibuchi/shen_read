"""Serve deterministic book sources and run their Maestro UI acceptance flow."""
from __future__ import annotations

import argparse
from collections import Counter
from datetime import datetime
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import subprocess
import threading
from urllib.parse import urlsplit
from uuid import uuid4
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
APP_ID = "io.shenread.app.debug"
MODES = ("CSS", "XPATH", "JSON")


def write_json(path: Path, value: object) -> None:
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


class Fixture:
    def __init__(self, run_id: str):
        self.prefix = f"MaestroSource-{run_id}"
        self.books = {mode: f"Maestro{mode}-{run_id}" for mode in MODES}
        self.sources: list[dict] = []
        self.requests: Counter = Counter()
        self.responses: dict[str, tuple[str, bytes]] = {}

    def configure(self, base: str) -> None:
        for mode in MODES:
            path = f"/{mode.lower()}"
            title = self.books[mode]
            url = base + path
            search = {"bookList": ".books li", "name": "a@text", "bookUrl": "a@href"}
            if mode == "XPATH":
                search = {"bookList": "@XPath://li", "name": "@XPath://a/text()",
                          "bookUrl": "@XPath://a/@href"}
            elif mode == "JSON":
                search = {"bookList": "$.books[*]", "name": "$.name", "bookUrl": "$.url"}
            source = {
                "bookSourceUrl": url, "bookSourceName": f"{self.prefix}-{mode}",
                "enabled": True, "enabledExplore": True,
                "searchUrl": url + "/search?q={{key}}",
                "exploreUrl": "固定分类::" + url + "/explore?page={{page}}",
                "ruleSearch": search,
                "ruleExplore": {"bookList": ".books li", "name": "a@text", "bookUrl": "a@href"},
                "ruleBookInfo": {"name": "h1@text", "author": ".author@text", "intro": ".intro@text"},
                "ruleToc": {"chapterList": ".toc a", "chapterName": "text", "chapterUrl": "href"},
                "ruleContent": {"content": "#content@text"},
            }
            self.sources.append(source)
            listing = f'<ul class="books"><li><a href="{path}/book">{title}</a></li></ul>'
            self.add(path + "/search", {"books": [{"name": title, "url": path + "/book"}]}
                     if mode == "JSON" else listing)
            self.add(path + "/explore", listing)
            self.add(path + "/book", f'<h1>{title}</h1><span class="author">固定作者</span>'
                     '<p class="intro">固定简介：用于书源兼容验收。</p>'
                     f'<div class="toc"><a href="{path}/chapter">第一章 固定章节</a></div>')
            paragraphs = "".join(f"<p>段落{i}：这是本地固定书源正文，用于验证目录和正文请求成功。</p>"
                                 for i in range(1, 121))
            self.add(path + "/chapter", f'<div id="content">{paragraphs}</div>')
        self.add("/sources.json", self.sources)

    def add(self, path: str, value: object) -> None:
        is_json = not isinstance(value, str)
        body = json.dumps(value, ensure_ascii=False) if is_json else value
        self.responses[path] = ("application/json" if is_json else "text/html", body.encode("utf-8"))


def make_server(fixture: Fixture) -> ThreadingHTTPServer:
    class Handler(BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            parsed = urlsplit(self.path)
            fixture.requests[parsed.path] += 1
            response = fixture.responses.get(parsed.path)
            if response is None:
                self.send_error(404)
                return
            mime, body = response
            if parsed.path.endswith("/explore") and "page=1" not in parsed.query:
                body = b"<ul class='books'></ul>"
            self.send_response(200)
            self.send_header("Content-Type", mime + "; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_args: object) -> None:
            pass

    return ThreadingHTTPServer(("127.0.0.1", 0), Handler)


def run(args: argparse.Namespace) -> int:
    run_id = datetime.now().strftime("%Y%m%d%H%M%S") + "-" + uuid4().hex[:6]
    base = Path(args.output_dir) if args.output_dir else (
        Path(os.environ["DEV_ARTIFACT_DIR"]) / "shen_read/maestro-source"
        if os.environ.get("DEV_ARTIFACT_DIR") else ROOT / "build/acceptance/maestro-source"
    )
    output = base / run_id
    output.mkdir(parents=True)
    receipt: dict = {"device": args.device, "applicationId": APP_ID, "runId": run_id}
    fixture = Fixture(run_id)
    server = make_server(fixture)
    port = server.server_address[1]
    fixture.configure(f"http://127.0.0.1:{port}")
    write_json(output / "sources.json", fixture.sources)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    reverse_added = False
    original_ime = None
    failure = None
    passed = 0

    def command(argv: list[str], log_name: str, check: bool = True) -> subprocess.CompletedProcess:
        with (output / log_name).open("w", encoding="utf-8") as log:
            result = subprocess.run(argv, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, check=False)
        if check and result.returncode:
            raise RuntimeError(f"{log_name} 执行失败（退出码 {result.returncode}），详情：{output / log_name}")
        return result

    def adb(*argv: str, log_name: str) -> None:
        command([args.adb, "-s", args.device, *argv], log_name)

    try:
        maestro = Path(args.maestro)
        if not maestro.is_file():
            raise RuntimeError("找不到 Maestro，请先运行 tools/testing/install-maestro.ps1，或传入 -Maestro")
        adb("get-state", log_name="device.log")
        if args.build:
            command([str(ROOT / "gradlew.bat"), ":app:assembleDebug", "--console=plain"], "build.log")
        apk_dir = ROOT / "app/build/outputs/apk/debug"
        metadata = json.loads((apk_dir / "output-metadata.json").read_text(encoding="utf-8"))
        if metadata["applicationId"] != APP_ID:
            raise RuntimeError(f"APK 包名不符合验收目标：{metadata['applicationId']}")
        apk = apk_dir / "app-debug.apk"
        receipt["apkSha256"] = hashlib.sha256(apk.read_bytes()).hexdigest()
        adb("install", "-r", str(apk), log_name="install.log")
        adb("shell", "settings", "get", "secure", "default_input_method", log_name="original-ime.log")
        original_ime = (output / "original-ime.log").read_text(encoding="utf-8").strip()
        if "/" not in original_ime:
            raise RuntimeError("无法读取原输入法，未切换输入法")
        adb("shell", "ime", "set", args.ime, log_name="test-ime.log")
        receipt.update({"originalInputMethod": original_ime, "testInputMethod": args.ime})
        adb("reverse", f"tcp:{port}", f"tcp:{port}", log_name="reverse.log")
        reverse_added = True
        # On some tablets Maestro's package lookup cannot see the Debug launcher.
        # Launch the exact verified component through ADB before the UI-only flow.
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP", log_name="wake.log")
        adb("shell", "am", "start", "-W", "-S", "-n", APP_ID + "/io.shenread.app.MainActivity",
            log_name="launch.log")
        launched = (output / "launch.log").read_text(encoding="utf-8")
        if "Status: ok" not in launched or APP_ID + "/io.shenread.app.MainActivity" not in launched:
            raise RuntimeError("目标应用启动回执不符合预期，详情：" + str(output / "launch.log"))
        receipt["launchedActivity"] = APP_ID + "/io.shenread.app.MainActivity"
        env = {"APP_ID": APP_ID, "SOURCE_URL": f"http://127.0.0.1:{port}/sources.json",
               "SOURCE_PREFIX": fixture.prefix, "CSS_SOURCE": fixture.prefix + "-CSS"}
        env.update({mode + "_BOOK": title for mode, title in fixture.books.items()})
        argv = [str(maestro), "test", "--device", args.device, "--no-ansi", "--format", "JUNIT",
                "--output", str(output / "junit.xml"), "--test-output-dir", str(output)]
        for key, value in env.items():
            argv += ["-e", key + "=" + value]
        argv.append(str(ROOT / ".maestro/source-compatibility.yaml"))
        result = command(argv, "maestro.log", check=False)
        report = ET.parse(output / "junit.xml")
        cases = report.findall(".//testcase")
        failed = [case for case in cases if any(case.find(tag) is not None for tag in ("failure", "error", "skipped"))]
        passed = len(cases) - len(failed)
        if result.returncode or failed or len(cases) != 1:
            details = [problem.get("message") or problem.text or "未完成"
                       for case in failed for problem in case if problem.tag in ("failure", "error", "skipped")]
            raise RuntimeError("；".join(details) or f"Maestro 退出码 {result.returncode}，测试数 {len(cases)}")
        required = [f"/{mode.lower()}/{step}" for mode in MODES for step in ("search", "book", "chapter")]
        required += ["/sources.json", "/css/explore"]
        missing = [path for path in required if fixture.requests[path] == 0]
        if missing:
            passed = 0
            raise RuntimeError("未完成真实请求：" + ", ".join(missing))
    except (OSError, RuntimeError, ValueError, ET.ParseError) as exc:
        failure = str(exc)
        passed = 0
    finally:
        if original_ime:
            try:
                adb("shell", "ime", "set", original_ime, log_name="restore-ime.log")
                adb("shell", "settings", "get", "secure", "default_input_method", log_name="restored-ime.log")
                restored = (output / "restored-ime.log").read_text(encoding="utf-8").strip()
                if restored != original_ime:
                    raise RuntimeError("输入法恢复回执不符合预期，请恢复：" + original_ime)
                receipt["inputMethodRestored"] = True
            except (OSError, RuntimeError) as exc:
                failure = (failure + "；" if failure else "") + str(exc)
                passed = 0
        if reverse_added:
            try:
                adb("reverse", "--remove", f"tcp:{port}", log_name="reverse-cleanup.log")
            except (OSError, RuntimeError) as exc:
                failure = (failure + "；" if failure else "") + str(exc)
                passed = 0
        server.shutdown()
        server.server_close()
        receipt.update({"passed": passed, "failure": failure, "requests": dict(fixture.requests),
                        "fixtureSha256": hashlib.sha256((output / "sources.json").read_bytes()).hexdigest(),
                        "responseSha256": {path: hashlib.sha256(body).hexdigest()
                                           for path, (_, body) in fixture.responses.items()},
                        "sourcePrefix": fixture.prefix})
        write_json(output / "receipt.json", receipt)
    print(f"通过数：{passed}/1")
    print("失败摘要：" + (" ".join(failure.splitlines()) if failure else "无"))
    return 1 if failure else 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--maestro", required=True)
    parser.add_argument("--ime", default="com.android.inputmethod.latin/.LatinIME")
    parser.add_argument("--build", action="store_true")
    parser.add_argument("--output-dir", default="")
    raise SystemExit(run(parser.parse_args()))
