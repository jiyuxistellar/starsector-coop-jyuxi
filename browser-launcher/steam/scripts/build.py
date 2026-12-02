#!/usr/bin/env python3
"""Build the optional Java17 Steam sidecar without changing the game JVM or core dependencies."""
import argparse, hashlib, json, pathlib, shutil, subprocess, zipfile

BASE=pathlib.Path(__file__).resolve().parents[1]
PIN='2da3d053f0405b6aeb68f94ab281f8eb827e7a9fc66230b7efb077be8aec2d64'

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--java',default=shutil.which('java') or 'java')
    parser.add_argument('--javac')
    parser.add_argument('--test',action='store_true')
    parser.add_argument('--output',type=pathlib.Path,default=BASE/'build')
    args=parser.parse_args()
    dep=BASE/'lib/steamworks4j-1.10.0.jar'
    if hashlib.sha256(dep.read_bytes()).hexdigest()!=PIN:raise SystemExit('Steamworks dependency checksum mismatch')
    output=args.output.resolve();output.mkdir(parents=True,exist_ok=True)
    classes=output/'classes'
    if classes.exists():shutil.rmtree(classes)
    classes.mkdir()
    sources=sorted((BASE/'src').rglob('*.java'))
    if args.test:sources+=sorted((BASE/'tests').rglob('*.java'))
    compiler=[args.javac] if args.javac else [args.java,'-m','jdk.compiler/com.sun.tools.javac.Main']
    cmd=compiler+['-encoding','UTF-8','-source','17','-target','17','-cp',str(dep),'-d',str(classes)]+[str(p) for p in sources]
    proc=subprocess.run(cmd,capture_output=True,text=True)
    (output/'compile.log').write_text(proc.stdout+proc.stderr)
    if proc.returncode:print(proc.stdout+proc.stderr);raise SystemExit(proc.returncode)
    jar=BASE/'steam-bridge.jar';jar.parent.mkdir(exist_ok=True)
    with zipfile.ZipFile(jar,'w',zipfile.ZIP_DEFLATED) as z:
        def add(name,data):
            info=zipfile.ZipInfo(name,date_time=(1980,1,1,0,0,0));info.compress_type=zipfile.ZIP_DEFLATED;info.external_attr=0o644 << 16;z.writestr(info,data)
        add('META-INF/MANIFEST.MF','Manifest-Version: 1.0\nMain-Class: coop.steam.SteamBridgeMain\nClass-Path: lib/steamworks4j-1.10.0.jar\n\n')
        for p in sorted(classes.rglob('*.class')):
            if not p.name.endswith('Test.class') and 'Test$' not in p.name:add(p.relative_to(classes).as_posix(),p.read_bytes())
    result={'passed':True,'dependencySha256':PIN,'jarSha256':hashlib.sha256(jar.read_bytes()).hexdigest(),'nativeSteamAccepted':False,'platformNativeGameAccepted':False}
    if args.test:
        cp=str(classes)+__import__('os').pathsep+str(dep)
        for name in ['SteamTunnelTest','SteamBridgeContractTest']:
            if not (classes/'coop/steam'/f'{name}.class').exists():continue
            p=subprocess.run([args.java,'-cp',cp,'coop.steam.'+name],capture_output=True,text=True,timeout=60)
            (output/(name+'.log')).write_text(p.stdout+p.stderr)
            print(p.stdout+p.stderr,end='')
            result[name]={'passed':p.returncode==0,'exitCode':p.returncode}
            if p.returncode:result['passed']=False
    (output/'result.json').write_text(json.dumps(result,indent=2)+'\n')
    print(json.dumps(result));raise SystemExit(0 if result['passed'] else 1)

if __name__=='__main__':main()
