#!/usr/bin/env python3
"""Build only the Java 17 desktop launcher, retaining the delivered core/Forks bytes.

Run from any directory with a JDK 17+ available as ``java``.  Uses only shipped
dependencies; no Gradle dependency resolution or game/core recompilation occurs.
The obsolete animation implementation stays compiled for source compatibility,
but CoopLauncherApp never installs it. Its portrait helper provides static art.
"""
from pathlib import Path
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from release_identity import load_release, check_version_checker
REPORT = ROOT / "reports/BROWSER2"
BUILD = ROOT / "browser-launcher/build/desktop-no-intro"
JAVA = os.environ.get("COOP_BUILD_JAVA", "java")
TEST_JAVA = os.environ.get("COOP_TEST_JAVA", JAVA)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    identity = load_release(ROOT)
    check_version_checker(ROOT, identity)
    REPORT.mkdir(parents=True, exist_ok=True)
    shutil.rmtree(BUILD, ignore_errors=True)
    classes = BUILD / "classes"
    tests = BUILD / "tests"
    classes.mkdir(parents=True)
    tests.mkdir()
    preserved = {name: digest(ROOT / "jars" / name)
                 for name in ("coop.jar", "coop-forks.jar")}
    libraries = [ROOT / "jars/coop.jar", ROOT / "jars/flatlaf.jar",
                 ROOT / "offline-deps/starsector-core/json.jar",
                 ROOT / "offline-deps/starsector-core/log4j-1.2.9.jar"]
    log_path = REPORT / "desktop-no-intro-build-test.log"
    with log_path.open("w", encoding="utf-8") as log:
        def run(command):
            log.write("COMMAND=" + json.dumps(command) + "\n")
            log.flush()
            result = subprocess.run(command, cwd=ROOT, stdout=log, stderr=subprocess.STDOUT)
            log.write("EXIT_CODE=" + str(result.returncode) + "\n")
            log.flush()
            if result.returncode:
                raise RuntimeError("Build/test command failed; see " + str(log_path))

        # This environment's compiler module omits ct.sym, so --release 17 is
        # unavailable. Use the existing bridge build's source/target 17 flags;
        # COOP_TEST_JAVA can point at the packaged Java 17 for runtime validation.
        compiler = [JAVA, "-m", "jdk.compiler/com.sun.tools.javac.Main",
                    "-source", "17", "-target", "17", "-encoding", "UTF-8"]
        source_files = sorted((ROOT / "src/launcher/java").rglob("*.java"))
        run(compiler + ["-cp", os.pathsep.join(map(str, libraries)), "-d", str(classes)]
            + list(map(str, source_files)))
        version = identity.core_version
        manifest = ("Manifest-Version: 1.0\r\n"
                    "Implementation-Title: Starsector Coop V1 Launcher\r\n"
                    f"Implementation-Version: {version}\r\n"
                    f"Coop-Launcher-Revision: {identity.browser_version}\r\n"
                    "Main-Class: coop.launcher.CoopLauncherApp\r\n\r\n")
        target = ROOT / "jars/coop-launcher.jar"
        with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as jar:
            def add(name, data):
                info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                info.external_attr = 0o644 << 16
                jar.writestr(info, data)
            add("META-INF/MANIFEST.MF", manifest.encode("utf-8"))
            for base in (classes, ROOT / "src/launcher/resources"):
                for path in sorted(base.rglob("*")):
                    if path.is_file():
                        add(path.relative_to(base).as_posix(), path.read_bytes())

        # Launcher regression tests execute against the final delivered launcher
        # JAR, never the loose production class directory.
        runner = BUILD / "DesktopLauncherRegressionRunner.java"
        runner.write_text('''import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.*;
import static org.junit.platform.engine.discovery.DiscoverySelectors.*;
public class DesktopLauncherRegressionRunner {
 public static void main(String[] args) {
  var request=LauncherDiscoveryRequestBuilder.request().selectors(selectPackage("coop.launcher")).build();
  var listener=new SummaryGeneratingListener();
  var launcher=LauncherFactory.create(); launcher.registerTestExecutionListeners(listener); launcher.execute(request);
  var summary=listener.getSummary(); summary.printTo(new java.io.PrintWriter(System.out));
  summary.printFailuresTo(new java.io.PrintWriter(System.out));
  System.out.printf("DESKTOP_SUMMARY found=%d succeeded=%d skipped=%d aborted=%d failed=%d%n",summary.getTestsFoundCount(),summary.getTestsSucceededCount(),summary.getTestsSkippedCount(),summary.getTestsAbortedCount(),summary.getTestsFailedCount());
  if(summary.getTotalFailureCount()>0) System.exit(1);
 }
}
''', encoding="utf-8")
        junit = sorted((ROOT / "local-test-deps/lib").glob("*.jar"))
        test_cp = [target] + libraries + junit
        test_sources = sorted((ROOT / "src/test/java/coop/launcher").glob("*.java"))
        run(compiler + ["-cp", os.pathsep.join(map(str, test_cp)), "-d", str(tests)]
            + list(map(str, test_sources + [runner])))
        run([TEST_JAVA, "-Djava.awt.headless=true", "-cp", os.pathsep.join(map(str, [tests] + test_cp)),
             "DesktopLauncherRegressionRunner"])
    after = {name: digest(ROOT / "jars" / name) for name in preserved}
    if after != preserved:
        raise RuntimeError("Core/Forks bytes changed unexpectedly")
    counts = re.search(r"DESKTOP_SUMMARY found=(\d+) succeeded=(\d+) skipped=(\d+) aborted=(\d+) failed=(\d+)",
                       log_path.read_text(encoding="utf-8"))
    if not counts:
        raise RuntimeError("JUnit summary missing")
    report = {"launcher_jar_sha256": digest(target), "preserved_jars_sha256": preserved,
              "core_and_forks_unchanged": True, "javac_source_target": 17,
              "test_java": TEST_JAVA,
              "production_launcher_sources": len(source_files),
              "tests": dict(zip(("found", "succeeded", "skipped", "aborted", "failed"),
                                map(int, counts.groups()))),
              "test_log": str(log_path.relative_to(ROOT)),
              "animation_class_retained_unused": True,
              "desktop_native_window_acceptance": False}
    (REPORT / "desktop-no-intro-artifact.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
