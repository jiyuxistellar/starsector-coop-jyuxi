#!/usr/bin/env python3
"""Build one Coop mod containing three native browser-launcher entries.

The inspected preceding distributions or a delivered unified ZIP provide the
frozen runtimes. No game engine is bundled. A separate trusted payload permits repairing damaged installed mod
files, and avoids holding installed JARs open on Windows during installation.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import shutil
import stat
import sys
import tarfile
import zipfile

HERE = Path(__file__).resolve().parents[1]
ROOT = HERE.parent
sys.path.insert(0, str(ROOT / "scripts"))
from release_identity import load_release, check_version_checker, verify_jars
PROFILES = ("windows-x64", "linux-amd64", "macos-intel")


def archive_for_profile(archives: Path, profile: str) -> Path:
    suffix = ".tar.gz" if profile == "linux-amd64" else ".zip"
    matches = sorted(archives.glob("CoopBrowser-*-" + profile + suffix))
    if len(matches) != 1:
        raise ValueError("Expected one frozen runtime archive for " + profile)
    return matches[0]


def tree(source: Path, destination: Path) -> None:
    shutil.copytree(source, destination, dirs_exist_ok=True,
                    ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))


def write_usage_guide(destination: Path, core_version: str) -> None:
    guide = (HERE / 'docs/USAGE.md').read_text(encoding='utf-8')
    title, body = guide.split('\n', 1)
    destination.write_text(title + '\n\n发行版本 **' + core_version + '**。\n' + body, encoding='utf-8')


def safe_member(destination: Path, name: str) -> Path:
    relative = PurePosixPath(name)
    if relative.is_absolute() or ".." in relative.parts or "\\" in name:
        raise ValueError("Unsafe archive member")
    selected = destination.joinpath(*relative.parts)
    if not selected.resolve().is_relative_to(destination.resolve()):
        raise ValueError("Archive member escapes destination")
    return selected


def extract_subtree(archive: Path, prefix: str, destination: Path) -> None:
    destination.mkdir(parents=True, exist_ok=True)
    count = 0
    if archive.name.endswith(".zip"):
        with zipfile.ZipFile(archive) as source:
            for item in source.infolist():
                if not item.filename.startswith(prefix) or item.is_dir():
                    continue
                name = item.filename[len(prefix):]
                if not name:
                    continue
                if stat.S_ISLNK(item.external_attr >> 16):
                    raise ValueError("Runtime archive contains an unreviewed link")
                target = safe_member(destination, name)
                target.parent.mkdir(parents=True, exist_ok=True)
                with source.open(item) as inp, target.open("wb") as out:
                    shutil.copyfileobj(inp, out)
                target.chmod((item.external_attr >> 16) & 0o777 or 0o644)
                count += 1
    else:
        with tarfile.open(archive, "r:gz") as source:
            for item in source:
                if not item.name.startswith(prefix) or item.isdir():
                    continue
                name = item.name[len(prefix):]
                if not name:
                    continue
                if not item.isfile():
                    raise ValueError("Runtime archive contains an unreviewed special entry")
                target = safe_member(destination, name)
                target.parent.mkdir(parents=True, exist_ok=True)
                with source.extractfile(item) as inp, target.open("wb") as out:
                    shutil.copyfileobj(inp, out)
                target.chmod(item.mode & 0o777 or 0o644)
                count += 1
    if not count:
        raise ValueError("No files found for archive subtree " + prefix)


def build(archives: Path | None, output: Path, runtime_bundle: Path | None = None) -> Path:
    if (archives is None) == (runtime_bundle is None):
        raise ValueError("Choose one original distribution directory or unified runtime bundle")
    identity = load_release(ROOT)
    check_version_checker(ROOT, identity)
    verify_jars(ROOT, identity)
    output.mkdir(parents=True, exist_ok=True)
    stage = HERE / "staging" / "unified" / "coop"
    if stage.exists():
        shutil.rmtree(stage)
    stage.mkdir(parents=True)
    for item in ("mod_info.json", "release.json", "coop.version", "Coop Launcher.cmd", "旧版桌面启动器.cmd",
                 "Windows模块启动.cmd", "Linux模块启动.sh", "macOS模块启动.command"):
        shutil.copy2(ROOT / item, stage / item)
    shutil.copy2(ROOT / "旧版桌面启动器.cmd", stage / "老版本Windows启动器.cmd")
    for folder in ("data", "graphics", "jars"):
        tree(ROOT / folder, stage / folder)
    browser = stage / "CoopBrowser"
    browser.mkdir()
    shutil.copy2(HERE / "build/coop-browser-bridge.jar", browser / "bridge.jar")
    tree(HERE / "web", browser / "web")
    tree(HERE / "docs", browser / "docs")
    write_usage_guide(browser / "docs/USAGE.md", identity.core_version)
    (browser / "lib").mkdir()
    for name in ("json.jar", "log4j-1.2.9.jar"):
        shutil.copy2(ROOT / "offline-deps/starsector-core" / name, browser / "lib" / name)
    payload = browser / "payload"
    payload.mkdir()
    shutil.copy2(ROOT / "mod_info.json", payload / "mod_info.json")
    shutil.copy2(ROOT / "coop.version", payload / "coop.version")
    for folder in ("data", "graphics", "jars"):
        tree(ROOT / folder, payload / folder)
    for name in ("start.cmd", "start-windows.ps1", "probe-game-java.ps1", "start.sh"):
        shutil.copy2(HERE / "scripts" / name, browser / name)
    for profile in PROFILES:
        if runtime_bundle is not None:
            extract_subtree(runtime_bundle, "coop/CoopBrowser/runtimes/" + profile + "/", browser / "runtimes" / profile)
        else:
            extract_subtree(archive_for_profile(archives, profile), "CoopBrowser/runtime/", browser / "runtimes" / profile)
        runtime = browser / "runtimes" / profile
        if profile != "windows-x64":
            for relative in ("bin/java", "lib/jspawnhelper"):
                file = runtime / relative
                if file.is_file():
                    file.chmod(file.stat().st_mode | 0o100)
        if not (runtime / "release").is_file() or not (runtime / "legal").is_dir():
            raise ValueError("Runtime metadata or license files missing: " + profile)
    # Complete original mod distributions, not compile-only stubs.
    if runtime_bundle is not None:
        extract_subtree(runtime_bundle, "coop/CoopBrowser/payload/bundled-mods/", payload / "bundled-mods")
    else:
        extract_subtree(archive_for_profile(archives, "windows-x64"), "CoopBrowser/payload/bundled-mods/", payload / "bundled-mods")
    (stage / "README_三平台启动.md").write_text(
        "# 星际共航三平台整合测试包\n\n"
        "Coop 核心 " + identity.core_version + "；浏览器启动器 " + identity.browser_version + "。\n\n"
        "完整解压后，把整个 coop 文件夹放入游戏的 mods 文件夹，避免多套一层目录。\n"
        "按系统双击根目录入口：Windows模块启动.cmd、Linux模块启动.sh、macOS模块启动.command。\n"
        "会自动打开默认浏览器并连接本机服务，自动识别所在游戏目录；无需输入网址或配对码。\n"
        "若 Linux 文件管理器尚未允许直接运行脚本，在本目录终端执行 sh Linux模块启动.sh。\n"
        "若 macOS 解压工具丢失执行权限，在本目录终端执行 sh macOS模块启动.command；首次运行遵循系统安全提示。\n"
        "macOS 随包 Java 为 Intel x86_64；Apple Silicon 需要可用的 Rosetta 2，仍待对应设备实测。\n\n"
        "没有游戏时可以在任意目录打开完整界面，页面会明确显示无游戏预览；不会假装已安装或启动游戏。\n"
        "浏览器关闭后，桥接服务和已启动游戏继续运行。服务日志在用户目录 .starsector-coop-browser/logs 中。\n"
        "安装/修复/启动等按钮保留实际操作确认。Coop Forks 的可用性以安装检查详情为准。\n"
        "CoopBrowser/payload 是用于安装与修复的独立原始文件，请勿删除。\n\n"
        "Coop Launcher.cmd 打开浏览器。Windows 也可双击 老版本Windows启动器.cmd 运行直连桌面面板。\n"
        "带开局等待的邀请、Steam 和樱花隧道设置请用浏览器入口。\n"
        "回滚前退出游戏与桥接服务，备份存档及配置，再整包恢复所有端一致的旧版本。\n\n"
        "原作者 AyoKeito；非官方扩展开发/维护：给予舾。保留原作者署名与随包运行时 legal 许可。\n"
        "包中不含游戏本体。自动化检查不代表 Windows/macOS 原生游戏或跨平台同场战斗已实机验收。\n",
        encoding="utf-8")
    (browser / "version.json").write_text(json.dumps({
        "browserVersion": identity.browser_version,
        "browserRevision": identity.browser_revision,
        "coreVersion": identity.core_version,
        "sharedFrontend": True, "separateRepairPayload": True,
        "nativeRuntimes": list(PROFILES),
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    for name in ("Linux模块启动.sh", "macOS模块启动.command", "CoopBrowser/start.sh"):
        (stage / name).chmod(0o755)
    manifest = []
    for file in sorted(stage.rglob("*")):
        if file.is_file():
            manifest.append(hashlib.sha256(file.read_bytes()).hexdigest() + "  " + file.relative_to(stage).as_posix())
    (stage / "SHA256SUMS.txt").write_text("\n".join(manifest) + "\n", encoding="utf-8")
    artifact = output / identity.artifact_name
    with zipfile.ZipFile(artifact, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as target:
        for file in sorted(stage.rglob("*")):
            if file.is_file():
                target.write(file, "coop/" + file.relative_to(stage).as_posix())
    print(json.dumps({"artifact": str(artifact), "sha256": hashlib.sha256(artifact.read_bytes()).hexdigest(),
                      "size": artifact.stat().st_size, "stage": str(stage)}, ensure_ascii=False))
    return artifact


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    runtime_source = parser.add_mutually_exclusive_group(required=True)
    runtime_source.add_argument("--runtime-archives-dir", type=Path)
    runtime_source.add_argument("--runtime-bundle", type=Path,
                                help="Previously exported unified ZIP; only frozen runtimes and optional mods are reused")
    parser.add_argument("--output-dir", type=Path, default=HERE / "dist")
    options = parser.parse_args()
    build(options.runtime_archives_dir.resolve() if options.runtime_archives_dir else None,
          options.output_dir.resolve(), options.runtime_bundle.resolve() if options.runtime_bundle else None)
