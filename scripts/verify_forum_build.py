"""Check a clean source rebuild against the published 0.3.3 player package."""
import argparse
import hashlib
import io
from pathlib import Path
from zipfile import ZipFile

from prepare_source_build import FORUM_SHA256

COMPONENTS = (
    "jars/coop.jar", "jars/coop-forks.jar", "jars/coop-launcher.jar",
    "CoopBrowser/bridge.jar", "CoopBrowser/steam/steam-bridge.jar",
)
METADATA = "META-INF/MANIFEST.MF"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def inventory(archive):
    names = [item.filename for item in archive.infolist() if not item.is_dir()]
    if len(names) != len(set(names)):
        raise ValueError("Duplicate ZIP members")
    return set(names)


def verify_manifest(archive):
    manifest = "coop/SHA256SUMS.txt"
    listed = set()
    for line in archive.read(manifest).decode("utf-8-sig").splitlines():
        digest, relative = line.split("  ", 1)
        path = "coop/" + relative
        if path in listed or sha(archive.read(path)) != digest:
            raise ValueError(f"Invalid manifest entry: {relative}")
        listed.add(path)
    if listed != inventory(archive) - {manifest}:
        raise ValueError("Package manifest coverage mismatch")


def main(reference, rebuilt):
    if sha(reference.read_bytes()) != FORUM_SHA256:
        raise ValueError("Wrong reference package")
    with ZipFile(reference) as official, ZipFile(rebuilt) as local:
        verify_manifest(official)
        verify_manifest(local)
        expected = inventory(official)
        present = inventory(local)
        # The source checkout retains upstream's FlatLaf license alongside the runtime library.
        extra_notices = {"coop/jars/FLATLAF-LICENSE.txt", "coop/CoopBrowser/payload/jars/FLATLAF-LICENSE.txt"}
        if expected - present or (present - expected) - extra_notices:
            raise ValueError(f"Package members differ: {sorted((expected ^ present) - extra_notices)}")
        compared = set()
        for component in COMPONENTS:
            path = "coop/" + component
            for package in (official, local):
                if component.startswith("jars/"):
                    repair = "coop/CoopBrowser/payload/" + component
                    if package.read(repair) != package.read(path):
                        raise ValueError(f"Repair payload differs: {component}")
                    compared.add(repair)
            with ZipFile(io.BytesIO(official.read(path))) as original, ZipFile(io.BytesIO(local.read(path))) as new:
                members = inventory(original)
                if members != inventory(new):
                    raise ValueError(f"JAR members differ: {component}")
                changed = sorted(n for n in members - {METADATA} if original.read(n) != new.read(n))
                if changed:
                    raise ValueError(f"{component}: {len(changed)} mismatches, first is {changed[0]}")
                # Generated dates and archive metadata can differ. Check declared runtime identities.
                def identity(jar):
                    lines = jar.read(METADATA).decode().splitlines()
                    return {line for line in lines if line.startswith(
                        ("Implementation-Version:", "Main-Class:", "Class-Path:", "Coop-Core-Version:",
                         "Coop-Browser-Revision:", "Coop-Launcher-Revision:", "Coop-Git-Commit:"))}
                if identity(original) != identity(new):
                    raise ValueError(f"Runtime manifest differs: {component}")
                print(f"{component}: {sum(n.endswith('.class') for n in members)} identical classes")
            compared.add(path)
        for path in sorted(expected - compared - {"coop/SHA256SUMS.txt"}):
            if official.read(path) != local.read(path):
                raise ValueError(f"Package resource differs: {path}")
        print(f"Checked all {len(expected)} reference entries; {len(present - expected)} additional license files.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    parser.add_argument("rebuilt", type=Path)
    args = parser.parse_args()
    main(args.reference, args.rebuilt)
