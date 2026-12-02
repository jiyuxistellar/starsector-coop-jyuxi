#!/usr/bin/env python3
"""Three-platform mod ZIP reusing each game's Java; no bundled JVM or engine."""
from __future__ import annotations
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import sys
import zipfile

HERE = Path(__file__).resolve().parents[1]
ROOT = HERE.parent
sys.path.insert(0, str(ROOT / 'scripts'))
from release_identity import load_release, check_version_checker, verify_jars
from package import tree, write_usage_guide


def build(output: Path, stage: Path | None = None) -> Path:
    identity = load_release(ROOT)
    check_version_checker(ROOT, identity)
    verify_jars(ROOT, identity)
    stage = stage or HERE / 'staging/game-java/coop'
    if stage.exists():
        shutil.rmtree(stage)
    stage.mkdir(parents=True)
    output.mkdir(parents=True, exist_ok=True)
    for name in ('mod_info.json', 'release.json', 'coop.version'):
        shutil.copy2(ROOT / name, stage / name)
    for name in ('jars', 'data', 'graphics'):
        tree(ROOT / name, stage / name)
    # Keep an independent trusted copy: damaged installed JARs can be replaced
    # without the bridge locking them on Windows.
    browser = stage / 'CoopBrowser'
    payload = browser / 'payload'
    payload.mkdir(parents=True)
    for name in ('mod_info.json', 'coop.version'):
        shutil.copy2(ROOT / name, payload / name)
    for name in ('jars', 'data', 'graphics'):
        tree(ROOT / name, payload / name)
    tree(HERE / 'web', browser / 'web')
    steam = browser / 'steam'
    steam.mkdir()
    shutil.copy2(HERE / 'steam/steam-bridge.jar', steam / 'steam-bridge.jar')
    tree(HERE / 'steam/lib', steam / 'lib')
    (browser / 'docs').mkdir()
    write_usage_guide(browser / 'docs/USAGE.md', identity.core_version)
    (browser / 'lib').mkdir()
    for name in ('json.jar', 'log4j-1.2.9.jar'):
        shutil.copy2(ROOT / 'offline-deps/starsector-core' / name, browser / 'lib' / name)
    shutil.copy2(HERE / 'build/coop-browser-bridge.jar', browser / 'bridge.jar')
    for name in ('start.cmd', 'start-windows.ps1', 'probe-game-java.ps1', 'start.sh'):
        shutil.copy2(HERE / 'scripts' / name, browser / name)
    for name in ('Windows_Start.cmd', 'Windows模块启动.cmd', 'Coop Launcher.cmd'):
        shutil.copy2(ROOT / 'Windows模块启动.cmd', stage / name)
    for name, source in (('Linux_Start.sh', 'Linux模块启动.sh'), ('macOS_Start.command', 'macOS模块启动.command'), ('Linux模块启动.sh', 'Linux模块启动.sh'), ('macOS模块启动.command', 'macOS模块启动.command')):
        shutil.copy2(ROOT / source, stage / name)
        (stage / name).chmod(0o755)
    (browser / 'start.sh').chmod(0o755)
    for name in ('老版本Windows启动器.cmd', 'Legacy_Desktop.cmd'):
        shutil.copy2(ROOT / '旧版桌面启动器.cmd', stage / name)
    metadata = dict(coreVersion=identity.core_version, browserVersion=identity.browser_version,
                    distribution='game-java', nativeRuntimes=[], runtimeSource='platform-specific game Java',
                    requiresInstalledGameForService=True, offlineHtmlPreview=True, separateRepairPayload=True)
    (browser / 'version.json').write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    (stage / 'README.txt').write_text(
        '星际共航 ' + identity.core_version + ' 跨平台测试包\n\n'
        '本包复用各系统游戏自带 Java 17，保留浏览器界面，不附带 Java 或可选模组。\n'
        '房主与所有客机统一使用此版本，不能只替换其中一端。\n\n'
        '1. 退出旧游戏与旧启动器服务，备份存档。\n'
        '2. 将旧 mods/coop 移到 mods 文件夹外备份，再把本包整个 coop 文件夹解压到 mods。\n'
        '3. 确认结构为 游戏目录/mods/coop/mod_info.json，不要多套一层目录。\n'
        'macOS 原版的 mods 在游戏应用包内。Finder 中对目标 .app 选择“显示包内容”，将 coop 放入其中的 mods。Apple Silicon 运行所用 RC8 的 Intel Java 需要 Rosetta。\n'
        '4. Windows 双击 Windows_Start.cmd；Linux 执行 sh Linux_Start.sh；macOS 执行 sh macOS_Start.command。自动打开浏览器。\n'
        '5. 安装检查显示尚未启用 Coop 或启用列表带 UTF-8 BOM 时，点击“修复安装”。已有可选模组继续使用原安装。\n'
        '6. 创建或加入设置完成后，点击页面的启动游戏。\n\n'
        'Windows 也可双击 老版本Windows启动器.cmd（英文入口 Legacy_Desktop.cmd）打开桌面面板。\n'
        '桌面面板使用本包的联机核心和游戏自带 Java，支持创建及加入直连房间。带开局等待的邀请、Steam 和樱花隧道设置请用浏览器入口。\n'
        '切换启动器前退出游戏和原先的启动器服务，释放仍在使用的探测端口。\n'
        '不需要联网安装 Java，不需要管理员权限。Windows 使用 jre，Linux 使用 jre_linux，macOS 使用 Contents/Home。Apple Silicon 使用 Intel 游戏包时仍需要 Rosetta。无游戏时打开 CoopBrowser/web/index.html 可看离线界面，不执行真实操作。\n'
        '点击“一键导出”会自动收集当前可读取的完整游戏日志、轮转日志和启动控制台，将脱敏 ZIP 保存到系统桌面。可直接从桌面发送。\n'
        '下载若出现“不能将下载行为传输到 IDM”，请暂停 IDM 的浏览器接管，使用浏览器自带下载。\n'
        '本文件是标准 ZIP，下载完整后可用 Windows 自带解压。SHA256SUMS.txt 列出包内校验。\n'
        '共享殖民地按房间人数累计基础管理额度，每人两处。人类管理员的指派由主机确认后同步。\n'
        '各系统的实机联机验证情况见随本版本提供的开发记录。\n'
        '原作者 AyoKeito；非官方扩展开发/维护：给予舾。\n', encoding='utf-8-sig')
    lines = [hashlib.sha256(p.read_bytes()).hexdigest() + '  ' + p.relative_to(stage).as_posix()
             for p in sorted(stage.rglob('*')) if p.is_file()]
    (stage / 'SHA256SUMS.txt').write_text('\n'.join(lines) + '\n', encoding='utf-8')
    artifact = output / ('Coop-' + identity.core_version + '-Game-Java.zip')
    with zipfile.ZipFile(artifact, 'w', zipfile.ZIP_DEFLATED, compresslevel=6, allowZip64=False) as target:
        for p in sorted(stage.rglob('*')):
            if p.is_file():
                target.write(p, 'coop/' + p.relative_to(stage).as_posix())
    with zipfile.ZipFile(artifact) as check:
        if check.testzip() is not None:
            raise ValueError('ZIP CRC verification failed')
    return artifact


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--output-dir', type=Path, default=HERE / 'dist')
    args = parser.parse_args()
    artifact = build(args.output_dir.resolve())
    print(json.dumps(dict(artifact=str(artifact), bytes=artifact.stat().st_size,
                         sha256=hashlib.sha256(artifact.read_bytes()).hexdigest())))
