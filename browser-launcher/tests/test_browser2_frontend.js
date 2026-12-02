'use strict';
// Executes the unchanged production frontend in a small DOM/API harness.
// This verifies request flow and visible text, not browser layout/rendering.
const fs = require('fs');
const vm = require('vm');
const path = require('path');
const assert = require('assert/strict');
const root = path.resolve(__dirname, '..');
const html = fs.readFileSync(path.join(root, 'web/index.html'), 'utf8');
const source = fs.readFileSync(path.join(root, 'web/app.js'), 'utf8');
const ids = [...html.matchAll(/\bid="([^"]+)"/g)].map(m => m[1]);
const evidence = [];
const fixtureCoreVersion = JSON.parse(fs.readFileSync(path.join(root, '../mod_info.json'), 'utf8')).version;
const revision = JSON.parse(fs.readFileSync(path.join(root, '../release.json'), 'utf8')).browserRevision;
const fixtureBrowserVersion = revision === 'release' ? fixtureCoreVersion : fixtureCoreVersion + '-' + revision;

class Element {
  constructor(id = '') {
    this.id = id; this.value = ''; this.textContent = ''; this.hidden = false;
    this.disabled = false; this.checked = false; this.open = false;
    this.type = ''; this.dataset = {}; this.events = new Map(); this.children = [];
    this.selectedOptions = [{textContent:'默认'}];
    this.classList = {toggle(){}};
  }
  addEventListener(type, listener) { const list = this.events.get(type) || []; list.push(listener); this.events.set(type,list); }
  removeEventListener(type, listener) { this.events.set(type,(this.events.get(type) || []).filter(x => x !== listener)); }
  async emit(type) { for(const listener of [...this.events.get(type) || []]) await listener({target:this,preventDefault(){}}); }
  setAttribute() {} removeAttribute() {} focus() {} select() { this.selected=true; } scrollIntoView() {}
  append(...items) { this.children.push(...items); }
  replaceChildren(...items) { this.children = items; }
  add(item) { this.children.push(item); }
  remove() { this.removed = true; }
  showModal() { this.open = true; }
  close() { this.open = false; this.emit('close'); }
}

