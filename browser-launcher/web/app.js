'use strict';
(() => {
  const $ = id => document.getElementById(id);
  const state = { role: 'host', csrf: '', paired: false, forcedPreview: new URLSearchParams(location.search).get('preview') === '1', status: null, socket: null, campaigns: [], fullRows: false, rows: [], lastInvite: '', worldCode: '', busy: false, loadedConfig: false, retry: null, statusPending: false, lastExport: null, steamLoaded: false, sakuraLoaded: false, statusError: '', configError: '', serviceUnavailable: false, worldCanceled: false, worldTicket: '', worldReadyConfirmed: false, worldSetupRevision: '', worldOffer: null, worldMessage: '', worldFetchPending: false, worldEpoch: 0, worldDirty: false };
  const text = (id, value) => { $(id).textContent = value == null || value === '' ? '未知' : String(value); };
  let toastTimer;
  function toast(message) { text('toast', message); $('toast').hidden = false; clearTimeout(toastTimer); toastTimer = setTimeout(() => $('toast').hidden = true, 6500); }
  function showDialog(id) { const d = $(id); if (!d.open) d.showModal(); if (id === 'logsDialog') refreshLogs(); }
  document.querySelectorAll('[data-dialog]').forEach(b => b.addEventListener('click', () => showDialog(b.dataset.dialog)));
  document.querySelectorAll('dialog .close').forEach(b => b.addEventListener('click', () => b.closest('dialog').close()));
  document.querySelectorAll('dialog').forEach(d => d.addEventListener('click', e => { if (e.target !== d) return; const r = d.getBoundingClientRect(); if (e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom) d.close(); }));
  document.querySelectorAll('[data-tab]').forEach(b => b.addEventListener('click', () => { document.querySelectorAll('[data-tab]').forEach(t => { const active = t === b; t.classList.toggle('active', active); t.setAttribute('aria-selected', String(active)); $(t.dataset.tab).hidden = !active; }); }));
  function confirmAction(title, message) { return new Promise(resolve => { text('confirmTitle', title); text('confirmText', message); const dialog = $('confirmDialog'); const accept = () => { dialog.returnValue = 'accept'; dialog.close(); }; const cancel = () => { dialog.returnValue = 'cancel'; dialog.close(); }; const closed = () => { $('confirmAccept').removeEventListener('click', accept); $('confirmCancel').removeEventListener('click', cancel); dialog.removeEventListener('close', closed); resolve(dialog.returnValue === 'accept'); }; $('confirmAccept').addEventListener('click', accept); $('confirmCancel').addEventListener('click', cancel); dialog.addEventListener('close', closed); dialog.returnValue = 'cancel'; dialog.showModal(); }); }
  function isPreview() { return state.forcedPreview || !state.paired; }
  function requireLive() { if (isPreview()) { toast('预览模式：此操作尚未执行。请先连接本机桥接服务，再退出预览。'); return false; } return true; }
  async function api(path, data, options = {}) {
    const headers = {};
    if (data !== undefined) { headers['Content-Type'] = 'application/json'; if (state.csrf) headers['X-Coop-CSRF'] = state.csrf; }
    const controller = new AbortController(), timer = setTimeout(() => controller.abort(), options.timeout || 45000);
    try {
      const response = await fetch('/api/v1' + path, {method:data === undefined ? 'GET' : 'POST',headers,body:data === undefined ? undefined : JSON.stringify(data),credentials:'same-origin',cache:'no-store',signal:controller.signal});
      let result;
      try { result = await response.json(); }
      catch (_) { const e = new Error('本地服务返回了无法识别的响应。'); e.status=response.status; throw e; }
      if (!response.ok || result.ok === false || result.error) {
        const error=result.error, message=typeof error === 'object' ? error.message || JSON.stringify(error) : error || result.message || '请求未完成（' + response.status + '）';
        const e=new Error(message); e.status=response.status; throw e;
      }
      return result.data && Object.keys(result).every(k => ['ok','data','apiVersion'].includes(k)) ? result.data : result;
    } catch(e) {
      if(e instanceof TypeError || e.name === 'AbortError') {
        const failure=new Error(e.name === 'AbortError' ? '等待本地服务响应超时，请稍后刷新状态。' : '本地启动服务连接中断，请重新点击对应系统的模块启动文件后刷新页面。');
        failure.transportFailure=true; throw failure;
      }
      throw e;
    } finally { clearTimeout(timer); }
  }
  async function action(buttonId, title, task) { if (state.busy) { toast('请等待当前操作完成。'); return; } const button = $(buttonId), original = button.textContent; state.busy = true; button.disabled = true; button.textContent = title; $('operationProgress').hidden = false; $('progressBar').removeAttribute('value'); text('progressText', title); try { return await task(); } catch (error) { toast(error.name === 'AbortError' ? '操作等待超时，请刷新状态确认实际结果。' : error.message); } finally { state.busy = false; button.disabled = false; button.textContent = original; $('operationProgress').hidden = true; await refreshStatus(); } }
  function setRole(role) { if(state.role !== role && state.worldTicket) invalidateWorldWait('角色已改变，请重新解析房主邀请。',true); state.role = role; const host = role === 'host'; $('hostForm').hidden = !host; $('guestForm').hidden = host; for (const [id, selected] of [['hostRole', host], ['guestRole', !host]]) { $(id).classList.toggle('active', selected); $(id).setAttribute('aria-pressed', String(selected)); } text('guideTitle', host ? '一起出发，探索同一片星区。' : '接受邀请，加入伙伴的旅程。'); $('guideText').replaceChildren(); const lines = host ? ['房主先分享一次邀请，再进入游戏完成开局配置。', '进入游戏后，选择“游玩” → “新游戏” → “开始联机”。'] : ['加入者粘贴房主的完整邀请链接，确认设置校验码并检查连接。', '新邀请会自动等待房主准备好；确认取得的配置后，再启动游戏生成世界。']; lines.forEach((line, i) => { if (i) $('guideText').append(document.createElement('br')); $('guideText').append(document.createTextNode(line)); }); refreshSteamFields(); }
  $('hostRole').addEventListener('click', () => setRole('host')); $('guestRole').addEventListener('click', () => setRole('guest')); $('navMultiplayer').addEventListener('click', () => $('mainContent').scrollIntoView({ block: 'start', behavior: 'smooth' }));
  function connectionMode() { return ['steam','sakura'].includes($('connectionMode')?.value) ? $('connectionMode').value : 'direct'; }
  function steamConfig() { return { peer: $('steamPeer')?.value.trim() || '', allowed: $('steamAllowed')?.value.trim() || '', roomKey: $('steamRoomKey')?.value.trim() || '' }; }
  function renderSteamStatus(value) {
    if (!$('steamStatus')) return;
    if (value.steamId) text('steamIdentity', value.steamId);
    const message = value.lastMessage || value.message || (value.running ? 'Steam 桥接进程运行中。' : '尚未启动 Steam 桥接。');
    text('steamStatus', message + ' 桥接就绪不代表已经加入游戏房间，人数与连接结果以游戏内状态为准。');
  }
  function refreshSteamFields() {
    const steam = connectionMode() === 'steam', sakura = connectionMode() === 'sakura', host = state.role === 'host';
    if ($('sakuraPanel')) $('sakuraPanel').hidden = !sakura;
    if ($('sakuraHostFields')) $('sakuraHostFields').hidden = !host;
    if ($('sakuraGuestNote')) $('sakuraGuestNote').hidden = host;
    if ($('steamPanel')) $('steamPanel').hidden = !steam;
    if ($('steamHostFields')) $('steamHostFields').hidden = !host;
    if ($('steamGuestFields')) $('steamGuestFields').hidden = host;
    if ($('steamNewKey')) $('steamNewKey').hidden = !host;
    if ($('transportHint')) text('transportHint', steam ? '使用独立的 Steam P2P 通道；原直连设置保留。' : sakura ? '房主运行官方樱花客户端，加入者连接隧道公网地址。' : '使用现有地址与端口连接。');
    if (sakura && host) text('hostEndpoint', ($('sakuraPublicHost')?.value || '填写樱花公网地址') + ':' + ($('sakuraPublicPort')?.value || '未设置') + ' · 本地游戏端口 ' + ($('sakuraLocalPort')?.value || '未设置'));
    if (steam && host) text('hostEndpoint', '通过 Steam 邀请连接，无需在此填写公网地址。');
    if (steam && !host) text('guestSummary', $('steamPeer')?.value ? 'Steam 房主 ' + $('steamPeer').value + ' · 种子 ' + ($('guestSeed').value || '未设置') : '粘贴房主的 Steam 邀请，或填写房主 Steam ID 和房间密钥。');
  }
  function applySteamConfig(value) {
    for (const [id,key] of [['steamPeer','peer'],['steamAllowed','allowed'],['steamRoomKey','roomKey']]) if ($(id) && value[key] !== undefined) $(id).value = value[key];
    renderSteamStatus(value); state.steamLoaded = true; refreshSteamFields();
  }
  async function loadSteamConfig() { if (!requireLive()) return; applySteamConfig(await api('/steam/config')); }
  async function saveSteamConfig() { if (connectionMode() === 'steam') return api('/steam/config', { ...steamConfig(), confirm: true }); if (connectionMode() === 'sakura' && state.role === 'host') { const value = await api('/sakura/config', {...sakuraConfig(), confirm:true}); $('sakuraToken').value=''; renderSakuraStatus(value); return value; } }

  function sakuraConfig() { return {publicHost:$('sakuraPublicHost').value.trim(),publicPort:Number($('sakuraPublicPort').value),localPort:Number($('sakuraLocalPort').value),tcpTunnel:$('sakuraTcpTunnel').value.trim(),udpTunnel:$('sakuraUdpTunnel').value.trim(),token:$('sakuraToken').value}; }
  function renderSakuraStatus(value) { text('sakuraStatus',(value.message || '尚未启动樱花客户端。') + ' 版本 ' + (value.version || '待检查') + '；' + (value.clientPresent ? '本机客户端文件存在，运行前校验。' : '尚未安装当前平台客户端。')); text('sakuraTokenNote',value.tokenPresent ? '访问密钥已保存在本次服务内存中，未写入配置；重启服务后需重新填写。' : '重启启动服务后需重新填写访问密钥。启动前只读核验两条隧道，不创建或修改隧道。'); }
  async function loadSakuraConfig() { if(!requireLive())return;const value=await api('/sakura/config');for(const [id,key] of [['sakuraPublicHost','publicHost'],['sakuraPublicPort','publicPort'],['sakuraLocalPort','localPort'],['sakuraTcpTunnel','tcpTunnel'],['sakuraUdpTunnel','udpTunnel']])if(value[key]!==undefined)$(id).value=key==='publicPort' && !value[key] ? '' : value[key];renderSakuraStatus(value);state.sakuraLoaded=true;refreshFields(); }
  $('sakuraInstall')?.addEventListener('click',()=>action('sakuraInstall','下载校验中…',async()=>{if(!requireLive())return;renderSakuraStatus(await api('/sakura/install',{confirm:true},{timeout:180000}));}));
  $('sakuraStart')?.addEventListener('click',()=>action('sakuraStart','核验并启动中…',async()=>{if(!requireLive())return;await saveSteamConfig();await api('/room/config',{...config(),confirm:true});renderSakuraStatus(await api('/sakura/start',{confirm:true},{timeout:65000}));}));
  $('sakuraStop')?.addEventListener('click',()=>action('sakuraStop','停止中…',async()=>{if(!requireLive())return;renderSakuraStatus(await api('/sakura/stop',{confirm:true}));}));
  $('sakuraRefresh')?.addEventListener('click',()=>action('sakuraRefresh','读取中…',loadSakuraConfig));
  $('sakuraLogs')?.addEventListener('click',()=>action('sakuraLogs','读取中…',async()=>{if(!requireLive())return;const result=await api('/sakura/logs');text('connectionDetails',result.text || '尚无客户端日志。');showDialog('connectionDialog');}));
  ['sakuraPublicHost','sakuraPublicPort','sakuraLocalPort','sakuraTcpTunnel','sakuraUdpTunnel'].forEach(id=>$(id)?.addEventListener('input',()=>{state.lastInvite='';$('invitePreview').value='';refreshFields();}));
  function newSteamKey() { const bytes = new Uint32Array(8); crypto.getRandomValues(bytes); if ($('steamRoomKey')) $('steamRoomKey').value = Array.from(bytes, n => n.toString(16).padStart(8,'0')).join(''); state.lastInvite = ''; $('invitePreview').value = ''; }
  $('connectionMode')?.addEventListener('change', async () => {
    state.lastInvite = ''; $('invitePreview').value = ''; refreshFields();
    if (connectionMode() === 'steam' && !isPreview() && !state.steamLoaded) {
      try { await loadSteamConfig(); } catch(e) { text('steamStatus', e.message); }
    }
    if (connectionMode() === 'sakura' && !isPreview() && !state.sakuraLoaded) { try { await loadSakuraConfig(); } catch(e) { text('sakuraStatus',e.message); } }
    if (connectionMode() === 'steam' && state.role === 'host' && !$('steamRoomKey')?.value) newSteamKey();
  });
  $('steamNewKey')?.addEventListener('click', () => { newSteamKey(); toast('已生成新的 Steam 房间密钥。请重新复制邀请给伙伴。'); });
  $('steamRefresh')?.addEventListener('click', () => action('steamRefresh', '读取中…', loadSteamConfig));
  $('steamProbe')?.addEventListener('click', () => action('steamProbe', '检测中…', async () => { if (!requireLive()) return; const result = await api('/steam/probe', { confirm: true }); renderSteamStatus(result); }));
  $('steamPrepare')?.addEventListener('click', () => action('steamPrepare', '准备中…', async () => {
    if (!requireLive()) return;
    await saveSteamConfig(); await api('/room/config', { ...config(), confirm: true });
    renderSteamStatus(await api('/steam/prepare', { confirm: true }));
  }));
  ['steamPeer','steamAllowed','steamRoomKey'].forEach(id => $(id)?.addEventListener('input', () => { state.lastInvite = ''; $('invitePreview').value = ''; refreshFields(); }));
  function config() { const host = state.role === 'host'; const options = {}; document.querySelectorAll('[data-option]').forEach(el => { options[el.dataset.option] = el.type === 'checkbox' ? String(el.checked) : el.value; }); return { connectionMode: connectionMode(), role: state.role, host: $(host ? 'hostAddress' : 'guestHost').value.trim(), port: Number($(host && connectionMode() === 'sakura' ? 'sakuraLocalPort' : host ? 'hostPort' : 'guestPort').value), password: $(host ? 'hostPassword' : 'guestPassword').value, seed: $(host ? 'hostSeed' : 'guestSeed').value.trim(), sectorSize: $(host ? 'sectorSize' : 'guestSize').value, starAge: $(host ? 'sectorAge' : 'guestAge').value, worldTicket: host ? '' : state.worldTicket || '', worldSetupRevision: host ? '' : state.worldSetupRevision || '', nexWorldgen: host ? '' : state.nexWorldgen || '', nexWorldgenIdentity: host ? '' : state.nexWorldgenIdentity || '', campaignId: host ? $('campaign').value : $('guestInvite').dataset.campaignId || '', adoptCampaign: !host && $('adoptCampaign').checked, portMapping: connectionMode() === 'sakura' ? 'off' : $('portMapping').value, reconnectGraceSeconds: Number($('reconnectGrace').value), hudCorner: $('hudCorner').value, markKey: $('markKey').value, options }; }
  function refreshFields() { const age = $('sectorAge').selectedOptions[0]?.textContent || ''; const size = $('sectorSize').selectedOptions[0]?.textContent || ''; text('worldSummary', ($('hostSeed').value || '尚未设置种子') + ' · ' + size + '星区 · ' + age + '恒星年龄'); text('hostEndpoint', $('hostAddress').value ? $('hostAddress').value + ':' + $('hostPort').value : '填写伙伴需要连接的地址'); text('guestSummary', $('guestHost').value ? $('guestHost').value + ':' + $('guestPort').value + ' · 种子 ' + ($('guestSeed').value || '未设置') : '尚未填写房主地址和星区种子。'); refreshSteamFields(); renderWorldWait(); }
  ['hostSeed', 'sectorSize', 'sectorAge', 'hostAddress', 'hostPort', 'hostPassword', 'guestHost', 'guestPort', 'guestSeed'].forEach(id => $(id).addEventListener('input', () => { state.lastInvite = ''; state.worldCode = ''; $('invitePreview').value = ''; refreshFields(); }));
  ['guestHost','guestPort','guestPassword','guestSeed','guestSize','guestAge'].forEach(id => $(id).addEventListener('input', () => invalidateWorldWait('连接或共享设置已改变，请重新解析房主邀请。',true)));
  ['steamPeer','steamRoomKey','connectionMode'].forEach(id => $(id)?.addEventListener(id === 'connectionMode' ? 'change' : 'input', () => invalidateWorldWait('连接通道已改变，请重新解析房主邀请。',true)));
  $('generateSeed').addEventListener('click', () => { const bytes = new Uint32Array(2); crypto.getRandomValues(bytes); $('hostSeed').value = 'MN-' + ((BigInt(bytes[0]) << 32n | BigInt(bytes[1])) & ((1n << 63n) - 1n)).toString(); state.lastInvite = ''; state.worldCode = ''; refreshFields(); toast('已生成新种子。邀请需按当前设置重新生成。'); });
  async function clipboard(value, label, writeFailure) {
    if (!value) throw new Error('尚无可复制的内容。');
    try { await navigator.clipboard.writeText(value); }
    catch (_) { throw new Error(writeFailure ? writeFailure(value) : '未能自动复制，请手动选择内容并复制。'); }
    toast(label || '已复制。');
  }
  function inviteCopyFailure(value) {
    // The preview can change while the browser is completing the write.
    if (state.lastInvite !== value || $('invitePreview').value !== value) {
      const message = '自动复制未完成。邀请预览已失效，请核对连接设置。';
      text('inviteFeedback', message);
      return message;
    }
    if (state.role !== 'host') return '自动复制未完成。';
    return '邀请已生成，自动复制未完成。请打开“编辑连接”，在“完整邀请链接”框内全选并复制，无需重新生成。';
  }
  async function createInvite() {
    if (!requireLive()) return null;
    text('inviteFeedback', '请以本次生成结果为准，勿使用旧预览。');
    if (!(['steam','sakura'].includes(connectionMode()) && state.status?.game?.running)) await saveSteamConfig();
    const data = await api(connectionMode() === 'steam' ? '/steam/invite' : connectionMode() === 'sakura' ? '/sakura/invite' : '/room/invite', config());
    state.lastInvite = data.invite; state.worldCode = data.worldCode || ''; $('invitePreview').value = data.invite || '';
    if (!data.invite?.trim()) throw new Error('尚无可复制的内容。');
    text('inviteFeedback', '邀请已生成，伙伴可先解析并等待房主准备好。' + (data.nexWorldgenIncluded ? ' 已包含势力争霸共享开局设置。' : '') + '联机状态以游戏内显示为准。');
    return data;
  }
  $('buildInvite').addEventListener('click', () => action('buildInvite', '生成中…', createInvite));
  $('copyInvite').addEventListener('click', () => action('copyInvite', '正在生成…', async () => { const data = await createInvite(); if (data) await clipboard(data.invite, '已复制完整邀请链接。请分享给联机伙伴。', inviteCopyFailure); }));
  $('copyWorld').addEventListener('click', () => action('copyWorld', '读取中…', async () => { if (!requireLive()) return; const data = await api('/room/world-code', config()); await clipboard(data.worldCode, '已复制世界设置校验码。'); }));
  async function parseInvite() {
    if (!requireLive()) return;
    invalidateWorldWait('正在解析新的邀请。',true);
    const invite = $('guestInvite').value.trim();
    const isSteam = invite.startsWith('coopsteam://'), isSakura = invite.startsWith('coopsakura://');
    const data = await api(isSteam ? '/steam/parse' : isSakura ? '/sakura/parse' : '/room/parse', { invite });
    if ($('connectionMode')) $('connectionMode').value = isSteam ? 'steam' : isSakura ? 'sakura' : 'direct';
    if (isSteam && data.steam) applySteamConfig(data.steam);
    for (const [field, key] of [['guestHost', 'host'], ['guestPort', 'port'], ['guestPassword', 'password'], ['guestSeed', 'seed'], ['guestSize', 'sectorSize'], ['guestAge', 'starAge']])
      if (!(isSteam && (field === 'guestHost' || field === 'guestPort')) && data[key] !== undefined) $(field).value = data[key];
    $('guestInvite').dataset.campaignId = data.campaignId || '';
    state.nexWorldgen = data.nexWorldgen || ''; state.nexWorldgenIdentity = data.nexWorldgenIdentity || '';
    state.worldCode = data.worldCode || '';
    state.worldCanceled=false; state.worldTicket = data.worldTicket || ''; state.worldSetupRevision = ''; state.worldOffer = null;
    state.worldReadyConfirmed = false; state.worldDirty = false; state.worldEpoch++;
    state.worldMessage = state.worldTicket ? '等待房主完成配置并进入战役，取得后需要你确认。' : '';
    text('guestInviteNote', state.worldTicket ? '邀请已解析。只需分享这一次，房主准备好后会自动获取配置。' : '邀请已解析。' + (state.nexWorldgen ? ' 已包含房主的势力争霸共享开局设置。' : '') + (state.worldCode ? ' 设置校验码：' + state.worldCode : ' 请确认与房主的世界设置一致。'));
    refreshFields(); updateMode();
    if(state.worldTicket) {
      // Ticket invitations explicitly enter waiting. Static/legacy parsing remains read-only.
      await saveSteamConfig();
      await api('/room/config', {...config(),confirm:true});
      await fetchWorldWait(true);
    }
  }
  $('parseInvite').addEventListener('click', () => action('parseInvite', '解析中…', parseInvite));
  $('pasteInvite').addEventListener('click', () => action('pasteInvite', '读取剪贴板…', async () => { try { $('guestInvite').value = await navigator.clipboard.readText(); } catch (_) { throw new Error('浏览器未允许读取剪贴板，请手动粘贴邀请链接。'); } await parseInvite(); }));
  $('publicLookup').addEventListener('click', () => action('publicLookup', '查询中…', async () => { if (!requireLive()) return; const result = await api('/connection/public', { confirm: true }); $('hostAddress').value = result.address || ''; refreshFields(); toast('公网地址仅供参考。局域网或 VPN 联机请使用对应地址。'); }));
  async function loadConfig() { const result = await api('/room/config'); if ($('connectionMode')) $('connectionMode').value = ['steam','sakura'].includes(result.connectionMode) ? result.connectionMode : 'direct'; if (connectionMode() === 'steam') await loadSteamConfig(); if (connectionMode() === 'sakura') await loadSakuraConfig(); const host = result.role !== 'guest'; setRole(host ? 'host' : 'guest'); const pairs = [['hostAddress','host'],['hostPort','port'],['hostPassword','password'],['hostSeed','seed'],['sectorSize','sectorSize'],['sectorAge','starAge'],['guestHost','host'],['guestPort','port'],['guestPassword','password'],['guestSeed','seed'],['guestSize','sectorSize'],['guestAge','starAge'],['portMapping','portMapping'],['reconnectGrace','reconnectGraceSeconds'],['hudCorner','hudCorner'],['markKey','markKey']]; for (const [id,key] of pairs) if (result[key] !== undefined) $(id).value = result[key]; $('adoptCampaign').checked = false; if(result.options) document.querySelectorAll('[data-option]').forEach(el => { const value = result.options[el.dataset.option]; if(value !== undefined) { if(el.type === 'checkbox') el.checked = String(value) === 'true'; else el.value = value; } }); state.campaigns = result.campaigns || []; const select = $('campaign'); select.replaceChildren(new Option('新建联机战役', '')); state.campaigns.filter(c => c.campaignId).forEach(c => select.add(new Option(c.label || c.folderName || c.campaignId, c.campaignId))); select.value = host ? result.campaignId || '' : ''; $('guestInvite').dataset.campaignId = host ? '' : result.campaignId || ''; state.nexWorldgen = host ? '' : result.nexWorldgen || ''; state.nexWorldgenIdentity = host ? '' : result.nexWorldgenIdentity || ''; state.worldCanceled=!host && result.worldCanceled===true; state.worldEpoch++; state.worldTicket = host ? '' : result.worldTicket || ''; state.worldSetupRevision = host ? '' : result.worldSetupRevision || ''; state.worldReadyConfirmed = !host && result.worldReadyConfirmed === true; state.worldOffer = null; state.worldDirty = false; state.worldMessage = state.worldReadyConfirmed ? '共享配置已确认；启动时还会核对房主当前状态。' : '等待房主准备好，取得共享配置后需要确认。'; text('hostSaveHint', result.campaignHint || '启动器保存联机设置；房间由原生游戏建立。'); state.worldCode = result.worldCode || ''; refreshFields(); state.loadedConfig = true; state.configError = ''; }
  $('campaign').addEventListener('change', () => { const c = state.campaigns.find(c => c.campaignId === $('campaign').value); if (c) { $('hostSeed').value = c.seed || ''; $('sectorSize').value = c.sectorSize || 'normal'; $('sectorAge').value = c.starAge || 'mixed'; text('campaignDetails', c.label || c.folderName || c.campaignId); } else text('campaignDetails', '新建战役。现有存档的种子由存档信息决定。'); refreshFields(); });
  $('refreshCampaigns').addEventListener('click', () => action('refreshCampaigns', '刷新中…', async () => { if(requireLive()) await loadConfig(); }));
  $('saveSettings').addEventListener('click', () => action('saveSettings', '保存中…', async () => { if (!requireLive()) return; const data = config(); const warning = data.adoptCampaign ? '将写入联机配置，并授权重新开始、加入房主当前战役。此操作会放弃加入者当前联机进度。确认继续？' : '将按当前角色保存联机与启动器设置到选定游戏目录。确认继续？'; if (!await confirmAction('保存联机设置', warning)) return; await saveSteamConfig(); const result = await api('/room/config', { ...data, confirm: true }); toast(result.message || '联机设置已保存。房间由原生游戏建立。'); }));
  $('diagnose').addEventListener('click', () => action('diagnose', '检查中…', async () => { if (!requireLive()) return; if (connectionMode() === 'steam') { renderSteamStatus(await api('/steam/probe', { confirm:true })); text('connectionTitle','Steam 初始化检查完成'); text('connectionSummary','请用“准备 Steam 桥接”准备通道，再启动游戏。此检查不表示已与房主连接。'); return; } if (!await confirmAction('检查联机连接', state.role === 'host' ? '将在本机临时开启游戏端口探测监听，供加入者检查 TCP / UDP 可达性。确认开始？' : '将连接所填写的房主地址，检查 TCP / UDP 可达性。确认开始？')) return; text('connectionTitle', '正在检查连接'); const result = await api('/connection/diagnose', {...config(), confirm:true}, {timeout:65000}); text('connectionTitle', result.summary || '诊断已完成'); text('connectionSummary', '启动器连通性检查已完成；游戏联机状态需在原生游戏中确认。'); text('connectionDetails', typeof result.details === 'string' ? result.details : JSON.stringify(result, null, 2)); }));
  $('copyDiagnosis').addEventListener('click', () => clipboard($('connectionDetails').textContent, '已复制连接诊断。').catch(e => toast(e.message)));
  function renderChecks() { const rows = state.fullRows ? state.rows : state.rows.filter(r => !['ok','pass','success'].includes(String(r.status || r.level || '').toLowerCase())); const source = rows.length ? rows : state.rows; $('installRows').replaceChildren(); if (!source.length) { const p = document.createElement('p'); p.className = 'muted small'; p.textContent = '尚未获得真实安装检查结果。'; $('installRows').append(p); return; } source.forEach(row => { const el = document.createElement('div'); el.className = 'check-row'; const dot = document.createElement('span'); const status = String(row.status || row.level || 'warn').toLowerCase(); dot.className = 'dot ' + (['pass','ok','success'].includes(status) ? 'ok' : ['fail','error','fatal'].includes(status) ? 'fail' : 'warn'); const body = document.createElement('div'); const title = document.createElement('strong'); title.textContent = row.label || row.name || row.id || '检查项'; const p = document.createElement('p'); p.textContent = row.detail || row.message || row.fix || status; body.append(title,p); el.append(dot,body); if (['fail','error','fatal'].includes(status) && ['coop','integrity','enabled','forks'].includes(String(row.id))) {const fix=document.createElement('button');fix.className='link-button';fix.textContent='修复（完整修复）';fix.title='调用与底部“修复安装”相同的完整修复流程。';fix.addEventListener('click',()=>$('repair').click());el.append(fix);} $('installRows').append(el); }); }
  async function verify() { if (!requireLive()) return; const result = await api('/game/verify'); state.rows = result.rows || result.checks || []; renderChecks(); const failures = state.rows.filter(row => ['fail','error','fatal'].includes(String(row.status || row.level || '').toLowerCase())); text('installSummary', result.summary || (result.ready || result.canLaunch ? '安装检查通过' : failures.length ? '需要处理：' + failures.slice(0,3).map(row => row.label || row.name || row.id).join('、') : '未找到本机游戏，可在游戏目录中重新检测')); $('installDot').className = 'dot ' + (result.ready || result.canLaunch ? 'ok' : 'warn'); return result; }
  $('verify').addEventListener('click', () => action('verify', '检查中…', verify));
  $('checkUpdates').addEventListener('click', () => action('checkUpdates','检查上游中…',async () => { if(!requireLive()) return; const result=await api('/updates/check',{}); const kind=String(result.kind || '').toUpperCase(); let release=null; try{const candidate=new URL(result.url);if(candidate.protocol==='https:'&&candidate.hostname==='github.com'&&candidate.pathname.startsWith('/AyoKeito/starsector-coop/releases'))release=candidate.href;}catch(_){} $('openRelease').hidden=!release; $('openRelease').dataset.url=release || ''; $('openRelease').title='原作者 AyoKeito 上游发布页；不是本非官方扩展的更新源。'; if(kind==='UPDATE_AVAILABLE')toast('原作者上游发布：'+(result.version || '版本待识别')+'。这不表示本非官方扩展有新版本。'); else if(kind==='UP_TO_DATE')toast('原作者上游发布版本：'+(result.version || '未知')+'。不用于判断本非官方扩展是否最新。'); else toast('无法核实原作者上游发布：'+(result.reason || '网络不可用或未发布版本')+'。不影响本地游戏管理。'); }));
  $('openRelease').addEventListener('click',()=>{const url=$('openRelease').dataset.url;if(url)window.open(url,'_blank','noopener,noreferrer');});
  $('fullGuide').addEventListener('click',()=>action('fullGuide','读取中…',async()=>{if(!requireLive())return; const result=await api('/guide'); text('fullGuideText',result.text || result.message || '本地安装指南内容为空。'); text('fullGuideSource',result.source || '本地固定安装指南；历史说明可能包含 Windows 专用步骤。');showDialog('fullGuideDialog');}));

  $('showAll').addEventListener('click', () => { state.fullRows = !state.fullRows; text('showAll', state.fullRows ? '只显示需处理项' : '显示全部检查项'); renderChecks(); });
  $('detect').addEventListener('click', () => action('detect', '检测中…', async () => { if (!requireLive()) return; const path = $('gamePath').value.trim(); const result = await api('/game/detect', { path, confirm: true }); $('directoryDialog').close(); state.loadedConfig = false; await refreshStatus(); await loadConfig(); await verify(); toast(result.message || '游戏目录检测完成。'); }));
  for (const [id, endpoint, title, message] of [['install','/game/install','安装 / 更新 Coop','将从桥接服务附带的 Coop 包安装或更新模组，并备份修改过的启动配置。确认继续？'], ['repair','/game/repair','修复安装','将检查并修复 Coop 加载配置和权限，修改前保留备份。确认继续？'], ['rollback','/game/rollback','回滚备份','将恢复最近的桥接服务安装备份。请确保游戏已退出，确认继续？']]) $(id).addEventListener('click', () => action(id, '处理中…', async () => { if (!requireLive()) return; if (!await confirmAction(title,message)) return; const result = await api(endpoint, { confirm:true, includeOptional: $('includeOptionalMods').checked }, {timeout:120000}); toast(result.message || title + '操作已完成，请查看检查结果。'); await verify(); }));
  $('launch').addEventListener('click', () => action('launch', '启动中…', async () => { if (!requireLive()) return; if(worldWaitRequired() && !state.worldReadyConfirmed) throw new Error('请先等待房主准备好，并确认取得的共享配置。'); const c = config(); const danger = c.adoptCampaign ? '当前选择了重新开始并加入房主战役，将放弃加入者联机进度。' : ''; if (!await confirmAction('启动原生游戏', danger + '将保存当前联机设置并启动本机《远行星号》。浏览器关闭后游戏继续运行。确认启动？')) return; if(worldWaitRequired()) { await fetchWorldWait(true); if(!state.worldReadyConfirmed) throw new Error('房主状态或共享配置已变化，请重新确认后启动。'); } await saveSteamConfig(); await api('/room/config', {...config(),confirm:true}); const result = await api('/game/launch', { confirm:true }); toast(result.message || '已发出原生游戏启动请求；运行状态以进程检查为准。'); }));
  async function refreshLogs() { if (isPreview()) return; try { const result = await api($('logSource').value === 'launcher' ? '/logs/launcher' : '/logs'); text('logOutput', result.text || result.lines?.join('\n') || result.message || '日志文件当前为空。'); if(result.path) text('logLocation', result.path); } catch (e) { text('logOutput', e.message); } }
  $('refreshLogs').addEventListener('click', refreshLogs); $('logSource').addEventListener('change', refreshLogs); $('clearLogs').addEventListener('click', () => { text('logOutput','当前显示已清空，原始日志文件未修改。'); });
  $('exportLogs').addEventListener('click', () => action('exportLogs','导出中…',async () => {
    if (!requireLive()) return;
    const includeSave = $('includeSave').checked;
    if (!await confirmAction('导出问题报告', '将收集当前可读取的完整游戏日志、启动控制台和诊断信息' + (includeSave ? '，并附上最新存档' : '') + '。报告直接保存到桌面。确认继续？')) return;
    const result = await api('/logs/export', {includeSave,confirm:true}, {timeout:120000});
    if(result.saved !== true || typeof result.localPath !== 'string' || !result.localPath) throw new Error('服务未确认报告已保存，请检查导出结果。');
    state.lastExport = result;
    $('exportResult').hidden = false; $('exportPath').value = result.localPath;
    text('exportSummary',(result.destination === 'desktop' ? '已保存到桌面：' : '已保存到本机：') + (result.filename || '诊断报告'));
    text('exportNote',(result.note || '') + ' 原文件已保存在上方路径；浏览器另存副本失败也不会丢失报告。没有自动发送。');
    $('revealExport').textContent = result.destination === 'desktop' ? '打开桌面' : '打开报告文件夹';
    toast(result.destination === 'desktop' ? '报告已直接保存到桌面。' : '报告已保存到本机。可复制路径或打开报告文件夹。');
  }));
  $('copyExportPath').addEventListener('click', () => {
    if(!state.lastExport) return;
    clipboard(state.lastExport.localPath,'已复制本机报告路径。').catch(() => {
      $('exportPath').focus(); $('exportPath').select(); toast('请手动复制上方已选中的报告路径。');
    });
  });
  $('revealExport').addEventListener('click', () => action('revealExport','打开中…',async () => {
    if(!requireLive() || !state.lastExport) return;
    const result = await api('/logs/export/reveal',{confirm:true,reportId:state.lastExport.reportId});
    toast(result.message || '已请求打开本机报告文件夹。');
  }));
  async function reportBlob(record) {
    if(typeof record.download !== 'string' || !/^\/api\/v1\/download\/[A-Za-z0-9_-]+$/.test(record.download)) throw new Error('本机报告已保存，但当前会话没有可用的浏览器副本链接。');
    const controller = new AbortController(), timer = setTimeout(() => controller.abort(),120000);
    try {
      const response = await fetch(record.download,{credentials:'same-origin',cache:'no-store',signal:controller.signal});
      if(!response.ok) throw new Error('浏览器副本链接已失效。请从本机报告文件夹取得原文件。');
      return await response.blob();
    } catch(error) {
      if(error.name==='AbortError') throw new Error('浏览器另存等待超时；原报告仍已保存在本机。');
      if(error instanceof TypeError) throw new Error('浏览器无法取得另存副本；原报告仍已保存在本机，可打开报告文件夹。');
      throw error;
    } finally { clearTimeout(timer); }
  }
  $('saveExportCopy').addEventListener('click', () => action('saveExportCopy','另存中…',async () => {
    if(!requireLive() || !state.lastExport) return;
    const record = state.lastExport;
    const filename = typeof record.filename === 'string' && /^[A-Za-z0-9_.-]+\.zip$/.test(record.filename) ? record.filename : 'coop-diagnostics.zip';
    let handle = null;
    // This separate click calls the picker before awaiting any network work, preserving its user gesture.
    if(typeof window.showSaveFilePicker === 'function' && window.isSecureContext !== false) {
      try { handle = await window.showSaveFilePicker({suggestedName:filename,types:[{description:'ZIP 诊断报告',accept:{'application/zip':['.zip']}}]}); }
      catch(error) {
        if(error.name==='AbortError') { toast('已取消另存；原报告仍已保存在本机。'); return; }
        throw new Error('浏览器未允许选择另存位置；原报告仍在本机，可直接打开报告文件夹。');
      }
    }
    const blob = await reportBlob(record);
    if(handle) {
      let writable;
      try { writable = await handle.createWritable(); await writable.write(blob); await writable.close(); }
      catch(error) { if(writable) { try { await writable.abort(); } catch(_) {} } throw new Error('另存副本未完成；原报告仍已保存在本机。'); }
      toast('已另存报告副本，原文件保留。'); return;
    }
    const url = URL.createObjectURL(blob), link = document.createElement('a');
    try { link.href=url; link.download=filename; document.body.append(link); link.click(); }
    finally { link.remove(); setTimeout(() => URL.revokeObjectURL(url),30000); }
    toast('已请求浏览器保存副本。原报告始终保留在本机报告文件夹。');
  }));
  $('openLogFolder').addEventListener('click', () => action('openLogFolder','打开中…',async () => { if(!requireLive()) return; const result = await api('/logs/open-folder', {confirm:true}); toast(result.message || '已请求在本机打开日志目录。'); }));
  function worldWaitRequired() { return state.role === 'guest' && !!state.worldTicket; }
  function invalidateWorldWait(message, dirty = false) {
    if(!state.worldTicket) return;
    state.worldEpoch++; state.worldReadyConfirmed = false; state.worldOffer = null;
    state.worldSetupRevision = ''; state.worldMessage = message; state.worldDirty = dirty;
    renderWorldWait(); updateMode();
  }
  function worldSummary(offer) {
    if(!offer) return '';
    const sizes={normal:'标准',small:'小型'}, ages={mixed:'混合',young:'年轻',average:'平均',old:'古老'};
    const lines=['种子：'+(offer.seed || ''),'星区：'+(sizes[offer.sectorSize] || offer.sectorSize || '')+'；恒星年龄：'+(ages[offer.starAge] || offer.starAge || '')];
    if(offer.nexWorldgen) {
      try {
        const raw=atob(offer.nexWorldgen.replace(/-/g,'+').replace(/_/g,'/'));
        const value=JSON.parse(decodeURIComponent(Array.from(raw,c=>'%'+c.charCodeAt(0).toString(16).padStart(2,'0')).join('')));
        const f=value.fields;
        lines.push('星域模式：'+(f.corvusMode === 1 ? '固定星域' : '随机星域'));
        if(f.corvusMode === 0) lines.push('星系 '+f.numSystems+'；殖民行星 '+f.numPlanets+'；空间站 '+f.numStations);
        lines.push('剧情细项：'+(value.questsRecorded === 1 ? '已取得房主记录' : '旧档未记录'));
      } catch(_) { lines.push('势力争霸共享开局设置已取得；原生菜单会继续校验。'); }
    } else lines.push('未启用势力争霸共享配置。');
    return lines.join('\n');
  }
  function renderWorldWait() {
    const panel=$('worldWaiting'); if(!panel) return;
    panel.hidden=!worldWaitRequired();
    if(!worldWaitRequired()) return;
    text('worldWaitStatus',state.worldMessage || '等待房主准备好。');
    text('worldWaitSummary',worldSummary(state.worldOffer) || '房主准备好后，将显示种子、星区与共享开局配置。');
    $('worldConfirm').disabled=state.busy || state.worldFetchPending || state.worldDirty || !state.worldOffer || !state.worldSetupRevision || state.worldReadyConfirmed;
    $('worldCancel').disabled=state.busy;
    $('worldConfirm').textContent=state.worldReadyConfirmed ? '配置已确认' : '确认配置';
  }
  function applyWorldOffer(result) {
    const revision=result.revision || result.worldSetupRevision || '';
    if(!result.ready || !revision) {
      state.worldReadyConfirmed=false; state.worldSetupRevision=''; state.worldOffer=null;
      state.worldMessage=result.message || '房主尚未准备好，正在等待。'; return;
    }
    if(state.worldSetupRevision !== revision || result.worldReadyConfirmed === false) state.worldReadyConfirmed=false;
    state.worldSetupRevision=revision; state.worldOffer=result;
    for(const [id,key] of [['guestSeed','seed'],['guestSize','sectorSize'],['guestAge','starAge']]) if(result[key] !== undefined) $(id).value=result[key];
    $('guestInvite').dataset.campaignId=result.campaignId || '';
    state.nexWorldgen=result.nexWorldgen || ''; state.nexWorldgenIdentity=result.nexWorldgenIdentity || '';
    state.worldMessage=state.worldReadyConfirmed ? '共享配置已确认，可以启动游戏。' : '已取得房主当前配置，请确认后再启动游戏生成世界。';
  }
  async function fetchWorldWait(force = false) {
    if(!worldWaitRequired() || isPreview() || state.worldDirty || state.worldFetchPending || state.status?.game?.running || (!force && state.busy)) return;
    const epoch=state.worldEpoch, ticket=state.worldTicket;
    state.worldFetchPending=true; renderWorldWait();
    try {
      const result=await api('/room/world-fetch',{}, {timeout:15000});
      if(epoch!==state.worldEpoch || ticket!==state.worldTicket || !worldWaitRequired()) return;
      applyWorldOffer(result); refreshFields();
    } catch(error) {
      if(epoch!==state.worldEpoch || ticket!==state.worldTicket || !worldWaitRequired()) return;
      state.worldReadyConfirmed=false; state.worldSetupRevision=''; state.worldOffer=null;
      state.worldMessage=error.transportFailure ? '连接暂时不可用，将继续等待房主并重试。' : error.message;
    } finally { state.worldFetchPending=false; updateMode(); }
  }
  $('worldConfirm')?.addEventListener('click',()=>action('worldConfirm','确认中…',async()=>{
    if(!requireLive() || !worldWaitRequired() || !state.worldOffer || state.worldDirty) return;
    const revision=state.worldSetupRevision, epoch=state.worldEpoch;
    if(!await confirmAction('确认房主开局配置',worldSummary(state.worldOffer)+'\n确认后可启动游戏；房主配置变化时需要重新确认。')) return;
    const result=await api('/room/world-confirm',{revision,confirm:true},{timeout:15000});
    if(epoch!==state.worldEpoch || !worldWaitRequired()) return;
    const accepted=result.revision || result.worldSetupRevision || '';
    if(result.worldReadyConfirmed !== true || accepted !== revision) {
      state.worldReadyConfirmed=false; state.worldOffer=null; state.worldSetupRevision='';
      state.worldMessage=result.message || '房主配置已变化，请等待重新获取后确认。'; throw new Error(state.worldMessage);
    }
    state.worldReadyConfirmed=true; state.worldMessage='共享配置已确认，可以启动游戏。'; updateMode();
  }));
  $('worldCancel')?.addEventListener('click',()=>action('worldCancel','取消中…',async()=>{
    if(!requireLive() || !worldWaitRequired()) return;
    await api('/room/world-cancel',{confirm:true});
    state.worldCanceled=true; state.worldEpoch++; state.worldTicket=''; state.worldSetupRevision=''; state.worldOffer=null;
    state.worldReadyConfirmed=false; state.worldDirty=false; state.worldMessage='';
    text('guestInviteNote','已取消等待。请重新解析房主邀请后再启动。'); updateMode();
  }));
  function updateMode() {
    const preview=isPreview(), missingGame=state.paired && state.status?.preview === true;
    const problem=state.statusError || state.configError;
    $('modeBadge').className='badge ' + (preview || missingGame || problem || state.serviceUnavailable ? 'warn' : 'ok');
    text('modeBadge',preview ? '预览模式' : state.serviceUnavailable ? '服务暂不可达' : problem ? '本机已连接 · 读取异常' : missingGame ? '无游戏预览' : '本机已连接');
    $('pairToggle').hidden=state.paired; text('pairToggle','重新连接本机服务');
    text('previewToggle',state.forcedPreview ? '退出预览' : '进入预览');
    text('footerHint',preview ? '预览不执行安装、连接或游戏启动。' : problem ? problem : missingGame ? '未选择本机游戏；可预览界面，或在“安装”中选择游戏目录。' : '浏览器关闭后，已启动的原生游戏会继续运行。');
    if (!state.busy) $('launch').disabled=!state.paired || state.serviceUnavailable || !!problem || !state.status || state.status.statusComplete === false || !!state.status.snapshotDuringOperation || !!state.status.game?.running || state.worldCanceled || (worldWaitRequired() && (!state.worldReadyConfirmed || state.worldDirty));
    renderWorldWait();
  }
  $('pairToggle').addEventListener('click', () => init());
  $('previewToggle').addEventListener('click', () => { state.forcedPreview = !state.forcedPreview; updateMode(); if(!state.forcedPreview) { init(); toast('已退出预览模式，正在自动识别本机游戏。'); } else toast('已进入预览模式，实际操作已暂停。'); });

  async function refreshStatus() {
    if(state.statusPending) return;
    state.statusPending=true;
    try {
      if(!state.paired) return;
      const s=await api('/status'); state.status=s; state.serviceUnavailable=false;
      state.statusError=s.statusComplete === false ? s.message || s.details?.message || '本机状态未完整读取，请导出诊断报告。' : '';
      const sys=s.system || {}, game=s.game || {}, mod=s.mod || {}, room=s.room || {};
      if(s.launcherVersion || s.bridgeVersion) text('launcherVersion',s.launcherVersion || s.bridgeVersion);
      if(!state.statusError && game.installed && !state.loadedConfig && !state.busy) {
        try { await loadConfig(); } catch(e) { if(e.status === 401 || e.transportFailure) throw e; state.configError=e.message; }
      }
      const problem=state.statusError || state.configError;
      text('serviceState',problem ? '本地服务已连接，状态读取失败：' + problem : '本地桥接服务运行中');
      text('platformCaption',(sys.os || '本机') + ' · ' + (sys.arch || '架构待检测'));
      text('gameVersion',game.installed ? [game.version || '已找到，版本待核验', game.edition].filter(Boolean).join(' · ') : state.statusError ? '状态读取失败' : '未找到游戏');
      text('coopVersion',mod.version || '未安装 / 未检测');
      text('forksState',typeof mod.forks === 'boolean' ? (mod.forks ? '已配置 · 加载待验证' : '未配置') : typeof mod.forks === 'object' && mod.forks ? mod.forks.status || mod.forks.message : mod.forks || '未核验加载');
      text('processState',state.statusError || game.statusKnown === false ? '状态未核实' : s.snapshotDuringOperation ? '处理中 · 进程状态待刷新' : game.running ? '运行中' + (game.pid ? ' · ' + game.pid : '') : '未运行' + (game.lastExit ? ' · 上次退出码 ' + game.lastExit.exitCode : ''));
      text('roomState',room.verified ? (room.status || '未知') + (Number.isInteger(room.players) ? ' · ' + room.players + ' 人' : ' · 人数待确认') : room.message || '未取得游戏实时状态');
      text('gameRoot',game.root || '尚未选择游戏目录'); if(game.root) $('gamePath').value=game.root;
      if(problem) text('installSummary',problem); else if(s.message) text('installSummary',s.message); else if(!game.installed) text('installSummary','未找到本机游戏，可继续预览 UI');
      $('launch').textContent=game.running ? '游戏运行中' : '▶　启动《远行星号》';
      if(s.progress && typeof s.progress === 'object') {
        $('operationProgress').hidden=false; if(typeof s.progress.percent === 'number') $('progressBar').value=s.progress.percent; text('progressText',s.progress.message || '处理中…');
      } else if(typeof s.progress === 'string' && s.progress !== 'idle') {
        $('operationProgress').hidden=false; $('progressBar').removeAttribute('value'); text('progressText','本地服务正在处理请求…');
      } else if(!state.busy) $('operationProgress').hidden=true;
    } catch(e) {
      state.statusError=e.message; state.serviceUnavailable=!!e.transportFailure;
      if(e.status===401) { state.paired=false; state.csrf=''; text('serviceState','正在重新连接本地启动服务'); }
      else text('serviceState',e.transportFailure ? '本地服务暂不可达，等待恢复' : '本地服务已连接，状态读取失败：' + e.message);
      text('processState','状态未核实');
    } finally { state.statusPending=false; updateMode(); }
  }
  function connectEvents() { if(!state.paired || state.socket && [WebSocket.CONNECTING,WebSocket.OPEN].includes(state.socket.readyState)) return; clearTimeout(state.retry); const ws=new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/api/v1/events'); state.socket=ws; ws.addEventListener('message', () => { refreshStatus(); if($('logsDialog').open) refreshLogs(); }); ws.addEventListener('close', () => { if(state.socket===ws) state.socket=null; if(state.paired) state.retry=setTimeout(connectEvents,3000); }); ws.addEventListener('error', () => ws.close()); }
  let connecting = false;
  async function establishSession() {
    const meta = document.querySelector('meta[name="coop-local-pairing"]');
    let code = meta?.content;
    meta?.remove();
    try { const session = await api('/session'); if (session.csrf) return session; } catch(e) { if(e.status !== 401) throw e; }
    if (!code || code === '__COOP_LOCAL_PAIRING__') {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 15000);
      try {
        const response = await fetch('/', {credentials:'same-origin', cache:'no-store', signal:controller.signal});
        if(!response.ok) throw new Error('本地启动服务暂不可用，请重新运行对应系统的模块启动文件。');
        const documentCopy = new DOMParser().parseFromString(await response.text(), 'text/html');
        code = documentCopy.querySelector('meta[name="coop-local-pairing"]')?.content;
      } catch(e) {
        if(e.name === 'AbortError') throw new Error('连接本地启动服务超时，正在等待重试。');
        if(e instanceof TypeError) throw new Error('本地启动服务连接中断，请重新点击对应系统的模块启动文件后刷新页面。');
        throw e;
      } finally { clearTimeout(timer); }
    }
    if(!code || code === '__COOP_LOCAL_PAIRING__') throw new Error('自动连接暂未完成，请重新运行对应系统的模块启动文件。');
    return api('/session', {code});
  }
  async function init() {
    if (location.protocol === 'file:') { state.forcedPreview = true; text('serviceState','离线界面预览：未启动本地服务'); text('installSummary','将 coop 放入游戏 mods 后运行对应系统入口，即可使用游戏自带 Java'); $('pairPanel').hidden = true; refreshFields(); updateMode(); return; }
    if(connecting) return;
    connecting = true; refreshFields(); updateMode();
    try {
      const session = await establishSession();
      if(!session.csrf) throw new Error('本地服务未返回有效会话。');
      state.csrf = session.csrf; state.paired = true; $('pairPanel').hidden = true;
      text('serviceState','本地启动服务已自动连接');
      const identity=await api('/bridge-identity');
      if(identity.bridgeVersion) text('launcherVersion',identity.bridgeVersion);
      let detectionError = null;
      if(!state.forcedPreview) { text('installSummary','正在从模组位置自动识别游戏目录…'); try { await api('/game/detect', {path:''}, {timeout:120000}); } catch(e) { detectionError = e; } }
      await refreshStatus();
      if(state.status?.game?.installed && !state.statusError && !state.configError) { await verify(); }
      connectEvents();
      if(detectionError) { text('installSummary',detectionError.message); toast(detectionError.message); }
    } catch(e) { if(e.status===401 || !state.paired) { state.paired=false; state.csrf=''; } state.statusError=e.message; state.serviceUnavailable=!!e.transportFailure; text('serviceState',e.transportFailure ? '本地服务暂不可达，等待恢复' : '本地服务读取失败：' + e.message); }
    finally { connecting = false; updateMode(); }
  }
  document.addEventListener('visibilitychange', () => { if(!document.hidden) refreshStatus(); }); window.addEventListener('focus', refreshStatus); setInterval(() => { if(!document.hidden) { if(!state.paired) init(); else refreshStatus(); if($('logsDialog').open) refreshLogs(); fetchWorldWait(); } },5000); init();
})();
