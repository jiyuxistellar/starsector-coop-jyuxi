"""Offline Linux CLI and process-plan checks. No external process except Java 17 test code and sh."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import uuid
import zipfile


def digest(data):
    return hashlib.sha256(data).hexdigest()


def execute(args, env=None, ok=True):
    result = subprocess.run(args, cwd=work, env=env, capture_output=True, text=True, timeout=90)
    if (result.returncode == 0) != ok:
        print(result.stdout, result.stderr, flush=True)
        raise AssertionError("unexpected exit " + str(result.returncode))
    if not ok:
        assert result.stderr.strip()
    return result


def copy_entry(archive, name, destination):
    data = archive.read(name)
    destination.parent.mkdir(parents=True, exist_ok=True)
    with destination.open("xb") as output:
        output.write(data)
    assert digest(destination.read_bytes()) == digest(data)


def fixture(seat):
    root = work / seat
    prefs = work / ("prefs H 房主" if seat == "H" else "prefs A 客机")
    prefs.mkdir(mode=0o700)
    install = root / "mods/coop"
    with zipfile.ZipFile(rc8) as z:
        # Static reads of the stock script, version, classpath and libraries. No game code is run.
        for name in z.namelist():
            if not name.startswith("starsector/") or name.endswith("/"):
                continue
            rel = Path(name.removeprefix("starsector/"))
            if rel.is_absolute() or ".." in rel.parts:
                raise ValueError("invalid fixture path")
            if (len(rel.parts) == 1 and rel.suffix == ".jar") or str(rel) in (
                    "starsector.sh", "jre_linux/release", "compiler_directives.txt",
                    "native/linux/liblwjgl64.so", "native/linux/libopenal64.so", "native/linux/libjinput-linux64.so"):
                copy_entry(z, name, root / rel)
    with zipfile.ZipFile(candidate) as z:
        for name in ("Linux_Start.sh", "Linux模块启动.sh", "CoopBrowser/start.sh", "CoopBrowser/bridge.jar",
                     "CoopBrowser/lib/json.jar", "CoopBrowser/lib/log4j-1.2.9.jar", "jars/coop-forks.jar"):
            copy_entry(z, "coop/" + name, install / name)
    (install / "CoopBrowser/payload").mkdir()
    # New, local argv recorder. It permits directory preflight only, never the bridge or game.
    standin = root / "jre_linux/bin/java"
    standin.parent.mkdir()
    with os.fdopen(os.open(standin, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o700), "w") as stub:
        stub.write("#!" + sys.executable + "\n" + """import os, sys, json
a = sys.argv[1:]
if a == ["-version"]:
    print('version "17"')
elif a[4:5] == ["coop.launcher.BrowserDataDirectory"]:
    os.execv(os.environ['PROBE_JAVA'], [os.environ['PROBE_JAVA'], *a])
elif 'coop.launcher.BrowserBridge' in a:
    print(json.dumps(a))
else:
    raise RuntimeError("unexpected executable request")
""")
    return install, prefs


def shell(seat, phase):
    install, prefs = fixtures[seat]
    entry = install / ("Linux_Start.sh" if seat == "H" else "Linux模块启动.sh")
    state = states[seat]
    env = dict(os.environ, COOP_BROWSER_FOREGROUND="1", PROBE_JAVA=str(java))
    assert "COOP_BROWSER_STATE" not in env
    prefix = ["sh", str(entry)]
    basic = ["--data-dir", str(state)]
    extra = ["--game-prefs-dir", str(prefs)]
    script = install / 'CoopBrowser/start.sh'
    execute(["sh","-n",str(script)])
    assert "--game-prefs-dir" in execute(prefix + ["--help"], env).stdout
    for flags in [basic, basic + extra]:
        output = execute(prefix + flags, env)
        actual = json.loads(output.stdout)
        assert actual == ["-Dfile.encoding=UTF-8", "-Dcoop.browser.home=" + str(install / "CoopBrowser"),
                          "-cp", "bridge.jar:lib/*:payload/jars/*", "coop.launcher.BrowserBridge", *flags]
        print("CLI", seat, phase, "full" if flags != basic else "state-only", "exact=true bridgeLaunched=false")
    if phase == "initial":
        for name, flags in (("without-state",extra), ("empty",basic + [extra[0],""]),
                            ("incomplete",basic + [extra[0]]), ("duplicate",basic + extra + extra),
                            ("unknown",basic + ["--other",str(prefs)]),
                            ("relative",basic + [extra[0],"relative"])):
            result = execute(prefix + flags, env, ok=False)
            print("CLI_STOP", seat, name, "exit=" + str(result.returncode), "reported=true")
    else:
        other = "A" if seat == "H" else "H"
        result = execute(prefix + basic + [extra[0],str(fixtures[other][1])],env,ok=False)
        assert "其他安装或席位" in result.stderr
        print("CLI_STOP", seat, "cross-seat", "exit=" + str(result.returncode), "reported=true reason=其他安装或席位")


if __name__ == "__main__":
    java, rc8, candidate, original_bridge, tests, out = [Path(p).resolve() for p in sys.argv[1:]]
    assert out.is_relative_to("/workspace") and not out.exists()
    out.mkdir()
    work = out
    (work / "test-only.flag").touch()
    token = uuid.uuid4().hex
    states = {seat: Path("/workspace/coop-browser-data-" + token + " " + seat) for seat in "HA"}
    assert all(not p.exists() and not p.is_symlink() for p in states.values())
    fixtures = {seat: fixture(seat) for seat in "HA"}
    klass = "coop.launcher.BrowserGamePreferencesTest"
    controls = []
    for seat in "HA":
        shell(seat, "initial")
        install, prefs = fixtures[seat]
        assert not list(prefs.iterdir())
        bridge = install / "CoopBrowser/bridge.jar"
        lib = bridge.parent / "lib"
        with zipfile.ZipFile(candidate) as z:
            for name in ("coop-launcher.jar","coop.jar"):
                copy_entry(z, "coop/jars/" + name, install / "CoopBrowser/payload/jars" / name)
        deps = [str(lib/"*"),str(install/"CoopBrowser/payload/jars/*"),str(tests)]
        result = execute([java,"-cp",os.pathsep.join([str(original_bridge), *deps]),klass+"$Control",work/seat])
        controls.append(result.stdout.strip())
        print("SEALED", seat, result.returncode, controls[-1])
    proc = execute([java, "-cp", os.pathsep.join([str(bridge), *deps]), klass, work,
                    states["H"], states["A"], *controls])
    print(proc.stdout,proc.stderr,sep="",end="")
    assert "WARNING" not in proc.stderr and proc.stdout.count("MARKER ") == 4
    print("TEST_EXIT",proc.returncode)
    for seat in "HA":
        shell(seat, "reopen")
    print("PASS shell, plans and marker readback")
