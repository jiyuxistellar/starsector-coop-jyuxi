#!/usr/bin/env python3
"""Exercise the shipped root Linux entry while nested in an isolated real game.

This is a Debian process/HTTP/file-transaction test, not browser rendering,
native game entry or multiplayer acceptance. Credentials stay only in memory.
No hardlinks are used: damage and repair affect only the disposable game copy.
"""
from __future__ import annotations

import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import queue
import re
import shutil
import subprocess
import tempfile
import threading
import time
from urllib.parse import urlsplit


CORE = ("starfarer_obf.jar", "starfarer.api.jar", "fs.common_obf.jar", "fs.sound_obf.jar")
JARS = ("coop.jar", "coop-forks.jar", "coop-launcher.jar")


def digest(path):
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for part in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(part)
    return value.hexdigest()


def core_hashes(root):
    return {name: digest(root / name) for name in CORE}


class RootEntryBridge:
    def __init__(self, mod, state, cwd):
        env = os.environ.copy()
        env.update(COOP_BROWSER_NO_OPEN="1", COOP_BROWSER_FOREGROUND="1",
                   COOP_BROWSER_STATE=str(state),
                   JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -Dcoop.browser.port=0")
        self.proc = subprocess.Popen(["sh", str(mod / "Linux模块启动.sh")], cwd=cwd,
                                     env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                     text=True, encoding="utf-8", errors="replace")
        self.origin = self.code = self.cookie = self.csrf = None
        lines = queue.Queue()
        def read_endpoint_only():
            for line in self.proc.stdout:
                match = re.search(r"http://127\.0\.0\.1:\d+", line)
                if match:
                    lines.put(match.group())
                # Do not record raw launcher stdout, HTML, cookies or pairing data.
        threading.Thread(target=read_endpoint_only, daemon=True).start()
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            if self.proc.poll() is not None:
                raise RuntimeError("root Linux entry exited before announcing local endpoint")
            try:
                self.origin = lines.get(timeout=.2)
                break
            except queue.Empty:
                pass
        if self.origin is None:
            self.close()
            raise RuntimeError("root Linux entry did not announce a local endpoint")
        self.port = urlsplit(self.origin).port

    def request(self, path, data=None, *, auth=True, raw=False):
        headers = {"Origin": self.origin}
        if auth:
            headers["Cookie"] = self.cookie
            if data is not None:
                headers["X-Coop-CSRF"] = self.csrf
        payload = None
        if data is not None:
            headers["Content-Type"] = "application/json"
            payload = json.dumps(data).encode("utf-8")
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=120)
        try:
            conn.request("POST" if data is not None else "GET", path, payload, headers)
            response = conn.getresponse()
            status, received, body = response.status, dict(response.getheaders()), response.read()
        finally:
            conn.close()
        if raw:
            return status, received, body
        result = json.loads(body)
        if status != 200:
            raise RuntimeError("API " + path + " returned " + str(status) + ": "
                               + str(result.get("error", "business error")))
        return result

    def close(self):
        if self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait(timeout=5)


