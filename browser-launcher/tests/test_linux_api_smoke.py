#!/usr/bin/env python3
"""Exercise the actual Linux distribution over authenticated loopback HTTP.

The supplied game is copied to an isolated temporary directory. This does not
package game files, touch the original installation or claim graphical/gameplay
success. All pairing/session credentials stay in memory. Only one game process
is attempted, with the stock package JVM flags unchanged.
"""
from __future__ import annotations

import argparse
import hashlib
import http.client
import io
import json
import os
from pathlib import Path
import queue
import re
import shutil
import signal
import socket
import subprocess
import tempfile
import threading
import time
from urllib.parse import urlsplit
import zipfile


CORE = ("starfarer_obf.jar", "starfarer.api.jar", "fs.common_obf.jar", "fs.sound_obf.jar")


def runtime_java(package):
    original=package / "runtime/bin/java"
    return original if original.is_file() else package / "runtimes/linux-amd64/bin/java"


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for part in iter(lambda: f.read(1024 * 1024), b""):
            h.update(part)
    return h.hexdigest()


def core_hashes(root):
    return {name: digest(root / name) for name in CORE}


def mem_available():
    try:
        text = Path("/proc/meminfo").read_text()
        m = re.search(r"^MemAvailable:\s+(\d+) kB$", text, re.M)
        return int(m.group(1)) * 1024 if m else None
    except OSError:
        return None


class LocalBridge:
    def __init__(self, package, state):
        self.package = package
        self.state = state
        user_home=state.parent / "isolated-desktop-user"
        self.desktop=user_home / "Desktop"
        self.desktop.mkdir(parents=True,exist_ok=True)
        config=user_home / ".config"; config.mkdir(exist_ok=True)
        environment=dict(os.environ); environment["XDG_CONFIG_HOME"]=str(config)
        payload=package / "payload" if (package / "payload").is_dir() else package.parent
        runtime=runtime_java(package)
        cp = os.pathsep.join(map(str, [package / "bridge.jar", package / "lib/*", payload / "jars/*"]))
        self.proc = subprocess.Popen([
            str(runtime), "-Djava.awt.headless=true",f"-Duser.home={user_home}",f"-Dcoop.browser.payload={payload}",
            f"-Dcoop.browser.home={package}", f"-Dcoop.browser.state={state}",
            "-Dcoop.browser.port=0", "-Dcoop.browser.open=false", "-cp", cp, "coop.launcher.BrowserBridge",
        ], cwd=package, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        self.lines = queue.Queue()
        def read():
            for line in self.proc.stdout:
                self.lines.put(line.rstrip())
        threading.Thread(target=read, daemon=True).start()
        self.origin = self.code = None
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline and not self.origin:
            if self.proc.poll() is not None:
                raise RuntimeError("packaged service exited before local pairing announcement")
            try:
                line = self.lines.get(timeout=.3)
            except queue.Empty:
                continue
            match = re.search(r"http://127\.0\.0\.1:\d+", line)
            if match:
                self.origin = match.group()
        if not self.origin:
            raise RuntimeError("packaged service did not announce endpoint")
        self.port = urlsplit(self.origin).port
        self.cookie = self.csrf = None
        status,_,body=self.call("/",authenticated=False,raw=True)
        match=re.search(rb'<meta name="coop-local-pairing" content="([A-Za-z0-9_-]{32})">',body)
        if status!=200 or not match:raise RuntimeError("local automatic handoff missing")
        self.code=match.group(1).decode()

    def call(self, path, data=None, *, authenticated=True, raw=False):
        method = "POST" if data is not None else "GET"
        headers = {"Origin": self.origin}
        if authenticated:
            headers["Cookie"] = self.cookie
            if method == "POST":
                headers["X-Coop-CSRF"] = self.csrf
        payload = None
        if data is not None:
            payload = json.dumps(data).encode()
            headers["Content-Type"] = "application/json"
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=120)
        try:
            conn.request(method, path, payload, headers)
            response = conn.getresponse()
            status, result_headers, body = response.status, dict(response.getheaders()), response.read()
        finally:
            conn.close()
        if raw:
            return status, result_headers, body
        result = json.loads(body)
        if status != 200:
            raise RuntimeError(f"API {path} returned {status}: {result.get('error', 'business error')}")
        return result

    def pair(self):
        status, headers, data = self.call("/api/v1/session", {"code": self.code}, authenticated=False, raw=True)
        assert status == 200, "packaged pairing failed"
        self.cookie = headers["Set-Cookie"].split(";", 1)[0]
        self.csrf = json.loads(data)["csrf"]

    def close(self):
        self.proc.terminate()
        try:
            self.proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait(timeout=5)


