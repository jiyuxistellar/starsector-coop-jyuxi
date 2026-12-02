#!/usr/bin/env python3
"""Offline build; reuses delivered 0.2.63 launcher/core business modules."""
import argparse, os, shutil, subprocess, sys, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parents[1]
PROJECT = HERE.parent
sys.path.insert(0, str(PROJECT / 'scripts'))
from release_identity import load_release, check_version_checker, verify_jars

def build():
    subprocess.run([sys.executable, str(HERE / "steam/build.py")], check=True)
    identity = load_release(PROJECT)
    check_version_checker(PROJECT, identity)
    verify_jars(PROJECT, identity, bridge=False)
    classes = HERE / 'build/classes'
    shutil.rmtree(classes, ignore_errors=True)
    classes.mkdir(parents=True)
    cp = os.pathsep.join(map(str,[PROJECT/'jars/coop-launcher.jar', PROJECT/'jars/coop.jar',
        PROJECT/'offline-deps/starsector-core/json.jar', PROJECT/'offline-deps/starsector-core/log4j-1.2.9.jar']))
    generated = HERE / 'build/generated/coop/launcher/BrowserBuildInfo.java'
    generated.parent.mkdir(parents=True, exist_ok=True)
    generated.write_text('''package coop.launcher;
/** Immutable release stamp, generated from mod_info.json and release.json. */
public final class BrowserBuildInfo {
    public static final String CORE_VERSION = "'''+identity.core_version+'''";
    public static final String BROWSER_REVISION = "'''+identity.browser_revision+'''";
    public static final String BROWSER_VERSION = "'''+identity.browser_version+'''";
    private BrowserBuildInfo() { }
}
''', encoding='utf-8')
    sources = sorted((HERE/'src').rglob('*.java')) + [generated]
    compiler = ['java', '-m', 'jdk.compiler/com.sun.tools.javac.Main',
                '-encoding', 'UTF-8', '-source', '17', '-target', '17']
    subprocess.run(compiler + ['-cp', cp, '-d', str(classes), *map(str, sources)], check=True)
    # The published RC8 edition patch compiled this unit with local-variable debug information.
    manager = HERE / 'src/coop/launcher/BrowserGameManager.java'
    subprocess.run(compiler + ['-g', '-cp', os.pathsep.join([str(classes), cp]),
                               '-d', str(classes), str(manager)], check=True)
    out = HERE/'build/coop-browser-bridge.jar'
    with zipfile.ZipFile(out,'w',zipfile.ZIP_DEFLATED) as z:
        z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMain-Class: coop.launcher.BrowserBridge\r\n'
                   +'Implementation-Version: '+identity.browser_version+'\r\n'
                   +'Coop-Core-Version: '+identity.core_version+'\r\n'
                   +'Coop-Browser-Revision: '+identity.browser_revision+'\r\n\r\n')
        for f in sorted(classes.rglob('*.class')): z.write(f,f.relative_to(classes))
    print(out)

if __name__ == '__main__': build()
