#!/usr/bin/env python3
"""Real Java-process startup checks, with a recording default-browser helper.

This verifies OS opener invocation and repeat-launch handling, not browser UI or
native gameplay. Session credentials are never copied to arguments or output.
"""
import argparse,hashlib,json,os,re,shutil,socket,subprocess,tempfile,time
from pathlib import Path
import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[2]/'scripts'))
from release_identity import load_release


def run(project, classes=None):
    expected_version=load_release(project).browser_version
    results=[]
    def case(name,fn):
        try:fn();results.append({'name':name,'passed':True})
        except Exception as e:results.append({'name':name,'passed':False,'errorType':type(e).__name__})
    with tempfile.TemporaryDirectory(prefix='coop-bootstrap-start-') as temp:
        root=Path(temp);home=root/'launcher';(home/'payload').mkdir(parents=True);(home/'web').mkdir()
        (home/'web/index.html').write_text('<!doctype html><html><head></head><body>Preview</body></html>')
        (root/'bin').mkdir();opener=root/'bin/xdg-open';opener.write_text('#!/bin/sh\nprintf "%s\\n" "$@" >> "$COOP_OPEN_LOG"\n');opener.chmod(0o755)
        env=os.environ.copy();env['PATH']=str(root/'bin')+os.pathsep+env['PATH'];env['COOP_OPEN_LOG']=str(root/'opened.txt')
        cp=os.pathsep.join(map(str,[classes or project/'browser-launcher/build/classes',project/'jars/coop-launcher.jar',project/'jars/coop.jar',project/'offline-deps/starsector-core/json.jar',project/'offline-deps/starsector-core/log4j-1.2.9.jar']))
        def command(state,port,launcher_home=home,user_home=None):
            command=['java','-Djava.awt.headless=true',f'-Dcoop.browser.home={launcher_home}',f'-Dcoop.browser.port={port}']
            if state is not None:command.append(f'-Dcoop.browser.state={state}')
            if user_home is not None:command.append(f'-Duser.home={user_home}')
            return command+['-cp',cp,'coop.launcher.BrowserBridge']
        processes=[]
        def launch(state,port,launcher_home=home,user_home=None):
            p=subprocess.Popen(command(state,port,launcher_home,user_home),env=env,cwd=project,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True);processes.append(p);return p
        def read_identity(path):
            try:return json.loads(path.read_text())
            except (OSError,json.JSONDecodeError):return None
        def wait_for(fn):
            until=time.monotonic()+15
            while time.monotonic()<until:
                value=fn()
                if value:return value
                time.sleep(.05)
            raise AssertionError('startup condition timed out')
        def stop(p):
            if p.poll() is None:p.terminate()
            p.wait(timeout=8)
        try:
            state=root/'state1';first=launch(state,0)
            identity=wait_for(lambda:read_identity(state/'instance.json'))
            endpoint=identity['origin']
            def opened_once():
                wait_for(lambda:(root/'opened.txt').exists() and endpoint in (root/'opened.txt').read_text())
                urls=(root/'opened.txt').read_text().splitlines()
                assert len(urls)==1 and re.fullmatch(r'http://127\.0\.0\.1:[0-9]+',urls[0])
                assert first.poll() is None
            case('initial launch automatically invokes default browser with clean local URL',opened_once)
            def repeat():
                second=launch(state,0);out,err=second.communicate(timeout=10)
                assert second.returncode==0 and first.poll() is None
                assert json.loads((state/'instance.json').read_text())['pid']==first.pid
                wait_for(lambda:(root/'opened.txt').read_text().splitlines().count(endpoint)==2)
                assert '已在运行' in out
            case('second launch reopens verified existing bridge instead of starting duplicate',repeat)
            def explicit_conflict():
                another_home=root/'other-explicit-package';shutil.copytree(home,another_home)
                opened=(root/'opened.txt').read_text()
                second=launch(state,0,another_home);out,err=second.communicate(timeout=10)
                assert second.returncode!=0 and '退出旧启动器' in err
                assert first.poll() is None and (root/'opened.txt').read_text()==opened
                assert json.loads((state/'instance.json').read_text())['pid']==first.pid
            case('explicit shared state refuses a different package with clear exit-old guidance',explicit_conflict)
            stop(first)
            case('normal shutdown removes stale instance marker',lambda:assert_true(not (state/'instance.json').exists()))
            def occupied_port():
                with socket.socket() as occupied:
                    occupied.bind(('127.0.0.1',0));occupied.listen();busy=occupied.getsockname()[1]
                    other_state=root/'state2';p=launch(other_state,busy)
                    identity=wait_for(lambda:read_identity(other_state/'instance.json'))
                    assert identity['origin']!=f'http://127.0.0.1:{busy}'
                    wait_for(lambda:identity['origin'] in (root/'opened.txt').read_text())
                    stop(p)
            case('unrelated occupied port selects a new loopback port without opening occupant',occupied_port)
            def isolated_packages():
                user_home=root/'user';homes=[root/'package-a',root/'package-b'];instances=[]
                for selected_home in homes:
                    shutil.copytree(home,selected_home)
                    digest=hashlib.sha256(str(selected_home.resolve()).encode()).hexdigest()[:24]
                    selected_state=user_home/'.starsector-coop-browser/instances'/digest
                    p=launch(None,0,selected_home,user_home)
                    identity=wait_for(lambda:read_identity(selected_state/'instance.json'))
                    assert identity['pid']==p.pid and identity['home']==str(selected_home.resolve())
                    assert identity['payload']==str((selected_home/'payload').resolve())
                    assert identity['bridgeVersion']==expected_version
                    instances.append((p,identity,selected_state))
                assert instances[0][1]['origin']!=instances[1][1]['origin']
                assert all(p.poll() is None for p,_,_ in instances)
                target=instances[1][1]['origin']
                wait_for(lambda:target in (root/'opened.txt').read_text())
                again=launch(None,0,homes[1],user_home);out,err=again.communicate(timeout=10)
                assert again.returncode==0 and '已在运行' in out
                wait_for(lambda:(root/'opened.txt').read_text().splitlines().count(target)==2)
                assert all(p.poll() is None for p,_,_ in instances)
                assert json.loads((instances[1][2]/'instance.json').read_text())['pid']==instances[1][0].pid
                for p,_,_ in instances:stop(p)
            case('different default package homes have isolated state and only reopen their own service',isolated_packages)
        finally:
            for p in processes:
                if p.poll() is None:stop(p)
    return {'suite':'browser-bootstrap-startup','kind':'real-debian-java-processes-with-recording-browser-helper','tests':len(results),'passed':sum(x['passed'] for x in results),'failed':sum(not x['passed'] for x in results),'results':results}


def assert_true(value):assert value
if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--project',type=Path,default=Path(__file__).resolve().parents[2]);parser.add_argument('--classes',type=Path);parser.add_argument('--output',type=Path);args=parser.parse_args()
    result=run(args.project.resolve(),args.classes.resolve() if args.classes else None);rendered=json.dumps(result,ensure_ascii=False,indent=2)
    if args.output:args.output.parent.mkdir(parents=True,exist_ok=True);args.output.write_text(rendered+'\n')
    print(rendered);raise SystemExit(bool(result['failed']))