def process_alive(pid):
    if not pid:
        return False
    try:
        stat = Path(f"/proc/{pid}/stat").read_text()
        # Linux zombie is no longer a running game, even if retained briefly.
        return stat.rsplit(")", 1)[1].strip().split()[0] != "Z"
    except FileNotFoundError:
        return False


def run(package, source, *, keep=False):
    report = {
        "suite": "linux-packaged-real-api-smoke",
        "kind": "real-debian-packaged-jre17-http-and-native-process",
        "bridgeJarSha256": digest(package / "bridge.jar"),
        "packagedPayloadSha256": {name: digest(package / "payload/jars" / name)
                                  for name in ("coop.jar", "coop-forks.jar", "coop-launcher.jar")},
        "gameVersionTarget": "0.98a-RC8",
        "graphicalDisplayAvailable": bool(os.environ.get("DISPLAY") or os.environ.get("WAYLAND_DISPLAY")),
        "gameEntered": "not-verified",
        "crossPlatformMulticlient": "not-run",
        "credentialsWrittenToEvidence": False,
        "checks": [],
    }
    temp = Path(tempfile.mkdtemp(prefix="coop-linux-api-smoke-"))
    bridge, game_pid = None, None
    game = temp / "game"
    def check(name, truth, **detail):
        report["checks"].append({"name": name, "passed": bool(truth), **detail})
        assert truth, name
    try:
        shutil.copytree(source, game, symlinks=True)
        before = core_hashes(game)
        report["originalEngineSha256"] = before
        # The original distribution is only read; all writes occur in this copy.
        check("isolated game copy matches original engine bytes", before == core_hashes(source))
        runtime_version = subprocess.run([str(runtime_java(package)), "-version"], capture_output=True, text=True, timeout=15)
        report["packagedRuntimeVersion"] = runtime_version.stderr.strip()
        check("distribution supplies working Java 17", runtime_version.returncode == 0 and '17.0.10' in runtime_version.stderr)
        bridge = LocalBridge(package, temp / "bridge-state")
        bridge.pair()
        check("packaged bridge local pairing", True)
        initial = bridge.call("/api/v1/status")
        check("initial no-game preview is truthful", initial["preview"] and not initial["game"]["running"])
        result = bridge.call("/api/v1/game/detect", {"path": str(game), "confirm": True})
        check("detect actual Linux game layout", result["gameDetected"] and result["platform"] == "linux")
        check("detect preserves four core engine jars", core_hashes(game) == before)
        install = bridge.call("/api/v1/game/install", {"confirm": True})
        check("install packaged Coop and Forks", install["installed"] and install["integrity"])
        check("install preserves four core engine jars", core_hashes(game) == before)
        verified = bridge.call("/api/v1/game/verify")
        report["engineCompatibility"] = verified.get("engine", {})
        report["installedCoopVersion"] = verified.get("coopVersion")
        check("Linux engine and actual installed candidate pass guarded verification", verified.get("canLaunch"))
        cfg = bridge.call("/api/v1/room/config")
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        saved = bridge.call("/api/v1/room/config", {
            "role": "host", "host": "127.0.0.1", "port": port,
            "seed": cfg["seed"], "sectorSize": "normal", "starAge": "mixed",
            "portMapping": "off", "confirm": True,
        })
        check("room config writes real isolated game options", saved["persisted"] and (game / "saves/common/coop_options.json.data").is_file())
        check("room save never claims live lobby or player count", saved["roomStatus"] == "unobserved" and saved["players"] is None)
        available = mem_available()
        report["memAvailableBeforeAttemptBytes"] = available
        attempt = {"stockJvmFlagsUnchanged": True, "attempted": False, "enteredGame": False}
        report["nativeGameAttempt"] = attempt
        if available is not None and available < 3 * 1024**3:
            attempt.update(outcome="blocked-insufficient-test-memory", reason="stock game reserves 2GiB heap; test requires 3GiB available")
        else:
            # Do not add headless flags, lower memory or rewrite the game's JVM arguments.
            launched = bridge.call("/api/v1/game/launch", {"confirm": True})
            game_pid = launched.get("startedPid") or launched.get("process", {}).get("pid")
            attempt.update(attempted=True, apiReturnedStarted=launched.get("started", bool(game_pid)), pid=game_pid)
            check("native launch produces real process identity", bool(game_pid))
            deadline = time.monotonic() + 30
            state = bridge.call("/api/v1/status")
            while time.monotonic() < deadline and state["game"]["running"]:
                time.sleep(.3)
                state = bridge.call("/api/v1/status")
            attempt["stillRunningAfterWait"] = state["game"]["running"]
            process = state.get("details", {}).get("process", {})
            attempt["processStatus"] = process
            attempt["exitCode"] = process.get("lastExit", {}).get("exitCode", process.get("exitCode"))
            exit_record = temp / "bridge-state/process-exit.json"
            if not state["game"]["running"]:
                deadline = time.monotonic() + 3
                while not exit_record.exists() and time.monotonic() < deadline:
                    time.sleep(.1)
            if exit_record.is_file():
                exited = json.loads(exit_record.read_text())
                attempt["exitRecord"] = {k: v for k, v in exited.items() if k in ("pid", "exitCode", "exitedAt")}
                attempt["exitCode"] = exited.get("exitCode", attempt["exitCode"])
            output = game / "browser-game-output.log"
            text = output.read_text(errors="replace") if output.exists() else ""
            attempt["nativeDiagnosticTail"] = text[-10000:]
            if not attempt["stillRunningAfterWait"] and re.search(r"HeadlessException|No X11 DISPLAY|DISPLAY.*not|Could not initialize.*X11|Can't connect to X11|Unable to open.*display", text, re.I):
                attempt["outcome"] = "exited-no-graphical-display-game-entry-unverified"
            elif not attempt["stillRunningAfterWait"]:
                attempt["outcome"] = "native-process-exited-game-entry-unverified"
            else:
                attempt["outcome"] = "native-process-running-game-entry-unverified"
            check("launch preserves four core engine jars", core_hashes(game) == before)
        log_result = bridge.call("/api/v1/logs")
        check("logs endpoint returns actual log collection", isinstance(log_result.get("lines"), list))
        export = bridge.call("/api/v1/logs/export", {"confirm": True, "includeSave": False})
        check("report saved directly on isolated OS Desktop", Path(export["localPath"]).parent == bridge.desktop)
        status, _, archive = bridge.call(export["download"], raw=True)
        check("authenticated report download succeeds", status == 200 and zipfile.is_zipfile(io.BytesIO(archive)))
        with zipfile.ZipFile(io.BytesIO(archive)) as z:
            report["diagnosticArchiveEntries"] = z.namelist()
            check("diagnostic archive has real status and no unrequested save", "status.json" in z.namelist() and not any(n.startswith("saves/") for n in z.namelist()))
        if game_pid and process_alive(game_pid):
            # This is cleanup of the process the test itself started, not a bridge endpoint.
            attempt["testCleanupSignal"] = "SIGTERM"
            os.kill(game_pid, signal.SIGTERM)
            deadline = time.monotonic() + 10
            while process_alive(game_pid) and time.monotonic() < deadline:
                time.sleep(.2)
            check("isolated test process exits before rollback", not process_alive(game_pid))
        restored = bridge.call("/api/v1/game/rollback", {"confirm": True})
        check("rollback removes newly installed Coop runtime", not restored["installed"] and not (game / "mods/coop/jars/coop.jar").exists())
        check("rollback preserves four core engine jars", core_hashes(game) == before)
        check("source game remains unchanged", core_hashes(source) == before)
        report["finalEngineSha256"] = core_hashes(game)
    except Exception as error:
        # Sanitise local endpoint auth material even if a library raises it in an error.
        message = str(error)
        if bridge:
            for value in (bridge.code, bridge.cookie, bridge.csrf):
                if value:
                    message = message.replace(value, "[REDACTED]")
        report["error"] = {"type": type(error).__name__, "message": message}
    finally:
        if bridge:
            bridge.close()
        if game_pid and process_alive(game_pid):
            os.kill(game_pid, signal.SIGTERM)
        if keep:
            report["retainedScratchDirectory"] = str(temp)
        else:
            shutil.rmtree(temp, ignore_errors=True)
    report["tests"] = len(report["checks"])
    report["passed"] = sum(c["passed"] for c in report["checks"])
    report["failed"] = sum(not c["passed"] for c in report["checks"]) + int("error" in report)
    report["apiSmokePassed"] = report["failed"] == 0
    report["nativeGraphicalGameAccepted"] = False
    return report


def main():
    parser = argparse.ArgumentParser()
    base = Path(__file__).resolve().parents[1]
    parser.add_argument("--package", type=Path, default=base / "staging/linux-amd64")
    parser.add_argument("--game", type=Path, default=base.parent.parent / "platform-audit/linux/starsector")
    parser.add_argument("--output", type=Path, default=base / "reports/linux-api-smoke.json")
    parser.add_argument("--keep-scratch", action="store_true")
    args = parser.parse_args()
    result = run(args.package.resolve(), args.game.resolve(), keep=args.keep_scratch)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0 if result["apiSmokePassed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
