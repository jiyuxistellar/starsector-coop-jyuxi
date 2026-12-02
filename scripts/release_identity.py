#!/usr/bin/env python3
"""Release identity from mod_info.json plus release.json only.

The Version Checker file and JAR manifests are derived outputs. Build and
package commands check them; only the explicit --sync-version-checker command
updates that source-side derived file, before a frozen validation gate starts.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
from pathlib import Path
import re
import zipfile


@dataclass(frozen=True)
class ReleaseIdentity:
    core_version: str
    browser_revision: str

    @property
    def browser_version(self) -> str:
        return self.core_version if self.browser_revision == "release" else self.core_version + "-" + self.browser_revision

    @property
    def artifact_name(self) -> str:
        revision = "" if self.browser_revision == "release" else "_" + self.browser_revision
        return "Starsector_Coop_" + self.core_version + revision + "_三平台整合测试包.zip"

    @property
    def checker_version(self) -> tuple[int, int, int]:
        parts = re.split(r"[-+]", self.core_version, maxsplit=1)[0].split(".")
        return int(parts[0]), int(parts[1]), int(parts[2]) if len(parts) == 3 else 0


def load_release(root: Path) -> ReleaseIdentity:
    mod = json.loads((root / "mod_info.json").read_text(encoding="utf-8"))
    release = json.loads((root / "release.json").read_text(encoding="utf-8"))
    if set(release) != {"browserRevision"}:
        raise ValueError("release.json must contain only browserRevision; core version belongs to mod_info.json")
    version, revision = mod.get("version"), release.get("browserRevision")
    if not isinstance(version, str) or not re.fullmatch(r"[0-9]+\.[0-9]+(?:\.[0-9]+)?(?:[-+][A-Za-z0-9.-]+)?", version):
        raise ValueError("Invalid core version in mod_info.json")
    if not isinstance(revision, str) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9]*(?:\.[A-Za-z0-9]+)*", revision):
        raise ValueError("Invalid browserRevision in release.json")
    return ReleaseIdentity(version, revision)


def version_checker_metadata(root: Path, identity: ReleaseIdentity) -> dict:
    current = json.loads((root / "coop.version").read_text(encoding="utf-8"))
    # Preserve upstream URLs, authorship-related names and all unknown metadata.
    updated = json.loads(json.dumps(current))
    major, minor, patch = identity.checker_version
    details = dict(updated.get("modVersion", {}))
    details.update({"major": major, "minor": minor, "patch": patch})
    updated["modVersion"] = details
    return updated


def check_version_checker(root: Path, identity: ReleaseIdentity) -> None:
    current = json.loads((root / "coop.version").read_text(encoding="utf-8"))
    if current != version_checker_metadata(root, identity):
        raise ValueError("coop.version is stale; run python3 scripts/release_identity.py --sync-version-checker before validation")


def sync_version_checker(root: Path, identity: ReleaseIdentity) -> None:
    updated = version_checker_metadata(root, identity)
    (root / "coop.version").write_text(json.dumps(updated, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def jar_manifest(jar: Path) -> dict[str, str]:
    with zipfile.ZipFile(jar) as stream:
        raw = stream.read("META-INF/MANIFEST.MF").decode("utf-8")
    logical = []
    for line in raw.replace("\r\n", "\n").split("\n"):
        if line.startswith(" ") and logical:
            logical[-1] += line[1:]
        else:
            logical.append(line)
    result = {}
    for line in logical:
        if not line:
            if result:
                break
            continue
        key, separator, value = line.partition(": ")
        if separator:
            result[key] = value
    return result


def verify_jars(root: Path, identity: ReleaseIdentity, *, bridge: bool = True) -> None:
    for name in ("coop.jar", "coop-forks.jar", "coop-launcher.jar"):
        attrs = jar_manifest(root / "jars" / name)
        if attrs.get("Implementation-Version") != identity.core_version:
            raise ValueError(name + " does not match mod_info.json; rebuild the release artifacts")
        if name == "coop-launcher.jar" and attrs.get("Coop-Launcher-Revision") != identity.browser_version:
            raise ValueError("coop-launcher.jar revision does not match release.json")
    if bridge:
        attrs = jar_manifest(root / "browser-launcher/build/coop-browser-bridge.jar")
        expected = {"Implementation-Version": identity.browser_version,
                    "Coop-Core-Version": identity.core_version,
                    "Coop-Browser-Revision": identity.browser_revision}
        if any(attrs.get(key) != value for key, value in expected.items()):
            raise ValueError("Browser bridge was built from a different release identity; rebuild it")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--sync-version-checker", action="store_true")
    parser.add_argument("--verify-jars", action="store_true", help="Read-only check of final core, Forks, desktop and bridge JAR identities")
    options = parser.parse_args()
    identity = load_release(options.root)
    if options.sync_version_checker:
        sync_version_checker(options.root, identity)
    else:
        check_version_checker(options.root, identity)
    if options.verify_jars:
        verify_jars(options.root, identity)
    print(json.dumps({"coreVersion": identity.core_version, "browserVersion": identity.browser_version,
                      "browserRevision": identity.browser_revision, "artifactName": identity.artifact_name}))
