'use strict';
// Exercise the production optional Sakura UI in a bounded DOM/API fixture.
// These are request/lifecycle tests, not public tunnel or browser rendering acceptance.
const fs=require('fs'),path=require('path'),vm=require('vm'),assert=require('assert/strict');
const root=path.resolve(__dirname,'..');
const html=fs.readFileSync(path.join(root,'web/index.html'),'utf8');
const app=fs.readFileSync(path.join(root,'web/app.js'),'utf8');
const ids=[...html.matchAll(/\bid="([^"]+)"/g)].map(x=>x[1]);
class Element {
  constructor(id=''){Object.assign(this,{id,value:'',textContent:'',hidden:false,disabled:false,checked:false,open:false,type:'',dataset:{},events:new Map(),children:[],selectedOptions:[{textContent:'默认'}],classList:{toggle(){}}});}
  addEventListener(type,fn){const items=this.events.get(type)||[];items.push(fn);this.events.set(type,items);}
  removeEventListener(type,fn){this.events.set(type,(this.events.get(type)||[]).filter(x=>x!==fn));}
  async emit(type){for(const fn of [...this.events.get(type)||[]])await fn({target:this,preventDefault(){}});}
  append(...items){this.children.push(...items);} replaceChildren(...items){this.children=items;} add(x){this.children.push(x);}
  setAttribute(){} removeAttribute(){} scrollIntoView(){} focus(){} select(){} remove(){this.removed=true;}
  showModal(){this.open=true;} close(){this.open=false;this.emit('close');}
}
function harness(options={}){
  const elements=new Map(ids.map(id=>[id,new Element(id)])), requests=[];
  for(const id of ['hostPort','guestPort'])elements.get(id).value='7777';
  for(const id of ['sectorSize','guestSize'])elements.get(id).value='normal';
  for(const id of ['sectorAge','guestAge'])elements.get(id).value='mixed';
  elements.get('reconnectGrace').value='60';
  const meta=new Element();meta.content='fixture-pair';
  let lastSakura={publicHost:'relay.example.net',publicPort:45678,localPort:7777,tcpTunnel:'12',udpTunnel:'13',tokenPresent:false,clientPresent:false,version:'fixture'}, loggedIn=false, failProbe=options.failProbe, lastSteam={peer:'',allowed:'76561198000000002',roomKey:'a'.repeat(64),steamId:'',running:false};
  const reply=(status,value)=>({ok:status<400,status,json:async()=>value,text:async()=>value});
  const fetch=async(url,init={})=>{
    const method=init.method||'GET',body=init.body?JSON.parse(init.body):null;
    requests.push({url,method,body});
    if(url==='/api/v1/session'){if(method==='POST'){loggedIn=true;return reply(200,{csrf:'fixture-csrf'});}return loggedIn?reply(200,{csrf:'fixture-csrf'}):reply(401,{error:'连接本机服务'});}
    assert.ok(loggedIn,'session required');
    if(method==='POST')assert.equal(init.headers['X-Coop-CSRF'],'fixture-csrf','native operations retain CSRF');
    if(url==='/api/v1/bridge-identity')return reply(200,{bridgeVersion:'fixture'});
    if(url==='/api/v1/game/detect')return reply(200,{});
    if(url==='/api/v1/status')return reply(200,{preview:false,statusComplete:true,game:{installed:true,root:'/game',running:false,statusKnown:true},mod:{},room:{verified:false,message:'由游戏确认'},system:{}});
    if(url==='/api/v1/game/verify')return reply(200,{ready:true,rows:[]});
    if(url==='/api/v1/room/config')return reply(200,{role:'host',host:'192.0.2.5',port:7777,seed:'MN-123',campaigns:[],options:{},connectionMode:'direct'});
    if(url==='/api/v1/sakura/config'){if(method==='POST'){assert.equal(body.confirm,true);assert.equal(typeof body.token,'string');lastSakura={...lastSakura,...body,tokenPresent:!!body.token};delete lastSakura.token;}return reply(200,lastSakura);}
    if(url==='/api/v1/sakura/install')return reply(200,{...lastSakura,clientPresent:true,message:'SHA256校验完成'});
    if(url==='/api/v1/sakura/start')return options.failStart?reply(409,{error:'TCP / UDP 隧道未匹配'}):reply(200,{...lastSakura,running:true,message:'进程已启动，不代表隧道在线或已加入游戏'});
    if(url==='/api/v1/sakura/stop')return reply(200,{...lastSakura,running:false,message:'客户端已停止'});
    if(url==='/api/v1/sakura/logs')return reply(200,{text:'Token=[已隐藏]'});
    if(url==='/api/v1/sakura/invite')return reply(200,{invite:'coopsakura://fixture',worldCode:'fixture-world'});
    if(url==='/api/v1/sakura/parse')return reply(200,{connectionMode:'sakura',host:'relay.example.net',port:45678,seed:'MN-456',campaignId:'campaign-fixture'});
    if(url==='/api/v1/steam/config'){if(method==='POST'){assert.equal(body.confirm,true);lastSteam={...lastSteam,...body};}return reply(200,lastSteam);}
    if(url==='/api/v1/steam/probe'){assert.equal(body.confirm,true);return failProbe?reply(409,{error:'请先启动并登录 Steam。'}):reply(200,{ready:true,steamId:'76561198000000001',message:'Steam 初始化完成。'});}
    if(url==='/api/v1/steam/prepare'){assert.equal(body.confirm,true);return reply(200,{ready:true,running:true,steamId:'76561198000000001',message:'Steam 桥接已准备。'});}
    if(url==='/api/v1/game/launch')return reply(200,{message:'fixture native launch'});
    if(url==='/api/v1/steam/invite')return reply(200,{invite:'coopsteam://fixture',worldCode:'fixture-world'});
    if(url==='/api/v1/steam/parse')return reply(200,{role:'guest',host:'76561198000000001',port:7777,seed:'MN-456',password:'fixture-pass',sectorSize:'normal',starAge:'mixed',campaignId:'fixture-campaign',worldCode:'fixture-world',connectionMode:'steam',steam:{peer:'76561198000000001',allowed:'',roomKey:'b'.repeat(64)}});
    if(url==='/api/v1/room/parse')return reply(200,{host:'192.0.2.8',port:7777,seed:'MN-789'});
    throw new Error('Unexpected fixture API '+url);
  };
  const document={hidden:false,body:new Element(),getElementById(id){assert.ok(elements.has(id));return elements.get(id);},querySelector(){return meta.removed?null:meta;},querySelectorAll(selector){if(selector==='dialog')return [...elements.values()].filter(x=>x.id.endsWith('Dialog'));return [];},createElement(){return new Element();},createTextNode(text){return {textContent:text};},addEventListener(){}};
  class Socket{static CONNECTING=0;static OPEN=1;constructor(){this.readyState=0;}addEventListener(){}close(){}}
  const ctx=vm.createContext({document,fetch,console,AbortController,URL,URLSearchParams,Uint32Array,BigInt,TypeError,Error,crypto:require('crypto').webcrypto,location:{protocol:options.offline?'file:':'http:',search:'',host:'127.0.0.1:7766'},navigator:{clipboard:{writeText:async()=>{},readText:async()=>''}},WebSocket:Socket,Option:class extends Element{constructor(text,value){super();this.value=value;this.textContent=text;}},DOMParser:class{},setTimeout(){return 1;},clearTimeout(){},setInterval(){},window:{addEventListener(){}}});
  vm.runInContext(app,ctx,{filename:'production-app.js'});
  return {elements,requests};
}
async function drain(){for(let i=0;i<100;i++)await Promise.resolve();}

