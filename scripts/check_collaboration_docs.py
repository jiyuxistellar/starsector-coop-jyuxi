"""Offline checks for the public collaboration documents. No game, network or dependencies."""
from __future__ import annotations
import argparse, csv, hashlib, json, re, sys
from pathlib import Path
from urllib.parse import unquote, urlsplit


def check(root: Path, base: Path, delivery: bool) -> None:
    def need(value, message):
        if not value:
            raise ValueError(message)
    def file(rel):
        path = root / rel
        return path if path.is_file() else base / rel
    def rows(rel):
        with file(rel).open(encoding='utf-8-sig', newline='') as fh:
            return list(csv.DictReader(fh, delimiter='\t'))
    def hashes(directory, rel, count=None):
        lines = (directory / rel).read_text(encoding='utf-8-sig').splitlines()
        if count is not None:
            need(len(lines) == count, '清单条数：'+rel)
        seen = set()
        for line in lines:
            digest, name = line.split('  ', 1)
            path = Path(name)
            need(not path.is_absolute() and '..' not in path.parts and name not in seen,
                 '无效或重复的项目：'+name)
            need(hashlib.sha256((directory/path).read_bytes()).hexdigest() == digest,
                 '内容摘要变化：'+name)
            seen.add(name)
        return seen
    hashes(root/'docs/baseline/1.1', 'SHA256SUMS.txt', 11)
    research = 'docs/research/mod-compatibility/'
    e = json.loads(file(research+'EVIDENCE_INDEX.json').read_text(encoding='utf-8'))
    ids = set(range(1,23)) - {19}
    need({a['i'] for a in e['A']} == ids and len(e['A']) == 21, '模组范围')
    need({v['i'] for v in e['C']} == ids, '风险／续接覆盖')
    need([b['code'] for b in e['B']] == [f'B{i:02}' for i in range(1,44)], 'B01–B43')
    for b in e['B']:
        need(set(b['mods']) <= ids and len(b['mods']) == b['count'], '机制覆盖：'+b['code'])
    need(set(e['K']) == {f'K{i}' for i in range(1,20)}, 'K1–K19')
    need(len(e['refs'])==228 and len({(r[2],r[3]) for r in e['refs']})==123,
         '逐类签名或目标/符号计数')
    need(e['progress']['runtime_checked']==[], '静态研究不应出现实机通过')
    srcs = rows(research+'MOD_SOURCES.tsv')
    need(len(srcs)==21 and {int(s['优先序']) for s in srcs}==ids, '来源表数量')
    for s in srcs:
        a = next(x for x in e['A'] if x['i']==int(s['优先序']))
        need(a['modId']==s['mod ID'] and a['sha256']==s['原包SHA-256'] and
             re.fullmatch('[0-9a-f]{64}', a['sha256']) and
             urlsplit(s['公开发布定位']).scheme=='https','来源或摘要不符：'+s['名称'])
    disp = rows('docs/status/DISPOSITION_198.tsv')
    need(len(disp)==198 and len({r['核对键'] for r in disp})==198 and list(disp[0]) == ['核对键', '本轮场景', '789记录', '差异与核查边界', '代码处置', '提交或保护依据', '实际离线验证', '按类反查行', '实机', '最短复验条件与结果', '随后独立报告范围'], '198 条原键')
    need(len({x['核对键'] for x in rows('docs/status/PROTECTED_REGRESSIONS.tsv')})==18,'保护编号')
    for k in range(1,10):
        need(f'G{k:02}' in file('docs/baseline/MOD_COMPATIBILITY_SUPPLEMENT.md').read_text(encoding='utf-8'),
             '缺通用领域 '+str(k))
    # Authored package inventory only: do not inspect unrelated repo files or historical logs.
    inventory = file('docs/COLLABORATION_FILES.txt').read_text(encoding='utf-8').splitlines()
    need(len(inventory)==len(set(inventory)), '文件清单重复')
    for rel in inventory:
        need(not Path(rel).is_absolute() and '..' not in Path(rel).parts and file(rel).is_file(),
             '找不到交付项：'+rel)
        if not rel.endswith('.md'):
            continue
        txt = file(rel).read_text(encoding='utf-8-sig')
        for link in re.findall(r'\[[^\]]*\]\(([^()\s]+)\)', txt):
            url = urlsplit(link)
            if url.scheme in ('http','https','mailto') or not url.path:
                continue
            path = Path(rel).parent / unquote(url.path)
            need(not Path(url.path).is_absolute() and file(path).is_file(), f'{rel}: 无效引用 {link}')
    if delivery:
        names=hashes(root,'docs/COLLABORATION_SHA256.txt')
        need(set(inventory)==names|{'docs/COLLABORATION_SHA256.txt'}, '交付清单覆盖不符')
    print(f'OK: 11 baseline digests; 21 mods; 43 mechanisms; 9 areas; 19 source groups; '
          f'228 references; 198 keys; 18 protected keys; {len(inventory)} files.')

if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--repo-root', type=Path, default=Path(__file__).resolve().parents[1])
    ap.add_argument('--base', type=Path, help='Existing clone for inherited link targets; when omitted uses repo root.')
    ap.add_argument('--delivery', action='store_true', help='Verify this revision of the collaboration manifest; original 38-file ZIP has a separate checksum.')
    args=ap.parse_args()
    try:
        check(args.repo_root.resolve(),(args.base or args.repo_root).resolve(),args.delivery)
    except (ValueError, KeyError, OSError) as exc:
        print('FAIL:',exc,file=sys.stderr);sys.exit(1)