function createHarness(options = {}) {
  const elements = new Map(ids.map(id => [id,new Element(id)]));
  const optionElements = [...html.matchAll(/<(?:input|select)\b[^>]*\bdata-option="[^"]+"[^>]*>/g)].map(([tag]) => {
    const attr = name => tag.match(new RegExp('\\b'+name+'="([^"]*)"'))?.[1] || '';
    const element = elements.get(attr('id')) || new Element();
    element.type = attr('type'); element.value = attr('value');
    element.checked = /\bchecked\b/.test(tag); element.dataset.option = attr('data-option');
    return element;
  });
  elements.get('hostPort').value = elements.get('guestPort').value = '7777';
  elements.get('reconnectGrace').value = '60';
  elements.get('sectorSize').value = elements.get('guestSize').value = 'normal';
  elements.get('sectorAge').value = elements.get('guestAge').value = 'mixed';
  elements.get('pairPanel').hidden = true;
  const meta = new Element(); meta.content = options.initialMeta === false ? '' : 'private-test-page-nonce';
  const requests = []; const intervals = []; const links = []; const delivery=[]; let exports=0;
  let authenticated = !!options.existingSession;
  let installed = options.noGame !== true;
  let outage = false; let statusFailure=options.statusFailure; let configFailure=options.configFailure;
  const defaultStatus = () => ({preview:!installed,game:{installed,root:installed?'/isolated/game':'',version:'0.98a-RC8',edition:options.edition,running:false},mod:{version:fixtureCoreVersion,forks:true},room:{verified:false},system:{os:'Linux',arch:'amd64'},bridgeVersion:fixtureBrowserVersion});
  const response = (status, body) => ({ok:status>=200&&status<300,status,json:async()=>body,text:async()=>body,blob:async()=>({type:'application/zip',size:123,fixtureArchive:true})});
  const fetch = async (url, init = {}) => {
    const method = init.method || 'GET'; const body = init.body ? JSON.parse(init.body) : undefined;
    requests.push({url,method,body,csrf:!!init.headers?.['X-Coop-CSRF']}); delivery.push('fetch:'+url);
    if(outage) throw new TypeError('Failed to fetch');
    if(url === '/') return response(200,'<meta name="coop-local-pairing" content="private-test-new-page-nonce">');
    if(url === '/api/v1/session') {
      if(method==='GET') return authenticated ? response(200,{csrf:'private-test-csrf'}) : response(401,{error:'请连接'});
      assert.match(body.code,/^private-test-/); authenticated=true; return response(200,{csrf:'private-test-csrf'});
    }
    if(!authenticated) return response(401,{error:'请连接'});
    if(method === 'POST') assert.ok(init.headers['X-Coop-CSRF'],'business POST needs CSRF');
    if(url === '/api/v1/logs/export') {
      assert.equal(body.confirm,true); exports++;
      const filename='G-guest_20261111-104500-123_v'+fixtureCoreVersion+'_'+String(exports).padStart(12,'0')+'.zip';
      return response(200,{saved:true,filename,destination:options.desktop ? 'desktop' : undefined,localPath:'C:\\Users\\中文 用户\\reports\\'+filename,directory:'C:\\Users\\中文 用户\\reports',reportId:'opaque-'+exports,download:'/api/v1/download/opaque-'+exports,note:'未请求附加存档'});
    }
    if(url === '/api/v1/logs/export/reveal') { assert.match(body.reportId,/^opaque-/); assert.ok(!('path' in body)); return response(200,{requested:true}); }
    if(url.startsWith('/api/v1/download/')) { if(options.failDownload) throw new TypeError('download integration unavailable'); return response(200,{}); }
    if(url === '/api/v1/game/detect') {
      if(body.path && options.invalidDirectory) return response(409,{error:'选定目录缺少 starfarer.api.jar，请检查游戏文件。'});
      return response(200,{gameDetected:installed});
    }
    if(url === '/api/v1/bridge-identity') return response(200,{product:'starsector-coop-browser',bridgeVersion:fixtureBrowserVersion});
    if(url === '/api/v1/status') { if(statusFailure === 'http') return response(409,{error:'mods/enabled_mods.json：JSON 格式错误（at 27 [character 24 line 2]）；已保留原文件'}); if(statusFailure === 'partial') return response(200,{...defaultStatus(),statusComplete:false,message:'启动器状态/process.json：JSON 格式错误；已保留原文件',game:{...defaultStatus().game,statusKnown:false}}); return response(200,defaultStatus()); }
    if(url === '/api/v1/room/config' && configFailure) return response(409,{error:'saves/common/coop_options.json.data：JSON 格式错误；已保留原文件'});
    if(url === '/api/v1/room/config') return response(200,{role:'host',host:'192.0.2.3',port:7777,seed:'MN-123',campaigns:[],options:options.savedOptions});
    if(url === '/api/v1/room/parse') return response(200,{role:'guest',host:'192.0.2.3',port:7777,password:'',seed:'MN-300',sectorSize:'normal',starAge:'mixed',campaignId:'campaign-300',nexWorldgen:body.invite === 'nex-fixture'?'nex-profile-300':'',nexWorldgenIdentity:body.invite === 'nex-fixture'?'identity-300':''});
    if(url === '/api/v1/game/verify') return response(200,{ready:true,rows:[],summary:'安装检查通过'});
    throw new Error('Unexpected API route: '+method+' '+url);
  };
  const document = {
    hidden:false, body:new Element(),
    getElementById(id) { assert.ok(elements.has(id),'missing HTML ID '+id); return elements.get(id); },
    querySelector() { return meta.removed || !meta.content ? null : meta; },
    querySelectorAll(selector) { if(selector==='[data-option]') return optionElements; return selector==='dialog' ? [...elements.values()].filter(e=>e.id.endsWith('Dialog')) : []; },
    createElement(tag){const element=new Element();if(tag==='a') element.click=()=>links.push({href:element.href,download:element.download});return element;},createTextNode(text){return {textContent:text};},addEventListener(){}
  };
  class Socket { static CONNECTING=0; static OPEN=1; constructor(){this.readyState=0;} addEventListener(){} close(){this.readyState=3;} }
  class LocalURL extends URL { static createObjectURL(){delivery.push('blob-url');return 'blob:local-report-copy';} static revokeObjectURL(){} }
  const context = vm.createContext({document,fetch,console,TypeError,Error,AbortController,URL:LocalURL,URLSearchParams,Uint32Array,BigInt,
    location:{search:options.preview?'?preview=1':'',protocol:options.offline?'file:':'http:',host:options.offline?'':'127.0.0.1:7766'},
    navigator:{clipboard:{writeText:async()=>{if(options.clipboardDenied)throw new Error('clipboard denied');},readText:async()=>''}},crypto:require('crypto').webcrypto,
    WebSocket:Socket,Option:class extends Element{constructor(label,value){super();this.textContent=label;this.value=value;}},
    DOMParser:class{parseFromString(){return {querySelector(){return {content:'private-test-new-page-nonce'};}};}},
    setTimeout(){return 1;},clearTimeout(){},setInterval(callback){intervals.push(callback);return 1;},
    window:{addEventListener(){},open(){},isSecureContext:true,...(options.picker?{showSaveFilePicker:async opts=>{delivery.push('picker');return options.picker(opts);}}:{})}});
  vm.runInContext(source,context,{filename:'app.js'});
  return {elements,requests,meta,intervals,links,delivery,setOutage(value){outage=value;},expireSession(){authenticated=false;},setStatusFailure(value){statusFailure=value;},setConfigFailure(value){configFailure=value;}};
}
async function drain(){for(let i=0;i<60;i++)await Promise.resolve();}
async function run(name, body) {await body();evidence.push({name,passed:true});}

