'use strict';
// Exercise the production optional Steam UI in a bounded DOM/API fixture.
// These are request/lifecycle tests, not Steam network or browser rendering acceptance.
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
  let loggedIn=false, failProbe=options.failProbe, lastSteam={peer:'',allowed:'76561198000000002',roomKey:'a'.repeat(64),steamId:'',running:false};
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
(async()=>{
  await run('direct UI default does not initialize Steam or read Steam settings',async()=>{
    const h=harness();await drain();assert.equal(h.elements.get('connectionMode').value,'direct');assert.equal(h.elements.get('steamPanel').hidden,true);assert.ok(!h.requests.some(x=>x.url.includes('/steam/')));
  });
  await run('offline preview blocks native Steam probe and prepare',async()=>{
    const h=harness({offline:true});await drain();h.elements.get('connectionMode').value='steam';await h.elements.get('connectionMode').emit('change');await h.elements.get('steamProbe').emit('click');await h.elements.get('steamPrepare').emit('click');await drain();assert.equal(h.requests.length,0);assert.match(h.elements.get('steamRoomKey').value,/^[0-9a-f]{64}$/);assert.match(h.elements.get('toast').textContent,/尚未执行/);
  });
  await run('selecting Steam only loads its own settings and preserves direct address',async()=>{
    const h=harness();await drain();h.elements.get('connectionMode').value='steam';await h.elements.get('connectionMode').emit('change');await drain();assert.equal(h.elements.get('steamPanel').hidden,false);assert.equal(h.elements.get('steamAllowed').value,'76561198000000002');assert.equal(h.elements.get('hostAddress').value,'192.0.2.5');assert.ok(!h.requests.some(x=>x.url==='/api/v1/steam/probe'));
  });
  await run('native probe shows actual returned identity without claiming game joined',async()=>{
    const h=harness();await drain();h.elements.get('connectionMode').value='steam';await h.elements.get('steamProbe').emit('click');await drain();assert.equal(h.elements.get('steamIdentity').textContent,'76561198000000001');assert.match(h.elements.get('steamStatus').textContent,/不代表已经加入游戏房间/);assert.equal(h.elements.get('roomState').textContent,'由游戏确认');
  });
  await run('failed native probe remains a visible failure and never launches game',async()=>{
    const h=harness({failProbe:true});await drain();await h.elements.get('steamProbe').emit('click');await drain();assert.match(h.elements.get('toast').textContent,/请先启动并登录 Steam/);assert.ok(!h.requests.some(x=>x.url==='/api/v1/game/launch'));
  });
  await run('prepare saves isolated Steam settings and room config before native prepare',async()=>{
    const h=harness();await drain();h.elements.get('connectionMode').value='steam';await h.elements.get('connectionMode').emit('change');await h.elements.get('steamPrepare').emit('click');await drain();const posts=h.requests.filter(x=>x.method==='POST');assert.deepEqual(posts.slice(-3).map(x=>x.url),['/api/v1/steam/config','/api/v1/room/config','/api/v1/steam/prepare']);assert.equal(posts.at(-2).body.connectionMode,'steam');assert.equal(posts.at(-2).body.host,'192.0.2.5');assert.ok(!posts.some(x=>x.url==='/api/v1/game/launch'));
  });
  await run('native launch retains original confirmation and saves Steam before launch',async()=>{
    const h=harness();await drain();h.elements.get('connectionMode').value='steam';await h.elements.get('connectionMode').emit('change');const launching=h.elements.get('launch').emit('click');await drain();assert.equal(h.elements.get('confirmDialog').open,true);assert.ok(!h.requests.some(x=>x.url==='/api/v1/game/launch'));await h.elements.get('confirmAccept').emit('click');await launching;await drain();assert.deepEqual(h.requests.filter(x=>x.method==='POST').slice(-3).map(x=>x.url),['/api/v1/steam/config','/api/v1/room/config','/api/v1/game/launch']);
  });
  await run('Steam invitation parsing fills only Steam endpoint and battle settings without saving',async()=>{
    const h=harness();await drain();await h.elements.get('guestRole').emit('click');h.elements.get('guestInvite').value='coopsteam://fixture';const directHost=h.elements.get('guestHost').value;const before=h.requests.length;await h.elements.get('parseInvite').emit('click');await drain();assert.equal(h.elements.get('connectionMode').value,'steam');assert.equal(h.elements.get('steamPeer').value,'76561198000000001');assert.equal(h.elements.get('steamRoomKey').value,'b'.repeat(64));assert.equal(h.elements.get('guestSeed').value,'MN-456');assert.equal(h.elements.get('guestHost').value,directHost);assert.equal(h.elements.get('guestInvite').dataset.campaignId,'fixture-campaign');assert.ok(!h.requests.slice(before).some(x=>x.url==='/api/v1/room/config'&&x.method==='POST'));
  });
  await run('ordinary invitation returns selected connection to direct',async()=>{
    const h=harness();await drain();h.elements.get('connectionMode').value='steam';h.elements.get('guestInvite').value='coop://fixture';await h.elements.get('parseInvite').emit('click');await drain();assert.equal(h.elements.get('connectionMode').value,'direct');assert.equal(h.elements.get('guestHost').value,'192.0.2.8');
  });
  const report={kind:'production optional Steam UI in mocked DOM/API; no native Steam/network/browser-render acceptance',passed:true,scenarios:evidence.length,evidence};
  const dest=path.join(root,'reports/steam/frontend-behavior.json');fs.mkdirSync(path.dirname(dest),{recursive:true});fs.writeFileSync(dest,JSON.stringify(report,null,2)+'\n');console.log(JSON.stringify(report,null,2));
})().catch(error=>{console.error(error.stack);process.exitCode=1;});
