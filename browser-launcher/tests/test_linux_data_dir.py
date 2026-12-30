"""Offline only. Invoke with compiled classes, dependencies directory and a new evidence path."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import uuid

src = Path(__file__).resolve().parents[1]
entry = src.parent / "Linux模块启动.sh"
names = ("Linux_Start.sh", entry.name)


def digest(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()


def tree(root):
    result = {}
    for p in [root, *sorted(root.rglob("*"))]:
        info = p.lstat()
        value = "link" if p.is_symlink() else digest(p) if p.is_file() else "dir"
        result[str(p.relative_to(root))] = (info.st_uid, oct(info.st_mode & 0o7777), value)
    return result


def fixture(seat):
    root = out / seat
    home = root / "CoopBrowser"
    (home / "payload").mkdir(parents=True)
    for flag in ("starsector.sh", "starfarer.api.jar"):
        (root / flag).touch()
    for name in names:
        shutil.copyfile(entry, root / name)
        assert digest(root / name) == digest(entry)
        print(name, digest(root / name))
    shutil.copyfile(src / "scripts/start.sh", home / "start.sh")
    print("start.sh", digest(home / "start.sh"))
    stub = root / "jre_linux/bin/java"
    stub.parent.mkdir(parents=True)
    # A new executable text fixture. No permission changes to existing files.
    with os.fdopen(os.open(stub, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o700), "w") as f:
        f.write("""#!/bin/sh
set -eu
if [ "$1" = -version ]; then echo 'version "17"'; exit 0; fi
if [ "$5" = coop.launcher.BrowserDataDirectory ]; then
  exec "$TEST_JAVA" -XX:-UsePerfData "$1" "$2" -cp "$TEST_CP" "$5" "$6"
fi
[ "$#" = 8 ] && [ "$6" = coop.launcher.BrowserBridge ] && [ "$7" = --data-dir ] || exit 9
printf 'stub %s\\n' "$8"
""")
    return root


def run(seat, args, success=False, extra=None):
    result = subprocess.run(["sh", str(roots[seat] / names[seat]), *args], cwd=out,
                            env={**env, **(extra or {})}, capture_output=True, text=True, timeout=12)
    print(seat, args, extra, result.returncode, result.stdout, result.stderr, flush=True)
    assert (result.returncode == 0) == success
    if not success:
        assert result.stderr


def option(p):
    return ["--data-dir", str(p)]


if __name__ == "__main__":
    classes, deps, out = (Path(x).resolve() for x in sys.argv[1:])
    out.mkdir()
    java = Path(os.environ["JDK17"]) / "bin/java"
    cp = f"{classes}:{deps}/*"
    base = Path("/workspace") / ("coop-browser-data-" + uuid.uuid4().hex)
    targets = [Path(str(base) + suffix) for suffix in ("H", " A 中文")]
    env = dict(os.environ, COOP_BROWSER_NO_OPEN="1", TEST_CP=cp, TEST_JAVA=str(java))
    assert "COOP_BROWSER_STATE" not in env and "COOP_BROWSER_FOREGROUND" not in env
    assert not any(x.exists() or x.is_symlink() for x in targets)
    roots = [fixture(label) for label in "HA"]
    for i in range(2):
        run(i, ["--help"], True)
        for args in (["--data-dir"], option(""), ["--other"], option(targets[i]) * 2,
                     option("@never-read"), option("relative"), option("/outside/never-read"), option("/workspace"),
                     option(str(base) + "/../other"), option(str(base) + "/nested")):
            run(i, args)
        run(i, option(targets[i]), extra={"COOP_BROWSER_STATE": "conflict"})
        run(i, option(targets[i]), extra={"JAVA_TOOL_OPTIONS": "-Dcoop.browser.state=conflict"})
        assert not targets[i].exists() and not (out / "conflict").exists()
    occupied = Path(str(base) + "-file")
    occupied.write_text("keep")
    run(0, option(occupied))
    assert occupied.read_text() == "keep"
    occupied.unlink()
    occupied.mkdir(mode=0o700)
    run(0, option(occupied))
    assert not list(occupied.iterdir())
    occupied.rmdir()
    occupied.symlink_to(out)
    run(0, option(occupied))
    occupied.unlink()
    for i, target in enumerate(targets):
        run(i, option(target), True)
        (target / "game.json").write_text('{"seat":"' + "HA"[i] + '"}')
        subprocess.run([java, "-XX:-UsePerfData", "-cp", cp, "coop.launcher.BrowserDataDirectoryTest",
                        classes, roots[i] / "CoopBrowser", target], check=True)
    for i, target in enumerate(targets):
        peer = targets[1-i]
        before, other = tree(target), tree(peer)
        print("before", target, before)
        run(1-i, option(target))
        assert tree(target) == before
        run(i, option(target), True)
        after = tree(target)
        assert tree(peer) == other and before.items() <= after.items()
        assert len(after) == len(before) + 1
        logs = list((target / "logs").glob("*.log"))
        assert len(logs) == 2 and all(x.read_text() == f"stub {target}\n" for x in logs)
        assert "HA"[i] in (target / "game.json").read_text()
        print("reopened", target, after, "peer unchanged")
        for name in ("logs", "steam", "sakura"):
            sub = target / name
            saved = out / ("saved-" + name)
            sub.rename(saved)
            sub.symlink_to(peer / name)
            prev = tree(target)
            run(i, option(target))
            assert tree(target) == prev and tree(peer) == other
            sub.unlink()
            saved.rename(sub)
        collision = target / "instance.lock"
        collision.unlink()
        collision.mkdir(mode=0o700)
        prev = tree(target)
        run(i, option(target))
        assert prev == tree(target)
        collision.rmdir()
        collision.touch()
        marker = target / "instance.json"
        marker.write_text("{}")
        prev = tree(target)
        run(i, option(target))
        assert prev == tree(target)
        marker.unlink()
        assert after == tree(target)
        snapshot = out / ("tree-" + "HA"[i])
        for name, (_, mode, value) in after.items():
            dest = snapshot / name
            if value == "dir":
                dest.mkdir(mode=0o700)
            else:
                with os.fdopen(os.open(dest, os.O_WRONLY | os.O_CREAT | os.O_EXCL, int(mode, 8)), "wb") as f:
                    f.write((target / name).read_bytes())
        assert tree(snapshot) == after
    for target in targets:
        shutil.rmtree(target)
    print("PASS offline file fixtures only")