(async()=>{
  assert.equal(new Set(ids).size,ids.length,'duplicate HTML IDs');
  for(const [,id] of source.matchAll(/\$\('([^']+)'\)/g)) assert.ok(ids.includes(id),'missing literal HTML ID '+id);
  assert.ok(!ids.includes('startupScreen') && !ids.includes('pairCode'),'startup animation and manual pairing input removed');
  await run('file preview loads relative assets and never attempts a service or install',async()=>{
    const h=createHarness({offline:true});await drain();
    for(const callback of h.intervals) callback();await drain();
    await h.elements.get('launch').emit('click');await drain();
    assert.equal(h.requests.length,0,'offline preview makes no HTTP requests');
    assert.equal(h.elements.get('modeBadge').textContent,'预览模式');
    assert.match(h.elements.get('serviceState').textContent,/离线界面预览/);
    assert.ok(!/(?:src|href)="\/(?:app\.|assets\/)/.test(html),'static assets work under file URLs');
  });
  await run('automatic session, detection, root fill and saved config without player input',async()=>{
    const h=createHarness();await drain();
    assert.equal(h.requests.filter(r=>r.url==='/api/v1/session'&&r.method==='POST').length,1);
    const detectAt=h.requests.findIndex(r=>r.url==='/api/v1/game/detect');
    const configAt=h.requests.findIndex(r=>r.url==='/api/v1/room/config');
    assert.ok(detectAt>=0&&configAt>detectAt,'detect before configuration');
    assert.equal(h.elements.get('gamePath').value,'/isolated/game');
    assert.equal(h.elements.get('hostAddress').value,'192.0.2.3');
    assert.equal(h.elements.get('installSummary').textContent,'安装检查通过');
    assert.ok(h.meta.removed,'transient nonce removed from live DOM');
    assert.ok(h.elements.get('pairPanel').hidden);
  });
  await run('game version includes the verified Chinese edition when reported',async()=>{
    const labeled=createHarness({edition:'中文汉化黑体版 v2026.10.15'}); await drain();
    assert.equal(labeled.elements.get('gameVersion').textContent,'0.98a-RC8 · 中文汉化黑体版 v2026.10.15');
    const plain=createHarness(); await drain();
    assert.equal(plain.elements.get('gameVersion').textContent,'0.98a-RC8');
  });
  await run('Nex invitation payload and identity survive the real parse and save controls',async()=>{
    const h=createHarness();await drain();
    await h.elements.get('guestRole').emit('click');
    h.elements.get('guestInvite').value='nex-fixture';
    await h.elements.get('parseInvite').emit('click');await drain();
    assert.match(h.elements.get('guestInviteNote').textContent,/势力争霸/);
    let saving=h.elements.get('saveSettings').emit('click');await drain();
    await h.elements.get('confirmAccept').emit('click');await saving;await drain();
    let writes=h.requests.filter(r=>r.url==='/api/v1/room/config'&&r.method==='POST');
    assert.equal(writes.at(-1).body.nexWorldgen,'nex-profile-300');
    assert.equal(writes.at(-1).body.nexWorldgenIdentity,'identity-300');
    h.elements.get('guestInvite').value='legacy-fixture';
    await h.elements.get('parseInvite').emit('click');await drain();
    saving=h.elements.get('saveSettings').emit('click');await drain();
    await h.elements.get('confirmAccept').emit('click');await saving;await drain();
    writes=h.requests.filter(r=>r.url==='/api/v1/room/config'&&r.method==='POST');
    assert.equal(writes.at(-1).body.nexWorldgen,'');
    assert.equal(writes.at(-1).body.nexWorldgenIdentity,'');
  });
  await run('missing packet sample uses registry default while explicit full tracing remains selected',async()=>{
    for (const [saved, expected] of [[undefined,'10'],[{'coop.debug.wiretapSample':'1'},'1']]) {
      const h=createHarness({savedOptions:saved});await drain();
      assert.equal(h.elements.get('wiretapSample').value,expected);
      const saving=h.elements.get('saveSettings').emit('click');await drain();
      assert.ok(h.elements.get('confirmDialog').open);
      await h.elements.get('confirmAccept').emit('click');await saving;await drain();
      const write=h.requests.find(r=>r.url==='/api/v1/room/config'&&r.method==='POST');
      assert.equal(write.body.options['coop.debug.wiretapSample'],expected);
    }
  });
  await run('refresh reuses existing session without another pairing POST',async()=>{
    const h=createHarness({existingSession:true});await drain();
    assert.equal(h.requests.filter(r=>r.url==='/api/v1/session'&&r.method==='POST').length,0);
    assert.equal(h.elements.get('gamePath').value,'/isolated/game');
  });
  await run('no game remains honest preview and does not read nonexistent game config',async()=>{
    const h=createHarness({noGame:true});await drain();
    assert.equal(h.elements.get('modeBadge').textContent,'无游戏预览');
    assert.ok(!h.requests.some(r=>r.url==='/api/v1/room/config'));
    assert.ok(!h.requests.some(r=>/\/game\/(install|repair|launch)$/.test(r.url)));
  });
  await run('explicit preview blocks detect, install, repair, rollback and launch',async()=>{
    const h=createHarness({preview:true});await drain();
    for(const id of ['detect','install','repair','rollback','launch'])await h.elements.get(id).emit('click');
    await drain();
    const businessWrites=h.requests.filter(r=>r.method==='POST'&&r.url!=='/api/v1/session');
    assert.deepEqual(businessWrites,[]);
    assert.match(h.elements.get('toast').textContent,/尚未执行/);
  });
  await run('expired session after service restart obtains a fresh page nonce and reconnects',async()=>{
    const h=createHarness({existingSession:true});await drain();h.expireSession();
    h.intervals[0]();await drain();h.intervals[0]();await drain();
    assert.ok(h.requests.some(r=>r.url==='/'),'new index fetched for nonce');
    assert.equal(h.requests.filter(r=>r.url==='/api/v1/session'&&r.method==='POST').length,1);
    assert.equal(h.elements.get('modeBadge').textContent,'本机已连接');
  });
  await run('invalid selected directory retains exact business error for player',async()=>{
    const h=createHarness({invalidDirectory:true});await drain();h.elements.get('gamePath').value='/wrong/game';
    await h.elements.get('detect').emit('click');await drain();
    assert.equal(h.elements.get('toast').textContent,'选定目录缺少 starfarer.api.jar，请检查游戏文件。');
  });
  await run('transport outage gives actionable Chinese error instead of Failed to fetch',async()=>{
    const h=createHarness();await drain();h.setOutage(true);
    await h.elements.get('verify').emit('click');await drain();
    assert.match(h.elements.get('toast').textContent,/重新点击对应系统的模块启动文件/);
    assert.ok(!h.elements.get('toast').textContent.includes('Failed to fetch'));
  });
  async function exportReport(h) {
    const running=h.elements.get('exportLogs').emit('click');await drain();
    await h.elements.get('confirmAccept').emit('click');await running;await drain();
  }
  await run('report exports save locally with role/version name and never navigate an HTTP download',async()=>{
    const h=createHarness();await drain();await exportReport(h);
    assert.ok(!h.elements.get('exportResult').hidden);
    assert.match(h.elements.get('exportPath').value,/中文 用户/);
    assert.match(h.elements.get('exportSummary').textContent,new RegExp('G-guest_.*_v'+fixtureCoreVersion.replace(/\./g,'\\.')+'_'));
    assert.match(h.elements.get('toast').textContent,/已保存到本机/);
    assert.ok(!h.requests.some(r=>r.url.startsWith('/api/v1/download/')),'primary export does not request a browser download');
    assert.equal(h.links.length,0,'primary export never navigates an HTTP anchor');
    await h.elements.get('revealExport').emit('click');await drain();
    assert.ok(h.requests.some(r=>r.url==='/api/v1/logs/export/reveal'&&r.body.confirm&&r.body.reportId==='opaque-1'));
  });
  await run('desktop export reports direct saved destination without HTTP download',async()=>{
    const h=createHarness({desktop:true});await drain();await exportReport(h);
    assert.match(h.elements.get('exportSummary').textContent,/已保存到桌面/);
    assert.equal(h.elements.get('revealExport').textContent,'打开桌面');
    assert.match(h.elements.get('toast').textContent,/已直接保存到桌面/);
    assert.ok(!h.requests.some(r=>r.url.startsWith('/api/v1/download/')));assert.equal(h.links.length,0);
  });
  await run('more than ten exports remain visibly saved and clipboard denial leaves selectable local path',async()=>{
    const h=createHarness({clipboardDenied:true});await drain();
    for(let i=0;i<12;i++)await exportReport(h);
    assert.match(h.elements.get('exportPath').value,/000000000012\.zip$/);
    assert.match(h.elements.get('exportSummary').textContent,/已保存到本机/);
    await h.elements.get('copyExportPath').emit('click');await drain();
    assert.ok(h.elements.get('exportPath').selected);assert.match(h.elements.get('toast').textContent,/手动复制/);
    assert.equal(h.links.length,0);
  });
  await run('optional picker is opened on its own gesture before fetching and writes the selected copy',async()=>{
    let selected='',written=false,closed=false;
    const h=createHarness({picker:async opts=>{selected=opts.suggestedName;return {createWritable:async()=>({write:async blob=>{written=blob.fixtureArchive;},close:async()=>{closed=true;},abort:async()=>{}})};}});
    await drain();await exportReport(h);await h.elements.get('saveExportCopy').emit('click');await drain();
    assert.match(selected,/^G-guest_/);assert.ok(written&&closed);
    assert.ok(h.delivery.indexOf('picker')<h.delivery.findIndex(x=>x.startsWith('fetch:/api/v1/download/')));
    assert.equal(h.links.length,0);assert.match(h.elements.get('exportSummary').textContent,/已保存到本机/);
  });
  await run('optional browser fallback uses a Blob URL with report filename rather than an HTTP download navigation',async()=>{
    const h=createHarness();await drain();await exportReport(h);await h.elements.get('saveExportCopy').emit('click');await drain();
    assert.equal(h.links.length,1);assert.ok(h.links[0].href.startsWith('blob:'));
    assert.match(h.links[0].download,/^G-guest_/);assert.ok(!h.links.some(x=>x.href.startsWith('/api/')));
    assert.match(h.elements.get('exportSummary').textContent,/已保存到本机/);
  });
  await run('picker cancellation and failed optional transfer keep the saved local report available',async()=>{
    const cancelled=createHarness({picker:async()=>{const error=new Error('cancelled');error.name='AbortError';throw error;}});
    await drain();await exportReport(cancelled);await cancelled.elements.get('saveExportCopy').emit('click');await drain();
    assert.match(cancelled.elements.get('toast').textContent,/取消另存/);
    assert.ok(!cancelled.requests.some(r=>r.url.startsWith('/api/v1/download/')));
    assert.match(cancelled.elements.get('exportSummary').textContent,/已保存到本机/);
    const failed=createHarness({failDownload:true});await drain();await exportReport(failed);
    const original=failed.elements.get('exportPath').value;await failed.elements.get('saveExportCopy').emit('click');await drain();
    assert.match(failed.elements.get('toast').textContent,/原报告仍已保存在本机/);
    assert.equal(failed.elements.get('exportPath').value,original);assert.ok(!failed.elements.get('exportResult').hidden);
  });
  await run('HTTP config failure preserves session and runtime identity, blocks launch, and recovers',async()=>{
    const h=createHarness({statusFailure:'http'}); await drain();
    assert.equal(h.elements.get('launcherVersion').textContent,fixtureBrowserVersion);
    assert.match(h.elements.get('serviceState').textContent,/已连接.*读取失败.*enabled_mods/);
    assert.match(h.elements.get('modeBadge').textContent,/读取异常/);
    assert.equal(h.elements.get('launch').disabled,true);
    const pairs=h.requests.filter(r=>r.url==='/api/v1/session'&&r.method==='POST').length;
    for(const callback of h.intervals) callback(); await drain();
    assert.equal(h.requests.filter(r=>r.url==='/api/v1/session'&&r.method==='POST').length,pairs);
    h.setStatusFailure(null); for(const callback of h.intervals) callback(); await drain();
    assert.match(h.elements.get('serviceState').textContent,/运行中/);
    assert.equal(h.elements.get('launch').disabled,false);
  });
  await run('partial status marks process unknown and keeps diagnostic export available',async()=>{
    const h=createHarness({statusFailure:'partial',desktop:true}); await drain();
    assert.match(h.elements.get('serviceState').textContent,/process.json/);
    assert.equal(h.elements.get('processState').textContent,'状态未核实');
    assert.equal(h.elements.get('launch').disabled,true);
    const exporting=h.elements.get('exportLogs').emit('click'); await drain();
    await h.elements.get('confirmAccept').emit('click'); await exporting; await drain();
    assert.match(h.elements.get('exportSummary').textContent,/已保存到桌面/);
    assert.ok(h.requests.some(r=>r.url==='/api/v1/logs/export' && r.csrf));
  });
  await run('room config parse failure remains visible across polling and retries after file repair',async()=>{
    const h=createHarness({configFailure:true}); await drain();
    assert.match(h.elements.get('serviceState').textContent,/coop_options.json.data/);
    assert.match(h.elements.get('modeBadge').textContent,/读取异常/);
    assert.equal(h.elements.get('launch').disabled,true);
    for(const callback of h.intervals) callback(); await drain();
    assert.match(h.elements.get('serviceState').textContent,/coop_options.json.data/);
    assert.equal(h.requests.filter(r=>r.url==='/api/v1/session'&&r.method==='POST').length,1);
    h.setConfigFailure(false); for(const callback of h.intervals) callback(); await drain();
    assert.match(h.elements.get('serviceState').textContent,/运行中/);
    assert.equal(h.elements.get('launch').disabled,false);
  });
  await run('transport outage uses unavailable badge and preserves actual runtime version',async()=>{
    const h=createHarness(); await drain(); h.setOutage(true);
    for(const callback of h.intervals) callback(); await drain();
    assert.match(h.elements.get('serviceState').textContent,/暂不可达/);
    assert.equal(h.elements.get('modeBadge').textContent,'服务暂不可达');
    assert.equal(h.elements.get('launcherVersion').textContent,fixtureBrowserVersion);
    assert.equal(h.elements.get('launch').disabled,true);
    h.setOutage(false); for(const callback of h.intervals) callback(); await drain();
    assert.equal(h.elements.get('modeBadge').textContent,'本机已连接');
  });
  const report={kind:'production JavaScript in mocked DOM/API harness; no browser rendering or game verification',passed:true,scenarios:evidence.length,evidence};
  const dest=path.join(root,'reports/browser2/frontend-behavior.json');fs.mkdirSync(path.dirname(dest),{recursive:true});fs.writeFileSync(dest,JSON.stringify(report,null,2)+'\n');
  console.log(JSON.stringify(report,null,2));
})().catch(e=>{console.error(e.stack);process.exitCode=1;});
