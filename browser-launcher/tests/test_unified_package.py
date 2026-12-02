#!/usr/bin/env python3
"""Audit the exported ZIP, including original runtime bytes and repair source.

This checks the actual deliverable, not a mocked packaging implementation.
It does not claim Windows/macOS runtime or cross-platform game validation.
"""
from __future__ import annotations

import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
import sys
import tarfile
import zipfile
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts"))
from release_identity import load_release


def audit(artifact: Path, prior: Path | None = None, runtime_bundle: Path | None = None) -> dict:
    if (prior is None) == (runtime_bundle is None):
        raise ValueError("Select one original runtime directory or unified runtime reference")
    identity = load_release(Path(__file__).resolve().parents[2])
    result = {"checks": 0, "runtimeFiles": {}, "failed": 0}

    def check(condition: bool, message: str) -> None:
        if not condition:
            raise AssertionError(message)
        result["checks"] += 1

    with zipfile.ZipFile(artifact) as exported:
        names = exported.namelist()
        check(exported.testzip() is None, "Exported ZIP CRC failure")
        check(len(names) == len(set(names)), "Duplicate ZIP entries")
        check(artifact.name == identity.artifact_name, "Artifact filename differs from authoritative release identity")
        check(all(name.startswith("coop/") and ".." not in name.split("/") for name in names), "Invalid export root")
        for name in ("Windows模块启动.cmd", "Linux模块启动.sh", "macOS模块启动.command"):
            check("coop/" + name in names, "Missing native entry: " + name)
        legacy = exported.read("coop/Coop Launcher.cmd").decode("ascii")
        check('CoopBrowser\\start.cmd' in legacy, "Legacy default entry does not open browser")
        check(names.count("coop/CoopBrowser/web/index.html") == 1, "Missing shared UI")
        check(not any("/runtime/bin/" in name for name in names), "Obsolete platform-only runtime layout")
        check(not any(name.rsplit("/", 1)[-1] in {"starfarer_obf.jar", "starfarer.api.jar", "starsector.exe", "starsector.sh", "serial.dat"} for name in names), "Game engine or license unexpectedly bundled")
        check(not any(name.endswith((".log", ".pyc")) or "__pycache__" in name for name in names), "Temporary build/test output bundled")
        for name in ("mod_info.json", "coop.version", "jars/coop.jar", "jars/coop-forks.jar", "jars/coop-launcher.jar"):
            check(exported.read("coop/" + name) == exported.read("coop/CoopBrowser/payload/" + name), "Trusted repair source differs: " + name)
        mod = json.loads(exported.read("coop/mod_info.json"))
        revision = json.loads(exported.read("coop/release.json"))
        versions = json.loads(exported.read("coop/CoopBrowser/version.json"))
        check(mod["version"] == identity.core_version and mod["author"] == "AyoKeito", "Core version or original author drift")
        check(revision == {"browserRevision": identity.browser_revision}, "Duplicate or incorrect release metadata")
        check(versions["coreVersion"] == identity.core_version and versions["browserVersion"] == identity.browser_version,
              "Packaged UI metadata differs from source identity")
        major, minor, patch = identity.checker_version
        checker = json.loads(exported.read("coop/coop.version"))["modVersion"]
        check(all(checker[key] == value for key, value in zip(("major", "minor", "patch"), (major, minor, patch))),
              "Derived Version Checker metadata is stale")
        for filename in ("coop/jars/coop.jar", "coop/jars/coop-forks.jar", "coop/jars/coop-launcher.jar", "coop/CoopBrowser/bridge.jar"):
            with zipfile.ZipFile(BytesIO(exported.read(filename))) as jar:
                manifest = jar.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n ", "")
            expected = identity.browser_version if filename.endswith("bridge.jar") else identity.core_version
            check("Implementation-Version: " + expected + "\r\n" in manifest, "Packaged JAR has wrong release identity: " + filename)
        check(exported.read("coop/CoopBrowser/start-windows.ps1").startswith(b"\xef\xbb\xbf"), "PowerShell 5.1 Chinese text has no UTF8 BOM")
        windows = exported.read("coop/CoopBrowser/start-windows.ps1").decode("utf-8-sig")
        check("payload\\jars\\*" in windows and "javaw.exe" in windows, "Windows holds installed JARs or console runtime")
        unix = exported.read("coop/CoopBrowser/start.sh").decode("utf-8")
        check("$COOP_BROWSER_DIR/payload/jars/*" in unix, "Unix launcher uses installed JARs as repair source")
        for line in exported.read("coop/SHA256SUMS.txt").decode("utf-8").splitlines():
            expected, relative = line.split("  ", 1)
            check(hashlib.sha256(exported.read("coop/" + relative)).hexdigest() == expected, "Export manifest hash mismatch: " + relative)
        for profile in ("windows-x64", "linux-amd64", "macos-intel"):
            if runtime_bundle is not None:
                original = runtime_bundle
                prefix = "coop/CoopBrowser/runtimes/" + profile + "/"
            else:
                suffix = ".tar.gz" if profile == "linux-amd64" else ".zip"
                matches = sorted(prior.glob("CoopBrowser-*-" + profile + suffix))
                if len(matches) != 1:
                    raise ValueError("Expected one frozen runtime reference for " + profile)
                original = matches[0]
                prefix = "CoopBrowser/runtime/"
            copied = "coop/CoopBrowser/runtimes/" + profile + "/"
            count = 0
            if original.name.endswith(".zip"):
                with zipfile.ZipFile(original) as source:
                    for entry in source.infolist():
                        if entry.filename.startswith(prefix) and not entry.is_dir():
                            relative = entry.filename[len(prefix):]
                            check(exported.read(copied + relative) == source.read(entry), "Runtime byte mismatch: " + profile + "/" + relative)
                            count += 1
            else:
                with tarfile.open(original, "r:gz") as source:
                    for entry in source:
                        if entry.name.startswith(prefix) and entry.isfile():
                            relative = entry.name[len(prefix):]
                            with source.extractfile(entry) as stream:
                                check(exported.read(copied + relative) == stream.read(), "Runtime byte mismatch: " + profile + "/" + relative)
                            count += 1
            check(count > 100, "Missing runtime contents: " + profile)
            check(copied + "release" in names and any(name.startswith(copied + "legal/") for name in names), "Runtime license metadata missing: " + profile)
            result["runtimeFiles"][profile] = count
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--artifact", type=Path, required=True)
    runtime_source = parser.add_mutually_exclusive_group(required=True)
    runtime_source.add_argument("--runtime-archives-dir", type=Path)
    runtime_source.add_argument("--runtime-bundle", type=Path)
    options = parser.parse_args()
    audit(options.artifact, options.runtime_archives_dir, options.runtime_bundle)
