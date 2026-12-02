'use strict';
// Executes the unchanged production frontend in a small DOM/API harness.
// This verifies request flow and visible text, not browser layout/rendering.
const fs = require('fs');
const vm = require('vm');
const path = require('path');
const assert = require('assert/strict');
const root = process.env.COOP_BROWSER_ROOT ? path.resolve(process.env.COOP_BROWSER_ROOT) : path.resolve(__dirname, '..');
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
  let world = {ready:false,message:'等待房主配置'}, worldFailure=false, held=null;
  let savedConfig={role:'host',host:'192.0.2.3',port:7777,seed:'MN-123',campaigns:[]};
  let authenticated = !!options.existingSession;
  let installed = options.noGame !== true;
  let outage = false; let statusFailure=options.statusFailure; let configFailure=options.configFailure;
  const defaultStatus = () => ({preview:!installed,game:{installed,root:installed?'/isolated/game':'',version:'0.98a-RC8',running:false},mod:{version:fixtureCoreVersion,forks:true},room:{verified:false},system:{os:'Linux',arch:'amd64'},bridgeVersion:fixtureBrowserVersion});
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
    if(url === '/api/v1/room/world-fetch') {
      if(held) { const pending=held; held=null; return pending; }
      if(worldFailure) return response(409,{error:'房主连接暂时不可用'});
      return response(200,world);
    }
    if(url === '/api/v1/room/world-confirm') {
      if(!world.ready || body.revision!==world.revision) return response(409,{error:'房主配置已改变'});
      return response(200,{...world,worldSetupRevision:world.revision,worldReadyConfirmed:true});
    }
    if(url === '/api/v1/room/world-cancel') { savedConfig.worldTicket='';return response(200,savedConfig); }
    if(url === '/api/v1/game/launch') return response(200,{message:'fixture launch accepted'});
    if(url === '/api/v1/room/config') { if(method==='POST') savedConfig={...savedConfig,...body};return response(200,savedConfig); }

    if(url === '/api/v1/room/parse') return response(200,{role:'guest',host:'192.0.2.3',port:7777,password:'',seed:'MN-300',sectorSize:'normal',starAge:'mixed',campaignId:'campaign-300',nexWorldgen:body.invite === 'nex-fixture'?'nex-profile-300':'',nexWorldgenIdentity:body.invite === 'nex-fixture'?'identity-300':'',worldTicket:body.invite.startsWith('ticket-') ? body.invite : ''});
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
  const context = vm.createContext({document,fetch,console,TypeError,Error,AbortController,atob:value=>Buffer.from(value,'base64').toString('binary'),URL:LocalURL,URLSearchParams,Uint32Array,BigInt,
    location:{search:options.preview?'?preview=1':'',protocol:options.offline?'file:':'http:',host:options.offline?'':'127.0.0.1:7766'},
    navigator:{clipboard:{writeText:async()=>{if(options.clipboardDenied)throw new Error('clipboard denied');},readText:async()=>''}},crypto:require('crypto').webcrypto,
    WebSocket:Socket,Option:class extends Element{constructor(label,value){super();this.textContent=label;this.value=value;}},
    DOMParser:class{parseFromString(){return {querySelector(){return {content:'private-test-new-page-nonce'};}};}},
    setTimeout(){return 1;},clearTimeout(){},setInterval(callback){intervals.push(callback);return 1;},
    window:{addEventListener(){},open(){},isSecureContext:true,...(options.picker?{showSaveFilePicker:async opts=>{delivery.push('picker');return options.picker(opts);}}:{})}});
  vm.runInContext(source,context,{filename:'app.js'});
  return {elements,requests,meta,intervals,links,delivery,setWorld(value){world=value;},setWorldFailure(value){worldFailure=value;},holdWorld(){let resolve;held=new Promise(r=>resolve=r);return value=>resolve(response(200,value));},setOutage(value){outage=value;},expireSession(){authenticated=false;},setStatusFailure(value){statusFailure=value;},setConfigFailure(value){configFailure=value;}};
}
async function drain(){for(let i=0;i<60;i++)await Promise.resolve();}
async function run(name, body) {await body();evidence.push({name,passed:true});}