def run(stage, original, game_runtime=False):
    report = {"suite": "unified-nested-linux-root-entry-smoke",
              "kind": "real-game-java17-root-shell-http-and-file-transactions" if game_runtime else "real-packaged-java17-root-shell-http-and-file-transactions",
              "graphicalBrowserAccepted": False, "nativeGameStarted": False,
              "crossPlatformMulticlientAccepted": False, "credentialsWrittenToEvidence": False,
              "bridgeJarSha256": digest(stage / "CoopBrowser/bridge.jar"), "checks": []}
    def check(name, truth, **detail):
        report["checks"].append({"name": name, "passed": bool(truth), **detail})
        assert truth, name
    bridge = None
    temp = Path(tempfile.mkdtemp(prefix="coop-unified-nested-smoke-"))
    try:
        game = temp / "game"
        unrelated = temp / "unrelated-current-directory"
        unrelated.mkdir()
        before = core_hashes(original)
        report["originalEngineSha256"] = before
        shutil.copytree(original, game, symlinks=True)
        check("isolated real Linux game copy matches supplied engine", core_hashes(game) == before)
        mod = game / "mods/coop"
        if mod.exists():
            shutil.rmtree(mod)
        shutil.copytree(stage, mod, symlinks=True)
        check("one mod contains all three root platform entries", all((mod / name).is_file() for name in
              ("Windows模块启动.cmd", "Linux模块启动.sh", "macOS模块启动.command")))
        payload = mod / "CoopBrowser/payload"
        payload_hashes = {name: digest(payload / "jars" / name) for name in JARS}
        report["payloadJarsSha256"] = payload_hashes
        check("repair payload is separate from installed game mod", payload.resolve() != mod.resolve()
              and all(payload_hashes[name] == digest(mod / "jars" / name) for name in JARS))
        enabled = game / "mods/enabled_mods.json"
        enabled_before = enabled.read_bytes() if enabled.exists() else None
        check("supplied isolated game starts with Coop disabled", enabled_before is None
              or "coop" not in json.loads(enabled_before).get("enabledMods", []))
        runtime = game / "jre_linux/bin/java" if game_runtime else mod / "CoopBrowser/runtimes/linux-amd64/bin/java"
        version = subprocess.run([str(runtime), "-version"], capture_output=True, text=True, timeout=15)
        report["packagedRuntimeVersion"] = version.stderr.strip()
        check("selected Linux runtime actually runs Java17", version.returncode == 0 and 'version "17.' in version.stderr)
        state = temp / "bridge-state"
        bridge = RootEntryBridge(mod, state, unrelated)
        check("root Linux shell entry starts packaged service", bridge.proc.poll() is None)
        status, headers, html = bridge.request("/", auth=False, raw=True)
        match = re.search(rb'<meta name="coop-local-pairing" content="([A-Za-z0-9_-]{32})">', html)
        check("automatic local handoff comes from uncached same-origin HTML", status == 200 and match is not None
              and "no-store" in headers.get("Cache-Control", ""))
        check("served page has no startup animation dialog", b'id="startupScreen"' not in html
              and b'id="replayIntro"' not in html)
        bridge.code = match.group(1).decode("ascii")
        status, headers, body = bridge.request("/api/v1/session", {"code": bridge.code}, auth=False, raw=True)
        cookie_header = headers.get("Set-Cookie", "")
        check("local handoff establishes protected browser session", status == 200
              and "HttpOnly" in cookie_header and "SameSite=Strict" in cookie_header)
        bridge.cookie = cookie_header.split(";", 1)[0]
        bridge.csrf = json.loads(body)["csrf"]
        check("page refresh can restore session without typed code", bridge.request("/api/v1/session")["csrf"] == bridge.csrf)
        guide = bridge.request("/api/v1/guide")
        check("extracted package serves its authenticated usage guide", "Java" in guide.get("text", ""))
        result = bridge.request("/api/v1/game/detect", {"path": ""})
        check("empty-path detection finds owning game from nested module", result.get("gameDetected")
              and Path(result["root"]).resolve() == game.resolve() and result.get("platform") == "linux")
        status = bridge.request("/api/v1/status")
        check("status fills owning game root and leaves no-game preview", not status["preview"]
              and Path(status["game"]["root"]).resolve() == game.resolve())
        expected_core = json.loads((payload / "mod_info.json").read_text())["version"]
        check("actual Linux engine accepts exact current release payload", result.get("coopVersion") == expected_core
              and result.get("engine", {}).get("payloadVersion") == expected_core
              and result.get("engine", {}).get("coopCompatible"))
        check("installed but disabled mod is correctly unavailable", result.get("integrity")
              and not result.get("canLaunch") and any(row["id"] == "enabled" and not row["ok"] for row in result["checks"]))
        installed = bridge.request("/api/v1/game/install", {"confirm": True})
        check("install enables existing nested mod and passes guard", installed.get("canLaunch") and installed.get("integrity"))
        check("actual enabled_mods file contains Coop", "coop" in json.loads(enabled.read_text())["enabledMods"])
        tx = installed["transaction"]
        manifest = json.loads((game / ".coop-browser-backups" / tx / "manifest.json").read_text())
        check("install writes applied backup transaction", manifest["state"] == "applied"
              and any(row["path"] == "mods/coop/jars/coop.jar" and row["existed"] and row.get("backupSha256")
                      for row in manifest["files"]))
        restored = bridge.request("/api/v1/game/rollback", {"confirm": True})
        enabled_after = enabled.read_bytes() if enabled.exists() else None
        check("rollback restores original enable configuration and existing mod", enabled_after == enabled_before
              and restored.get("integrity") and not restored.get("canLaunch"))
        installed_jar = mod / "jars/coop.jar"
        installed_jar.unlink()
        damaged = bridge.request("/api/v1/game/verify")
        check("missing installed core is detected as integrity failure", not damaged.get("integrity")
              and not damaged.get("canLaunch"))
        repaired = bridge.request("/api/v1/game/repair", {"confirm": True})
        check("repair restores deleted installed core from separate payload", repaired.get("canLaunch")
              and repaired.get("integrity") and digest(installed_jar) == payload_hashes["coop.jar"])
        check("repair never overwrites trusted source payload", payload_hashes ==
              {name: digest(payload / "jars" / name) for name in JARS})
        repair_rollback = bridge.request("/api/v1/game/rollback", {"confirm": True})
        check("repair rollback faithfully restores pre-repair missing-file state", not installed_jar.exists()
              and not repair_rollback.get("integrity") and not repair_rollback.get("canLaunch"))
        repaired_again = bridge.request("/api/v1/game/repair", {"confirm": True})
        check("repair can run again after rollback", repaired_again.get("integrity") and repaired_again.get("canLaunch"))
        check("all operations preserve four original engine JARs", core_hashes(game) == before)
        check("supplied game source remains unchanged", core_hashes(original) == before)
        check("source unified stage core remains unchanged", all(digest(stage / "jars" / name) == payload_hashes[name]
              for name in JARS))
        bridge.close()
        check("normal service shutdown clears only its instance marker", not (state / "instance.json").exists()
              and installed_jar.is_file())
        report["finalEngineSha256"] = core_hashes(game)
    except Exception as error:
        message = str(error)
        if bridge is not None:
            for value in (bridge.code, bridge.cookie, bridge.csrf):
                if value:
                    message = message.replace(value, "[REDACTED]")
        report["error"] = {"type": type(error).__name__, "message": message}
    finally:
        if bridge is not None:
            bridge.close()
        shutil.rmtree(temp, ignore_errors=True)
    report["tests"] = len(report["checks"])
    report["passed"] = sum(row["passed"] for row in report["checks"])
    report["failed"] = sum(not row["passed"] for row in report["checks"]) + int("error" in report)
    report["apiSmokePassed"] = report["failed"] == 0
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    base = Path(__file__).resolve().parents[1]
    parser.add_argument("--stage", type=Path, default=base / "staging/unified/coop")
    parser.add_argument("--game", type=Path, required=True)
    parser.add_argument("--game-runtime", action="store_true")
    parser.add_argument("--output", type=Path, default=base / "reports/browser2/unified-nested-smoke.json")
    args = parser.parse_args()
    result = run(args.stage.resolve(), args.game.resolve(), args.game_runtime)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result["apiSmokePassed"] else 1)