const evidence=[];
async function run(name,body){await body();evidence.push({name,passed:true});}
async function select(h){h.elements.get('connectionMode').value='sakura';await h.elements.get('connectionMode').emit('change');await drain();}
(async()=>{
  await run('direct default never downloads or initializes Sakura',async()=>{const h=harness();await drain();assert.equal(h.elements.get('sakuraPanel').hidden,true);assert.ok(!h.requests.some(r=>r.url.includes('/sakura/')));});
  await run('selecting Sakura reads only nonsecret configuration without starting client',async()=>{const h=harness();await drain();await select(h);assert.equal(h.elements.get('sakuraPanel').hidden,false);assert.equal(h.elements.get('sakuraPublicPort').value,45678);assert.equal(h.elements.get('hostPort').value,7777);assert.ok(!h.requests.some(r=>r.url==='/api/v1/sakura/start'));});
  await run('offline preview blocks all native Sakura operations',async()=>{const h=harness({offline:true});await drain();await select(h);for(const id of ['sakuraInstall','sakuraStart','sakuraStop','sakuraRefresh','sakuraLogs'])await h.elements.get(id).emit('click');assert.equal(h.requests.length,0);assert.match(h.elements.get('toast').textContent,/尚未执行/);});
  await run('host starts only after saving token and separate local room port',async()=>{const h=harness();await drain();await select(h);h.elements.get('sakuraToken').value='opaque-secret';await h.elements.get('sakuraStart').emit('click');await drain();const posts=h.requests.filter(r=>r.method==='POST');assert.deepEqual(posts.slice(-3).map(r=>r.url),['/api/v1/sakura/config','/api/v1/room/config','/api/v1/sakura/start']);assert.equal(posts.at(-2).body.port,7777);assert.equal(posts.at(-2).body.portMapping,'off');assert.equal(posts.at(-3).body.publicPort,45678);assert.equal(h.elements.get('sakuraToken').value,'');assert.match(h.elements.get('sakuraStatus').textContent,/不代表隧道在线或已加入游戏/);});
  await run('install is explicit and does not start process or game',async()=>{const h=harness();await drain();await select(h);await h.elements.get('sakuraInstall').emit('click');assert.ok(h.requests.some(r=>r.url==='/api/v1/sakura/install'));assert.ok(!h.requests.some(r=>r.url==='/api/v1/sakura/start'||r.url==='/api/v1/game/launch'));});
  await run('failed pair check remains visible without native game launch',async()=>{const h=harness({failStart:true});await drain();await select(h);await h.elements.get('sakuraStart').emit('click');assert.match(h.elements.get('toast').textContent,/隧道未匹配/);assert.ok(!h.requests.some(r=>r.url==='/api/v1/game/launch'));});
  await run('Sakura invite parse selects mode and public endpoint without saving or host setup',async()=>{const h=harness();await drain();await h.elements.get('guestRole').emit('click');h.elements.get('guestInvite').value='coopsakura://fixture';await h.elements.get('parseInvite').emit('click');assert.equal(h.elements.get('connectionMode').value,'sakura');assert.equal(h.elements.get('guestHost').value,'relay.example.net');assert.equal(h.elements.get('guestPort').value,45678);assert.equal(h.elements.get('sakuraHostFields').hidden,true);assert.equal(h.elements.get('sakuraGuestNote').hidden,false);assert.ok(!h.requests.some(r=>r.url==='/api/v1/sakura/start'||r.url==='/api/v1/sakura/config'&&r.method==='POST'));});
  await run('native launch preserves confirmation and host config ordering',async()=>{const h=harness();await drain();await select(h);const launching=h.elements.get('launch').emit('click');await drain();assert.equal(h.elements.get('confirmDialog').open,true);assert.ok(!h.requests.some(r=>r.url==='/api/v1/game/launch'));await h.elements.get('confirmAccept').emit('click');await launching;assert.deepEqual(h.requests.filter(r=>r.method==='POST').slice(-3).map(r=>r.url),['/api/v1/sakura/config','/api/v1/room/config','/api/v1/game/launch']);});
  await run('guest launch needs no client or token',async()=>{const h=harness();await drain();await h.elements.get('guestRole').emit('click');h.elements.get('guestInvite').value='coopsakura://fixture';await h.elements.get('parseInvite').emit('click');const launching=h.elements.get('launch').emit('click');await drain();await h.elements.get('confirmAccept').emit('click');await launching;const posts=h.requests.filter(r=>r.method==='POST');assert.deepEqual(posts.slice(-2).map(r=>r.url),['/api/v1/room/config','/api/v1/game/launch']);assert.equal(posts.at(-2).body.host,'relay.example.net');assert.equal(posts.at(-2).body.port,45678);assert.ok(!posts.some(r=>r.url==='/api/v1/sakura/config'||r.url==='/api/v1/sakura/start'));});
  await run('Sakura invitation uses provider route and never includes token in invitation request',async()=>{const h=harness();await drain();await select(h);h.elements.get('sakuraToken').value='opaque-secret';await h.elements.get('buildInvite').emit('click');assert.match(h.elements.get('invitePreview').value,/^coopsakura:/);const invite=h.requests.find(r=>r.url==='/api/v1/sakura/invite');assert.ok(!JSON.stringify(invite.body).includes('opaque-secret'));});
  await run('owned stop and redacted logs are separate actions',async()=>{const h=harness();await drain();await select(h);await h.elements.get('sakuraStop').emit('click');assert.match(h.elements.get('sakuraStatus').textContent,/已停止/);await h.elements.get('sakuraLogs').emit('click');assert.equal(h.elements.get('connectionDetails').textContent,'Token=[已隐藏]');assert.equal(h.elements.get('connectionDialog').open,true);});
  const result={kind:'production Sakura UI in mocked DOM/API; no real account or tunnel acceptance',passed:true,scenarios:evidence.length,evidence};const dest=path.join(root,'reports/sakura/frontend-behavior.json');fs.mkdirSync(path.dirname(dest),{recursive:true});fs.writeFileSync(dest,JSON.stringify(result,null,2)+'\n');console.log(JSON.stringify(result,null,2));
})().catch(error=>{console.error(error.stack);process.exitCode=1;});
