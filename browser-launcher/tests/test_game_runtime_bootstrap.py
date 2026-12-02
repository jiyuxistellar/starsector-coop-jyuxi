#!/usr/bin/env python3
"""Real POSIX bootstrap processes using a game-local wrapper around Java 17.

Linux bridge startup/lifecycle are real; the Darwin branch is a shell-layout
simulation with a real Linux JVM. Recording openers do not render a browser.
No game engine or multiplayer process is started, and no runtime is modified.
"""
from __future__ import annotations

import argparse
import http.client
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import signal
import subprocess
import tempfile
import time
import zipfile
from urllib.parse import urlsplit


def wait_for(predicate, process=None, seconds=15):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        if process is not None and process.poll() is not None:
            raise AssertionError("bootstrap exited before publishing a bridge identity")
        time.sleep(.04)
    raise AssertionError("bootstrap condition timed out")


def read_json(path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return None


class Fixture:
    def __init__(self, base, project, classes, real_java, platform="Linux", game=True, depth=0):
        self.base, self.platform = base, platform
        self.base.mkdir(parents=True)
        self.root = base / ("星际 游戏 with spaces" if platform == "Linux" else "星际 游戏 with spaces/Starsector.app")
        self.root.mkdir(parents=True)
        if game:
            if platform == "Linux":
                (self.root / "starsector.sh").write_text("#!/bin/sh\n", encoding="utf-8")
                (self.root / "starfarer.api.jar").write_bytes(b"layout-marker-not-a-game")
            else:
                (self.root / "Contents/Resources/Java").mkdir(parents=True)
                (self.root / "Contents/MacOS").mkdir(parents=True)
                (self.root / "Contents/MacOS/starsector_mac.sh").write_text("#!/bin/sh\n", encoding="utf-8")
        location = self.root
        for number in range(depth):
            location /= "extra-level-" + str(number)
        self.home = location / "mods/coop/CoopBrowser"
        (self.home / "payload/jars").mkdir(parents=True)
        (self.home / "lib").mkdir()
        (self.home / "web").mkdir()
        shutil.copy2(project / "browser-launcher/scripts/start.sh", self.home / "start.sh")
        shutil.copy2(project / "browser-launcher/web/index.html", self.home / "web/index.html")
        if classes.is_dir():
            with zipfile.ZipFile(self.home / "bridge.jar", "w", zipfile.ZIP_DEFLATED) as archive:
                for path in sorted(classes.rglob("*.class")):
                    archive.write(path, path.relative_to(classes).as_posix())
        else:
            shutil.copy2(classes, self.home / "bridge.jar")
        for path in (project / "jars").glob("*.jar"):
            shutil.copy2(path, self.home / "payload/jars" / path.name)
        shutil.copy2(project / "mod_info.json", self.home / "payload/mod_info.json")
        for name in ("json.jar", "log4j-1.2.9.jar"):
            shutil.copy2(project / "offline-deps/starsector-core" / name, self.home / "lib" / name)
        self.java = self.root / ("jre_linux/bin/java" if platform == "Linux" else "Contents/Home/bin/java")
        self.java.parent.mkdir(parents=True)
        self.real_java = real_java
        self.state = base / "桥接 state"
        self.cwd = base / "unrelated working directory"
        self.cwd.mkdir()
        self.bin = base / "recording commands"
        self.bin.mkdir()
        for name in ("java", "chmod"):
            path = self.bin / name
            path.write_text('#!/bin/sh\nprintf "%s\\n" "$0" >> "$COOP_FORBIDDEN_LOG"\nexit 97\n', encoding="utf-8")
            path.chmod(0o755)
        for name in ("open", "xdg-open"):
            path = self.bin / name
            path.write_text('#!/bin/sh\nprintf "%s\\n" "$@" >> "$COOP_OPEN_LOG"\n', encoding="utf-8")
            path.chmod(0o755)
        uname = self.bin / "uname"
        uname.write_text("#!/bin/sh\nprintf '%s\\n' " + shlex.quote(platform) + "\n", encoding="utf-8")
        uname.chmod(0o755)
        self.env = os.environ.copy()
        self.env.update(PATH=str(self.bin) + os.pathsep + self.env.get("PATH", ""),
                        COOP_BROWSER_STATE=str(self.state), COOP_BROWSER_NO_OPEN="1",
                        COOP_BROWSER_FOREGROUND="1", COOP_OPEN_LOG=str(base / "opened.txt"),
                        COOP_FORBIDDEN_LOG=str(base / "forbidden.txt"),
                        COOP_GAME_JAVA_LOG=str(base / "game-java-args.txt"),
                        JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -Dcoop.browser.port=0")
        self.processes, self.background_pids = [], []

    def runtime(self, body=None, executable=True):
        prefix = '#!/bin/sh\nprintf "%s\\n" CALL "$@" >> "$COOP_GAME_JAVA_LOG"\n'
        body = body if body is not None else "exec " + shlex.quote(str(self.real_java)) + ' "$@"\n'
        self.java.write_text(prefix + body, encoding="utf-8")
        self.java.chmod(0o755 if executable else 0o644)
        return self.java.stat().st_mode

    def launch(self, **overrides):
        env = self.env | overrides
        process = subprocess.Popen(["sh", str(self.home / "start.sh")], cwd=self.cwd, env=env,
                                   stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                                   encoding="utf-8", errors="replace")
        self.processes.append(process)
        return process

    def identity(self, process=None):
        value = wait_for(lambda: read_json(self.state / "instance.json"), process)
        if process is None:
            self.background_pids.append(value["pid"])
        return value

    def clean(self):
        for process in self.processes:
            if process.poll() is None:
                process.terminate()
            try:
                process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=3)
        for pid in self.background_pids:
            try:
                # This identity came from the explicitly isolated service we launched.
                os.kill(pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            deadline = time.monotonic() + 8
            while time.monotonic() < deadline:
                try:
                    stat = Path("/proc/" + str(pid) + "/stat").read_text()
                except FileNotFoundError:
                    break
                if stat.rsplit(")", 1)[1].strip().split()[0] == "Z":
                    break
                time.sleep(.04)

    def assert_no_fallback_or_permission_change(self, original_mode=None):
        assert not (self.base / "forbidden.txt").exists(), "PATH Java or chmod was invoked"
        if original_mode is not None:
            assert self.java.stat().st_mode == original_mode, "game Java mode changed"


def run(project, classes):
    resolved = shutil.which("java")
    if not resolved:
        raise RuntimeError("Run this suite with the validated Java 17 bin directory on PATH")
    java = Path(resolved).resolve()
    version = subprocess.run([str(java), "-version"], capture_output=True, text=True, timeout=15)
    if version.returncode or not re.search(r'version "17[.\"]', version.stderr + version.stdout):
        raise RuntimeError("This real-process suite requires the gate's Java 17 on PATH")
    results = []
    with tempfile.TemporaryDirectory(prefix="coop-game-runtime-posix-") as scratch:
        base = Path(scratch)
        def case(name, task, **fixture_args):
            fixture = Fixture(base / ("case-" + str(len(results))), project, classes, java, **fixture_args)
            try:
                task(fixture)
                results.append({"name": name, "passed": True})
            except Exception as error:
                results.append({"name": name, "passed": False, "errorType": type(error).__name__,
                                "message": str(error)})
            finally:
                fixture.clean()

        def nested_linux(f):
            mode = f.runtime()
            process = f.launch()
            identity = f.identity(process)
            assert identity["pid"] == process.pid and identity["home"] == str(f.home.resolve())
            assert process.poll() is None
            conn = http.client.HTTPConnection("127.0.0.1", urlsplit(identity["origin"]).port, timeout=5)
            try:
                conn.request("GET", "/api/v1/bridge-identity")
                response = conn.getresponse()
                assert response.status == 200 and json.loads(response.read())["product"] == "starsector-coop-browser"
            finally:
                conn.close()
            args = (f.base / "game-java-args.txt").read_text().splitlines()
            assert args[:2] == ["CALL", "-version"] and "coop.launcher.BrowserBridge" in args
            f.assert_no_fallback_or_permission_change(mode)
        case("Linux nested game Java starts real bridge from unrelated CWD with spaces and Chinese", nested_linux)

        def nested_macos(f):
            mode = f.runtime()
            process = f.launch()
            assert f.identity(process)["pid"] == process.pid and process.poll() is None
            assert "coop.launcher.BrowserBridge" in (f.base / "game-java-args.txt").read_text()
            f.assert_no_fallback_or_permission_change(mode)
        case("Darwin app-layout branch selects Contents/Home Java using real JVM wrapper", nested_macos, platform="Darwin")

        def detached(f):
            mode = f.runtime()
            process = f.launch(COOP_BROWSER_FOREGROUND="0")
            out, error = process.communicate(timeout=15)
            assert process.returncode == 0 and "已启动星际共航" in out
            identity = f.identity()
            assert identity["pid"] != process.pid
            assert (f.state / "logs").is_dir() and list((f.state / "logs").glob("*.log"))
            conn = http.client.HTTPConnection("127.0.0.1", urlsplit(identity["origin"]).port, timeout=5)
            try:
                conn.request("GET", "/api/v1/bridge-identity")
                response = conn.getresponse()
                assert response.status == 200
                response.read()
            finally:
                conn.close()
            f.assert_no_fallback_or_permission_change(mode)
        case("nohup service survives launcher shell exit and writes requested state logs", detached)

        def no_game_preview(f):
            process = f.launch(COOP_BROWSER_NO_OPEN="0")
            out, error = process.communicate(timeout=10)
            assert process.returncode == 0 and "离线界面预览" in out and "桥接服务未启动" in out
            wait_for(lambda: (f.base / "opened.txt").is_file())
            assert (f.base / "opened.txt").read_text().splitlines() == [str(f.home / "web/index.html")]
            assert not f.state.exists() and not (f.base / "game-java-args.txt").exists()
            f.assert_no_fallback_or_permission_change()
        case("no game opens only offline static preview without Java fallback", no_game_preview, game=False)

        def preview_no_open(f):
            process = f.launch()
            out, error = process.communicate(timeout=10)
            assert process.returncode == 0 and "离线界面预览" in out
            assert not (f.base / "opened.txt").exists() and not f.state.exists()
            f.assert_no_fallback_or_permission_change()
        case("no-game foreground NO_OPEN mode returns truthful preview without opener", preview_no_open, game=False)
        case("found game with missing Java remains offline without PATH fallback", preview_no_open)

        def old_java(f):
            mode = f.runtime('printf \'%s\\n\' \'java version "1.8.0_402"\' >&2\nexit 0\n')
            process = f.launch()
            out, error = process.communicate(timeout=10)
            assert process.returncode != 0 and "版本过旧" in error and "Java 17" in error
            assert (f.base / "game-java-args.txt").read_text().splitlines() == ["CALL", "-version"]
            assert not f.state.exists()
            f.assert_no_fallback_or_permission_change(mode)
        case("old game Java is rejected before bridge launch with explicit version error", old_java)

        def no_permission(f):
            mode = f.runtime(executable=False)
            process = f.launch()
            out, error = process.communicate(timeout=10)
            assert process.returncode != 0 and "没有执行权限" in error
            assert not (f.base / "game-java-args.txt").exists() and not f.state.exists()
            f.assert_no_fallback_or_permission_change(mode)
        case("nonexecutable game Java fails without chmod or fallback", no_permission)

        def failed_java(f):
            mode = f.runtime("exit 42\n")
            process = f.launch()
            out, error = process.communicate(timeout=10)
            assert process.returncode != 0 and "Java 无法运行" in error and not f.state.exists()
            f.assert_no_fallback_or_permission_change(mode)
        case("failed Java version process is reported without launching service", failed_java)

        def unknown_version(f):
            mode = f.runtime("printf '%s\\n' unknown-runtime >&2\nexit 0\n")
            process = f.launch()
            out, error = process.communicate(timeout=10)
            assert process.returncode != 0 and "无法验证" in error and not f.state.exists()
            f.assert_no_fallback_or_permission_change(mode)
        case("unverifiable Java version fails closed", unknown_version)

        def bounded(f):
            mode = f.runtime()
            preview_no_open(f)
            assert not (f.base / "game-java-args.txt").exists()
            f.assert_no_fallback_or_permission_change(mode)
        case("ancestor search stops before a distant unrelated install", bounded, depth=10)

        def no_bundled_fallback(f):
            bundled = f.home / "runtimes/linux-amd64/bin/java"
            bundled.parent.mkdir(parents=True)
            bundled.write_text('#!/bin/sh\nprintf bad >> "$COOP_FORBIDDEN_LOG"\nexit 97\n', encoding="utf-8")
            bundled.chmod(0o755)
            preview_no_open(f)
        case("leftover bundled runtime cannot replace missing game Java", no_bundled_fallback)
    return {"suite": "game-runtime-posix-bootstrap", "kind": "real-shell-and-Java17-bridge-processes",
            "runtime": version.stderr.strip(), "tests": len(results),
            "passed": sum(result["passed"] for result in results),
            "failed": sum(not result["passed"] for result in results), "results": results,
            "macOSNativeAccepted": False, "browserRendered": False, "nativeGameOrMultiplayerAccepted": False}


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--classes", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    project = args.project.resolve()
    report = run(project, (args.classes or project / "browser-launcher/build/coop-browser-bridge.jar").resolve())
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))
    raise SystemExit(0 if report["failed"] == 0 else 1)
