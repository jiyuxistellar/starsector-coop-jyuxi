#!/usr/bin/env python3
"""Real socket regression tests for the packaged local Java bridge.

Uses a private temporary no-game home. Pairing codes/cookies/CSRF values stay in
memory and are deliberately excluded from all output and evidence files.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
from pathlib import Path
import queue
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
from urllib.parse import urlsplit


class Harness:
    def __init__(self, project: Path, classes: Path, timeout: float = 8):
        self.project, self.timeout = project, timeout
        self.tmp = tempfile.TemporaryDirectory(prefix="coop-bridge-security-")
        root = Path(self.tmp.name)
        (root / "payload").mkdir()
        (root / "web").mkdir()
        (root / "web" / "index.html").write_text("<!doctype html><title>Local test</title>")
        (root / "web" / "app.js").write_text("'use strict';")
        (root / "web" / "style.css").write_text("body{color:#111}")
        cp = os.pathsep.join(str(p) for p in [
            classes, project / "jars/coop-launcher.jar", project / "jars/coop.jar",
            project / "offline-deps/starsector-core/json.jar",
            project / "offline-deps/starsector-core/log4j-1.2.9.jar",
        ])
        self.proc = subprocess.Popen([
            "java", "-Djava.awt.headless=true", f"-Dcoop.browser.home={root}",
            f"-Dcoop.browser.state={root / 'state'}", "-Dcoop.browser.port=0", "-Dcoop.browser.open=false",
            "-cp", cp, "coop.launcher.BrowserBridge",
        ], cwd=project, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.lines: queue.Queue[str] = queue.Queue()
        def consume():
            assert self.proc.stdout
            for line in self.proc.stdout:
                self.lines.put(line.rstrip())
        threading.Thread(target=consume, daemon=True).start()
        self.origin = self.code = None
        self.output_lines = []
        until = time.monotonic() + 20
        while time.monotonic() < until and not self.origin:
            if self.proc.poll() is not None:
                raise RuntimeError("bridge process exited before announcing local endpoint")
            try:
                line = self.lines.get(timeout=.3)
            except queue.Empty:
                continue
            self.output_lines.append(line)
            match = re.search(r"http://127\.0\.0\.1:\d+", line)
            if match:
                self.origin = match.group()
        if not self.origin:
            raise RuntimeError("bridge did not announce endpoint")
        self.host = urlsplit(self.origin).netloc
        self.port = urlsplit(self.origin).port
        self.cookie = self.csrf = None
        self.open_sockets: list[socket.socket] = []
        self.code = self.page_code()

    def page_code(self):
        status, headers, body = self.request(path="/", headers={"Sec-Fetch-Site":"none", "Sec-Fetch-Mode":"navigate", "Sec-Fetch-Dest":"document"})
        assert status == 200
        match=re.search(rb'<meta name="coop-local-pairing" content="([A-Za-z0-9_-]{32})">',body)
        assert match, "same-origin HTML missing automatic handoff"
        return match.group(1).decode()

    def request(self, method="GET", path="/api/v1/status", *, body=None,
                headers=None, auth=False, origin=False, timeout=None):
        h = {"Host": self.host, "Connection": "close"}
        if origin:
            h["Origin"] = self.origin
        if auth:
            h["Cookie"] = self.cookie
            if method == "POST":
                h["X-Coop-CSRF"] = self.csrf
        data = b""
        if body is not None:
            data = json.dumps(body).encode()
            h["Content-Type"] = "application/json"
            h["Content-Length"] = str(len(data))
        h.update(headers or {})
        raw = (f"{method} {path} HTTP/1.1\r\n" + "".join(f"{k}: {v}\r\n" for k, v in h.items()) + "\r\n").encode() + data
        return self.raw(raw, timeout=timeout)

    def raw(self, raw, timeout=None):
        with socket.create_connection(("127.0.0.1", self.port), timeout=timeout or self.timeout) as s:
            s.sendall(raw)
            out = bytearray()
            while True:
                chunk = s.recv(65536)
                if not chunk:
                    break
                out.extend(chunk)
        first, sep, data = bytes(out).partition(b"\r\n\r\n")
        assert sep, "missing HTTP response headers"
        lines = first.decode("ascii").split("\r\n")
        status = int(lines[0].split()[1])
        headers = {}
        for line in lines[1:]:
            name, _, value = line.partition(":")
            headers[name.lower()] = value.strip()
        return status, headers, data

    def pair(self):
        status, headers, data = self.request("POST", "/api/v1/session", body={"code": self.code}, origin=True)
        assert status == 200, "correct local pairing failed"
        self.cookie = headers["set-cookie"].split(";", 1)[0]
        self.csrf = json.loads(data)["csrf"]
        return headers, data

    def websocket(self, *, auth=False, origin=None, key=None, version="13"):
        s = socket.create_connection(("127.0.0.1", self.port), timeout=self.timeout)
        key = key or base64.b64encode(os.urandom(16)).decode()
        h = {"Host": self.host, "Upgrade": "websocket", "Connection": "Upgrade", "Sec-WebSocket-Version": version, "Sec-WebSocket-Key": key}
        if auth:
            h["Cookie"] = self.cookie
        if origin is not False:
            h["Origin"] = self.origin if origin is None else origin
        s.sendall(("GET /api/v1/events HTTP/1.1\r\n" + "".join(f"{k}: {v}\r\n" for k, v in h.items()) + "\r\n").encode())
        data = bytearray()
        while b"\r\n\r\n" not in data:
            data.extend(s.recv(4096))
        status = int(data.split(b" ", 2)[1])
        self.open_sockets.append(s)
        return s, status, bytes(data)

    def close(self):
        for s in self.open_sockets:
            try:
                s.close()
            except OSError:
                pass
        self.proc.terminate()
        try:
            self.proc.wait(timeout=8)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.proc.wait(timeout=5)
        self.tmp.cleanup()


def run(project, classes):
    h = Harness(project, classes)
    results = []
    def case(name, function):
        begin = time.monotonic()
        try:
            function()
            results.append({"name": name, "passed": True, "seconds": round(time.monotonic() - begin, 3)})
        except Exception as error:
            # Never stringify exception values: responses may contain session data.
            results.append({"name": name, "passed": False, "errorType": type(error).__name__, "seconds": round(time.monotonic() - begin, 3)})
    def check_status(expected, *args, **kwargs):
        status, _, _ = h.request(*args, **kwargs)
        assert status == expected
    try:
        case("UI is available without game or authentication", lambda: check_status(200, path="/"))
        def local_page_nonce():
            code1,code2=h.page_code(),h.page_code()
            assert code1 != code2 and code1 != h.code
            for code in (code1,code2):
                status,_,_=h.request("POST","/api/v1/session",body={"code":code},origin=True)
                assert status==200
        case("independent local tabs receive one-use automatic handoffs",local_page_nonce)
        case("foreign origin cannot obtain HTML handoff", lambda: check_status(403,path="/",headers={"Origin":"https://attacker.example"}))
        case("cross-site navigation cannot obtain HTML handoff", lambda: check_status(403,path="/",headers={"Sec-Fetch-Site":"cross-site","Sec-Fetch-Mode":"navigate"}))
        case("status requires local pairing", lambda: check_status(401))
        case("session recovery requires authentication", lambda: check_status(401, path="/api/v1/session"))
        case("DNS rebinding Host rejected", lambda: check_status(403, headers={"Host": "attacker.example"}))
        case("localhost alias is not an accepted Host", lambda: check_status(403, headers={"Host": f"localhost:{h.port}"}))
        case("foreign Origin rejected", lambda: check_status(403, headers={"Origin": "https://attacker.example"}))
        case("cross-site fetch rejected", lambda: check_status(403, headers={"Sec-Fetch-Site": "cross-site"}))
        case("pairing without Origin rejected", lambda: check_status(403, "POST", "/api/v1/session", body={"code": h.code}))
        case("pairing wrong code rejected", lambda: check_status(401, "POST", "/api/v1/session", body={"code": "invalid"}, origin=True))
        case("pairing code in URL rejected", lambda: check_status(400, path="/api/v1/session?code=redacted"))
        def valid_pair():
            headers, data = h.pair()
            cookie = headers["set-cookie"]
            assert "HttpOnly" in cookie and "SameSite=Strict" in cookie
            assert h.code.encode() not in data
        case("pairing uses HttpOnly SameSite cookie", valid_pair)
        case("used pairing code cannot be replayed", lambda: check_status(401, "POST", "/api/v1/session", body={"code": h.code}, origin=True))
        def session_recovery():
            status, _, data = h.request(path="/api/v1/session", auth=True)
            assert status == 200 and json.loads(data)["csrf"] == h.csrf
        case("page refresh recovers existing session", session_recovery)
        def preview_truth():
            status, _, data = h.request(auth=True)
            state = json.loads(data)
            assert status == 200 and state["preview"] is True
            assert state["game"]["running"] is False
            assert state["room"]["players"] is None
        case("no-game status never reports simulated game success", preview_truth)
        case("CSRF missing rejected", lambda: check_status(403, "POST", "/api/v1/game/launch", body={"confirm": True}, origin=True, headers={"Cookie": h.cookie}))
        case("CSRF incorrect rejected", lambda: check_status(403, "POST", "/api/v1/game/launch", body={"confirm": True}, origin=True, auth=True, headers={"X-Coop-CSRF": "invalid"}))
        case("mutation without explicit confirmation rejected", lambda: check_status(409, "POST", "/api/v1/game/launch", body={}, origin=True, auth=True))
        case("unauthenticated WS rejected", lambda: assert_equal(h.websocket()[1], 401))
        case("cross-origin WS rejected even with cookie", lambda: assert_equal(h.websocket(auth=True, origin="https://attacker.example")[1], 403))
        case("WS Origin is mandatory", lambda: assert_equal(h.websocket(auth=True, origin=False)[1], 400))
        case("invalid WS protocol version rejected", lambda: assert_equal(h.websocket(auth=True, version="12")[1], 400))
        case("invalid WS key rejected", lambda: assert_equal(h.websocket(auth=True, key="bad")[1], 400))
        case("authenticated WS handshake succeeds", lambda: assert_equal(h.websocket(auth=True)[1], 101))
        # Four persistent sockets must not exhaust the HTTP worker pool.
        def concurrency():
            for _ in range(3):
                assert h.websocket(auth=True)[1] == 101
            check_status(200, auth=True, timeout=3)
        case("four realtime tabs do not starve ordinary HTTP", concurrency)
        # Close all live sockets so a starvation failure cannot hide unrelated checks.
        for s in h.open_sockets:
            s.close()
        h.open_sockets.clear()
        case("raw path traversal rejected", lambda: check_status(400, path="/../mod_info.json"))
        case("encoded traversal rejected", lambda: check_status(400, path="/%2e%2e/mod_info.json"))
        case("backslash traversal rejected", lambda: check_status(400, path="/..\\mod_info.json"))
        case("arbitrary command endpoint absent", lambda: check_status(404, "POST", "/api/v1/exec", body={"command": "ignored"}, origin=True, auth=True))
        case("arbitrary file endpoint absent", lambda: check_status(404, path="/api/v1/files/etc/passwd", auth=True))
        case("unregistered report download rejected", lambda: check_status(404, path="/api/v1/download/unknown", auth=True))
        case("duplicate Host rejected", lambda: assert_equal(h.raw(f"GET / HTTP/1.1\r\nHost: {h.host}\r\nHost: attacker.example\r\n\r\n".encode())[0], 400))
        case("request smuggling Transfer-Encoding rejected", lambda: assert_equal(h.raw(f"GET / HTTP/1.1\r\nHost: {h.host}\r\nTransfer-Encoding: chunked\r\n\r\n".encode())[0], 400))
        case("oversized body rejected", lambda: assert_equal(h.raw(f"POST /api/v1/session HTTP/1.1\r\nHost: {h.host}\r\nOrigin: {h.origin}\r\nContent-Type: application/json\r\nContent-Length: 65537\r\n\r\n".encode())[0], 413))
        def security_headers():
            status, hdr, _ = h.request(path="/")
            assert status == 200
            assert "frame-ancestors 'none'" in hdr["content-security-policy"]
            assert hdr["x-content-type-options"] == "nosniff"
            assert hdr["referrer-policy"] == "no-referrer"
            assert hdr["cache-control"] == "no-store"
        case("served UI has CSP and no-store security headers", security_headers)
        def no_console_credentials():
            time.sleep(.05)
            lines=list(h.output_lines)
            while not h.lines.empty():lines.append(h.lines.get_nowait())
            assert all(h.code not in line and h.csrf not in line and h.cookie not in line for line in lines)
            assert all(not re.search(r"[A-Za-z0-9_-]{32}",line) for line in lines)
        case("stdout never contains handoff cookie or CSRF credentials",no_console_credentials)
        def identity_is_unprivileged():
            status,_,data=h.request(path="/api/v1/bridge-identity")
            identity=json.loads(data)
            assert status==200 and identity["product"]=="starsector-coop-browser"
            assert not any(k in identity for k in ("csrf","code","cookie","root"))
        case("instance identity exposes no session credentials",identity_is_unprivileged)
    finally:
        h.close()
    return {"suite": "bridge-http-ws-security", "kind": "real-debian-process-and-loopback-sockets", "gameInstalled": False, "tests": len(results), "passed": sum(x["passed"] for x in results), "failed": sum(not x["passed"] for x in results), "results": results}


def assert_equal(value, expected):
    assert value == expected


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--project", type=Path, default=Path(__file__).resolve().parents[2])
    p.add_argument("--classes", type=Path)
    p.add_argument("--output", type=Path)
    args = p.parse_args()
    result = run(args.project.resolve(), (args.classes or args.project / "browser-launcher/build/classes").resolve())
    rendered = json.dumps(result, ensure_ascii=False, indent=2)
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(rendered + "\n")
    print(rendered)
    return 1 if result["failed"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
