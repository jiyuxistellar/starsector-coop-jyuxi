#!/usr/bin/env python3
"""Test final small ZIP and extracted root-entry HTTP/install/repair/rollback."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import zipfile
from test_unified_nested_smoke import run as nested_smoke


def run(project, game):
    result = {'suite': 'game-java-small-package', 'nativeWindowsAccepted': False,
              'nativeMacAccepted': False, 'nativeGameEntered': False, 'checks': []}
    def check(name, truth):
        result['checks'].append({'name': name, 'passed': bool(truth)})
        assert truth, name
    spec = importlib.util.spec_from_file_location('package_game_runtime', project / 'browser-launcher/scripts/package_game_runtime.py')
    module = importlib.util.module_from_spec(spec)
    import sys
    sys.path.insert(0, str(project / 'browser-launcher/scripts'))
    spec.loader.exec_module(module)
    try:
        with tempfile.TemporaryDirectory(prefix='coop-small-') as tmp:
            temp = Path(tmp) / '路径 with spaces'
            temp.mkdir()
            artifact = module.build(temp / 'download', temp / 'staging/coop')
            expected = json.loads((project / 'mod_info.json').read_text())['version']
            check('ASCII download filename contains current version', artifact.name == 'Coop-' + expected + '-Game-Java.zip' and artifact.name.isascii())
            check('small ZIP is below 15 MB without shipping another Java', artifact.stat().st_size < 15_000_000)
            with zipfile.ZipFile(artifact) as z:
                names = z.namelist()
                check('all ZIP CRCs pass and member names are unique', z.testzip() is None and len(names) == len(set(names)))
                check('Windows built-in extraction uses plain DEFLATE, no ZIP64', all(i.compress_type == zipfile.ZIP_DEFLATED and i.extract_version <= 20 for i in z.infolist()))
                check('no traversal or absolute archive paths', all(n.startswith('coop/') and '..' not in Path(n).parts and '\\' not in n for n in names))
                check('package has no Java runtimes or optional-mod distributions', not any('/runtimes/' in n or '/bundled-mods/' in n or n.endswith(('/java', '/java.exe', '/javaw.exe')) for n in names))
                check('all three ASCII root entries and legacy desktop remain', all('coop/' + n in names for n in ['Windows_Start.cmd', 'Linux_Start.sh', 'macOS_Start.command', 'Legacy_Desktop.cmd']))
                legacy = z.read('coop/老版本Windows启动器.cmd')
                check('clearly named Windows desktop entry launches the Swing app using game Java',
                      legacy == z.read('coop/Legacy_Desktop.cmd')
                      and b'jre\\bin\\javaw.exe' in legacy and b'coop.launcher.CoopLauncherApp' in legacy)
                for jar in ('coop.jar', 'coop-forks.jar', 'coop-launcher.jar', 'flatlaf.jar'):
                    current = (project / 'jars' / jar).read_bytes()
                    check('installed and independent repair JAR match final production: ' + jar,
                          z.read('coop/jars/' + jar) == current and z.read('coop/CoopBrowser/payload/jars/' + jar) == current)
                check('bridge is exactly the tested final JAR', z.read('coop/CoopBrowser/bridge.jar') == (project / 'browser-launcher/build/coop-browser-bridge.jar').read_bytes())
                check('Windows Java probe helper is included exactly with UTF-8 BOM', z.read('coop/CoopBrowser/probe-game-java.ps1') == (project / 'browser-launcher/scripts/probe-game-java.ps1').read_bytes() and z.read('coop/CoopBrowser/probe-game-java.ps1').startswith(b'\xef\xbb\xbf'))
                for line in z.read('coop/SHA256SUMS.txt').decode().splitlines():
                    sha, rel = line.split('  ', 1)
                    assert hashlib.sha256(z.read('coop/' + rel)).hexdigest() == sha, rel
                check('entire delivered file checksum manifest verifies', True)
                z.extractall(temp / 'extracted')
            nested = nested_smoke(temp / 'extracted/coop', game, game_runtime=True)
            result['extractedPackageSmoke'] = nested
            check('actual extracted root entry and authenticated file transactions pass', nested['apiSmokePassed'] and nested['tests'] >= 27)
            result['checks'].extend(nested['checks'])
    except Exception as error:
        result['error'] = {'type': type(error).__name__, 'message': str(error)}
    result['tests'] = len(result['checks'])
    result['passed'] = sum(c['passed'] for c in result['checks'])
    result['failed'] = sum(not c['passed'] for c in result['checks']) + int('error' in result)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--project', type=Path, required=True)
    parser.add_argument('--game', type=Path, required=True)
    parser.add_argument('--classes', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    result = run(args.project.resolve(), args.game.resolve())
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n')
    print(json.dumps({k: v for k, v in result.items() if k not in ('checks', 'extractedPackageSmoke')}, ensure_ascii=False))
    raise SystemExit(bool(result['failed']))