const offer = revision => ({ready:true,revision,seed:'MN-302',sectorSize:'small',starAge:'old',campaignId:'campaign-302',nexWorldgen:'',nexWorldgenIdentity:''});
async function parse(h,invite='ticket-first') {await h.elements.get('guestRole').emit('click');h.elements.get('guestInvite').value=invite;await h.elements.get('parseInvite').emit('click');await drain();}
async function tick(h) {for(const callback of h.intervals)callback();await drain();}
async function confirmWorld(h) {const work=h.elements.get('worldConfirm').emit('click');await drain();assert.equal(h.elements.get('confirmDialog').open,true);await h.elements.get('confirmAccept').emit('click');await work;await drain();}
(async()=>{
  assert.equal(new Set(ids).size,ids.length);
  await run('ticket parse enters persisted waiting without starting the game',async()=>{
    const h=createHarness();await drain();await parse(h);
    assert.equal(h.elements.get('worldWaiting').hidden,false);
    assert.equal(h.elements.get('launch').disabled,true);
    assert.ok(h.requests.some(r=>r.url==='/api/v1/room/config'&&r.method==='POST'&&r.body.worldTicket==='ticket-first'));
    assert.ok(h.requests.some(r=>r.url==='/api/v1/room/world-fetch'));
    assert.ok(!h.requests.some(r=>r.url==='/api/v1/game/launch'));
  });
  await run('ready offer fills real shared fields and still requires manual confirmation',async()=>{
    const h=createHarness();await drain();await parse(h);h.setWorld(offer('revision-1'));await tick(h);
    assert.equal(h.elements.get('guestSeed').value,'MN-302');assert.equal(h.elements.get('guestSize').value,'small');assert.equal(h.elements.get('guestAge').value,'old');
    assert.equal(h.elements.get('launch').disabled,true);assert.equal(h.elements.get('worldConfirm').disabled,false);
    await confirmWorld(h);assert.equal(h.elements.get('launch').disabled,false);
    assert.ok(h.requests.some(r=>r.url==='/api/v1/room/world-confirm'&&r.body.revision==='revision-1'));
    assert.ok(!h.requests.some(r=>r.url==='/api/v1/game/launch'));
  });
  await run('new revision revokes earlier confirmation',async()=>{
    const h=createHarness();await drain();h.setWorld(offer('revision-1'));await parse(h);await confirmWorld(h);
    h.setWorld({...offer('revision-2'),seed:'MN-303'});await tick(h);
    assert.equal(h.elements.get('launch').disabled,true);assert.equal(h.elements.get('guestSeed').value,'MN-303');assert.equal(h.elements.get('worldConfirm').disabled,false);
  });
  await run('failed query cannot retain a usable confirmed snapshot',async()=>{
    const h=createHarness();await drain();h.setWorld(offer('revision-1'));await parse(h);await confirmWorld(h);
    h.setWorldFailure(true);await tick(h);assert.equal(h.elements.get('launch').disabled,true);assert.equal(h.elements.get('worldConfirm').disabled,true);
    h.setWorldFailure(false);await tick(h);assert.equal(h.elements.get('launch').disabled,true);assert.equal(h.elements.get('worldConfirm').disabled,false);
  });
  await run('manual connection or world edits require a fresh invitation parse',async()=>{
    const h=createHarness();await drain();h.setWorld(offer('revision-1'));await parse(h);await confirmWorld(h);
    h.elements.get('guestSeed').value='MN-else';await h.elements.get('guestSeed').emit('input');
    const before=h.requests.filter(r=>r.url==='/api/v1/room/world-fetch').length;await tick(h);
    assert.equal(h.elements.get('launch').disabled,true);assert.equal(h.elements.get('worldConfirm').disabled,true);assert.match(h.elements.get('worldWaitStatus').textContent,/重新解析/);
    assert.equal(h.requests.filter(r=>r.url==='/api/v1/room/world-fetch').length,before);
  });
  await run('one query in flight and cancellation discards its late response',async()=>{
    const h=createHarness();await drain();await parse(h);const release=h.holdWorld();
    await tick(h);const before=h.requests.filter(r=>r.url==='/api/v1/room/world-fetch').length;await tick(h);
    assert.equal(h.requests.filter(r=>r.url==='/api/v1/room/world-fetch').length,before);
    await h.elements.get('worldCancel').emit('click');await drain();release(offer('late-old'));await drain();
    assert.equal(h.elements.get('worldWaiting').hidden,true);assert.notEqual(h.elements.get('guestSeed').value,'MN-302');
    assert.ok(h.requests.some(r=>r.url==='/api/v1/room/world-cancel'));assert.ok(!h.requests.some(r=>r.url==='/api/v1/game/launch'));
  });
  await run('static legacy invite parsing retains its read-only flow',async()=>{
    const h=createHarness();await drain();await parse(h,'legacy-fixture');
    assert.equal(h.elements.get('worldWaiting').hidden,true);
    assert.ok(!h.requests.some(r=>r.url.startsWith('/api/v1/room/world-')));
    assert.ok(!h.requests.some(r=>r.url==='/api/v1/room/config'&&r.method==='POST'));
  });
  const result={passed:true,scope:'Production frontend executed in finite DOM/API models, not browser rendering or real network/game',scenarios:evidence.length,evidence};
  if(process.env.COOP_FRONTEND_EVIDENCE)fs.writeFileSync(process.env.COOP_FRONTEND_EVIDENCE,JSON.stringify(result,null,2)+'\n');
  console.log(JSON.stringify(result,null,2));
})().catch(error=>{console.error(error.stack);process.exitCode=1;});
