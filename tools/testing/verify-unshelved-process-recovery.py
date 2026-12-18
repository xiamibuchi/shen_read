"""Run real app restart / SIGKILL tests without clearing the app's database."""
import argparse
import json
import os
import subprocess
import time
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("--serial", required=True)
parser.add_argument("--mode", choices=["restart", "kill", "both"], default="both")
args = parser.parse_args()
sdk_root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
sdk_adb = Path(sdk_root) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb") if sdk_root else None
adb = os.environ.get("ADB") or (str(sdk_adb) if sdk_adb and sdk_adb.is_file() else "adb")
package = "io.shenread.app.debug"
runner = package + ".test/io.shenread.app.HiltTestRunner"
test = "io.shenread.app.UnshelvedReadingWorkflowTest"
output = Path("tmp/process-recovery") / args.serial
output.mkdir(parents=True, exist_ok=True)


def command(*parts, check=True, timeout=180):
    return subprocess.run([adb, "-s", args.serial, *parts], capture_output=True,
                          check=check, timeout=timeout)


def report(**data):
    print(json.dumps(data, ensure_ascii=False), flush=True)


for mode in (["restart", "kill"] if args.mode == "both" else [args.mode]):
    command("shell", "input", "keyevent", "KEYCODE_WAKEUP")
    command("shell", "wm", "dismiss-keyguard", check=False)
    log_path = output / (mode + "-prepare.log")
    with log_path.open("wb") as log:
        process = subprocess.Popen([adb, "-s", args.serial, "shell", "am", "instrument", "-w", "-r",
                                    "-e", "class", test + "#searchDetailReadingAndMenuMembershipReuseProgressAfterRecreation",
                                    "-e", "recoveryProbe", mode, runner], stdout=log, stderr=subprocess.STDOUT)
        report(mode=mode, stage="正在实际试读并等待落盘检查点")
        receipt = None
        deadline = time.monotonic() + 150
        while time.monotonic() < deadline:
            result = command("exec-out", "run-as", package, "cat", "files/unshelved-recovery-probe.json", check=False)
            try:
                candidate = json.loads(result.stdout)
                pids = command("shell", "pidof", package, check=False).stdout.decode().split()
                if str(candidate["pid"]) in pids:
                    receipt = candidate
                    break
            except (ValueError, KeyError):
                pass
            if process.poll() is not None:
                raise RuntimeError(f"未生成有效检查点，请查看 {log_path}")
            time.sleep(.5)
        if receipt is None:
            process.terminate()
            raise TimeoutError(f"等待阅读检查点超时，请查看 {log_path}")
        (output / (mode + "-checkpoint.json")).write_text(json.dumps(receipt, ensure_ascii=False, indent=2), encoding="utf-8")
        if mode == "kill":
            pid = int(receipt["pid"])
            # run-as only kills this app's verified main PID; no lifecycle callback or cleanup gets a chance to run.
            command("shell", "run-as", package, "kill", "-9", str(pid))
            report(mode=mode, stage="已 SIGKILL 主进程", pid=pid)
        else:
            process.wait(timeout=90)
            if "OK (1 test)" not in log_path.read_text(errors="replace"):
                raise RuntimeError(f"正常退出准备未通过，请查看 {log_path}")
            command("shell", "am", "force-stop", package)
            report(mode=mode, stage="已正常退出并结束旧进程", pid=receipt["pid"])
        process.wait(timeout=90)
    command("shell", "am", "start", "-W", "-n", package + "/io.shenread.app.MainActivity", "-f", "0x10008000")
    verification = command("shell", "am", "instrument", "-w", "-r", "-e", "class",
                           test + "#verifyUnshelvedRecordAfterProcessRestart", "-e", "verifyRecovery", "true", runner)
    verification_log = output / (mode + "-verify.log")
    verification_log.write_bytes(verification.stdout + verification.stderr)
    if b"OK (1 test)" not in verification.stdout:
        raise RuntimeError(f"恢复验证未通过，请查看 {verification_log}")
    report(mode=mode, stage="新进程历史、书源、目录、正文缓存和进度及历史续读验证通过", log=str(verification_log))
