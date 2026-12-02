"""Stage public dependencies and local engine libraries for the 0.3.3 source build."""
import argparse
import hashlib
import shutil
import tempfile
import urllib.request
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
FORUM_SHA256 = "1f27d75d7f315fb72c075d2377ad7cf278cf105086fe23bf1d4b76a2eb1c4ae7"
MAVEN = "https://repo.maven.apache.org/maven2/"
DEPENDENCIES = (
    ("local-test-deps/lib/flatlaf-3.6.jar", "coop/jars/flatlaf.jar",
     "com/formdev/flatlaf/3.6/flatlaf-3.6.jar",
     "2df1e3183600262a15f76aa4ae5acc2c154e884f7672bddaaac66842a37cf3f0"),
    ("browser-launcher/steam/lib/steamworks4j-1.10.0.jar",
     "coop/CoopBrowser/steam/lib/steamworks4j-1.10.0.jar",
     "com/code-disaster/steamworks4j/steamworks4j/1.10.0/steamworks4j-1.10.0.jar",
     "2da3d053f0405b6aeb68f94ab281f8eb827e7a9fc66230b7efb077be8aec2d64"),
)


def prepare(game_core, forum_path):
    libraries = ("json.jar", "log4j-1.2.9.jar")
    for name in ("starfarer.api.jar", *libraries):
        if not (game_core / name).is_file():
            raise SystemExit(f"Missing {name} in game core directory {game_core}")
    if forum_path and hashlib.sha256(forum_path.read_bytes()).hexdigest() != FORUM_SHA256:
        raise SystemExit("The forum ZIP does not match the published 0.3.3 fingerprint.")
    with tempfile.TemporaryDirectory() as temporary:
        staging = Path(temporary)
        for dest, member, artifact, expected in DEPENDENCIES:
            target = staging / dest
            target.parent.mkdir(parents=True, exist_ok=True)
            if forum_path:
                with ZipFile(forum_path) as archive:
                    target.write_bytes(archive.read(member))
            else:
                with urllib.request.urlopen(MAVEN + artifact, timeout=60) as response, target.open("wb") as output:
                    shutil.copyfileobj(response, output)
            if hashlib.sha256(target.read_bytes()).hexdigest() != expected:
                raise SystemExit(f"Dependency checksum mismatch for {artifact}")
        for name in libraries:
            dest = staging / "offline-deps/starsector-core" / name
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(game_core / name, dest)
        for item in staging.rglob("*"):
            if item.is_file():
                target = ROOT / item.relative_to(staging)
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(item, target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--game-core", type=Path, required=True, help="directory containing starfarer.api.jar")
    parser.add_argument("--forum-zip", type=Path, help="use matching 0.3.3 dependencies offline")
    args = parser.parse_args()
    prepare(args.game_core, args.forum_zip)
    print("Build dependencies ready.")
