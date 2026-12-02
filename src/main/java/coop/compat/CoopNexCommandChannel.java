package coop.compat;

import coop.config.CoopNexVersions;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.*;
import coop.session.*;
import java.util.*;
import java.util.function.*;
import static coop.compat.CoopNexCommandLedger.*;

/** Lease-checked request/approval channel. Saved requests retry only under the current campaign and lease. */
public final class CoopNexCommandChannel {
    public static final String PENDING="coop.nex.pendingCommands.v1",SCOPE="coop.nex.pendingScope.v1";
    private final CoopMessageTransport service;private final CoopSessionState session;private final LongSupplier clock;
    private final BooleanSupplier active,enabled;private final Supplier<SectorAPI> sectors;
    private final BiFunction<SectorAPI,Map<String,Object>,CoopNexNativeCommands> factory;
    private SectorAPI sector;private Map<String,Object> data;private CoopNexCommandLedger ledger;private CoopNexNativeCommands nativeCommands;
    private List<Offer> offers=List.of();private List<Receipt> receipts=List.of();
    private final Map<String, List<Offer>> peerOffers = new HashMap<>();
    private String problem="等待联机与受支持的 Nexerelin 版本就绪",lease="";private long nextRefresh,lastViewSeq=-1;
    private CoopNexEventJournal eventJournal;
    private Boolean journalHost;
    private final CoopNexTerminalCapture terminalCapture=new CoopNexTerminalCapture();
    private final Map<String,Long> eventCursors=new HashMap<>();
    private String eventProblem="";
    public CoopNexCommandChannel(CoopNetService service,CoopSessionState session,LongSupplier clock,BooleanSupplier active) {
        this((CoopMessageTransport) service, session, clock, active);
    }

    public CoopNexCommandChannel(CoopMessageTransport service,CoopSessionState session,LongSupplier clock,BooleanSupplier active) {
        this(service,session,clock,active,Global::getSector,()->{
            if(Global.getSettings()==null)return false;var status=CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
            return status.enabled()&&status.dependenciesPresent()&&CoopNexVersions.supports(status.nexerelin().version());
        },(s,d)->new CoopNexNativeCommands(()->s,d));
    }
    public CoopNexCommandChannel(CoopNetService service,CoopSessionState session,LongSupplier clock,BooleanSupplier active,Supplier<SectorAPI> sectors,BooleanSupplier enabled,BiFunction<SectorAPI,Map<String,Object>,CoopNexNativeCommands> factory) {
        this((CoopMessageTransport) service, session, clock, active, sectors, enabled, factory);
    }

    public CoopNexCommandChannel(CoopMessageTransport service,CoopSessionState session,LongSupplier clock,BooleanSupplier active,Supplier<SectorAPI> sectors,BooleanSupplier enabled,BiFunction<SectorAPI,Map<String,Object>,CoopNexNativeCommands> factory){this.service=service;this.session=session;this.clock=clock;this.active=active;this.sectors=sectors;this.enabled=enabled;this.factory=factory;}
    public boolean host(){return session.role()==CoopConnectionRole.HOST;}
    public String problem(){return problem+(eventProblem.isEmpty()?"":(problem.isEmpty()?"":"；")+eventProblem);}
    public List<Offer> offers(){return offers;}
    public List<Receipt> receipts(){return ledger!=null&&host()?ledger.view(null):receipts;}
    public List<CoopNexEventJournal.Event> events(){return eventJournal==null?List.of():eventJournal.events();}
    public String playerName(String owner){if(owner.equals(session.localPlayerId()))return host()?"主机":"你";return session.peerRegistry().find(owner).map(CoopPeerSessionRegistry.PeerSnapshot::name).orElse("玩家");}
    private boolean available(){
        if(!active.getAsBoolean()||!enabled.getAsBoolean()||sectors.get()==null||sectors.get().getPersistentData()==null){offers=List.of();receipts=List.of();problem="等待联机与受支持的 Nexerelin 版本就绪";return false;}
        SectorAPI current=sectors.get();
        if(current!=sector){
            Map<String,Object> newData=current.getPersistentData();
            CoopNexCommandLedger newLedger=new CoopNexCommandLedger(newData);
            CoopNexNativeCommands newCommands=factory.apply(current,newData);
            newCommands.setProtectedAssets(()->{Set<String> ids=new HashSet<>();for(Receipt r:newLedger.view(null))if(r.status()==Status.WAITING||r.status()==Status.RUNNING||r.status()==Status.UNCERTAIN)ids.add(r.offer().asset());return ids;});
            // Commit the sector binding only after both saved stores validate. A failed load
            // must never leave the previous campaign's executor attached to the new sector.
            data=newData;ledger=newLedger;nativeCommands=newCommands;sector=current;
            eventJournal=null;journalHost=null;eventCursors.clear();eventProblem="";
            offers=List.of();receipts=List.of();peerOffers.clear();nextRefresh=0;
        }
        if(!host()) {
            String scope=String.valueOf(data.getOrDefault(coop.seed.CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"<unknown-campaign>"));Object old=data.get(SCOPE);
            if(old!=null&&!scope.equals(old)){data.put("coop.nex.archivedPending.v1",json(Map.of("scope",String.valueOf(old),"requests",pending())));data.put(PENDING,"{}");if(data.containsKey(CoopNexEventJournal.GUEST_KEY)){data.put("coop.nex.archivedEvents.v1",data.remove(CoopNexEventJournal.GUEST_KEY));}eventJournal=null;offers=List.of();receipts=List.of();nextRefresh=0;problem="战役身份已变化，旧请求已归档并停止重发";}
            data.put(SCOPE,scope);
        }
        if(eventJournal==null||!Objects.equals(journalHost,host())){eventJournal=new CoopNexEventJournal(data,host());journalHost=host();eventCursors.clear();}
        String currentLease=String.valueOf(session.sessionId())+":"+session.peerSessionId();if(!currentLease.equals(lease)){lease=currentLease;lastViewSeq=-1;offers=List.of();receipts=List.of();peerOffers.clear();eventCursors.clear();nextRefresh=0;}
        return true;
    }
    private boolean ready(String player){return session.peerRegistry().find(player).map(p->p.status()==CoopPeerSessionRegistry.Status.CONNECTED&&p.handshakeValidated()&&p.seedLocked()&&Objects.equals(p.sessionId(),session.sessionId())&&service.isPeerConnected(player)).orElse(false);}
    private String hostLease(String owner){return String.valueOf(session.sessionId())+":"+session.peerRegistry().peerSessionId(owner);}
    private Map<String,Object> pending(){Object raw=data.get(PENDING);if(raw==null)return new LinkedHashMap<>();if(!(raw instanceof String s))throw new IllegalStateException("invalid pending requests");Map<String,Object> map=CoopJson.parseObject(s);if(map.size()>8)throw new IllegalStateException("pending cap");for(var e:map.entrySet()){text(e.getKey(),160);text((String)e.getValue(),160);}return new LinkedHashMap<>(map);}
    private void send(String player,String kind,Map<String,Object> body){service.sendToPeerIfConnected(player,CoopMessages.nexCommand(session.sessionId(),service.nextSeq(),clock.getAsLong(),kind,json(body)));}
    private void receipt(String owner,Receipt r){if(ready(owner))send(owner,"RECEIPT",Map.of("lease",hostLease(owner),"receipt",r.data()));}
    public void tick(){
        try{
            if(!available()||clock.getAsLong()<nextRefresh)return;nextRefresh=clock.getAsLong()+3000;
            if(host()){
                try{offers=nativeCommands.catalogue().stream().filter(o->!ledger.assetUncertain(o.asset())).toList();problem="";}
                catch(Exception|LinkageError ex){offers=List.of();problem="无法读取原生菜单："+ex.getClass().getSimpleName();}
                try{terminalCapture.capture(sector,eventJournal);}catch(Exception|LinkageError ex){eventProblem="结束事件采集暂停："+ex.getClass().getSimpleName()+"；已有记录继续补发";}
                peerOffers.keySet().removeIf(owner -> !ready(owner));
                for (var peer : session.peerRegistry().snapshot()) {
                    String owner = peer.playerId();
                    if (!ready(owner)) continue;
                    try {
                        peerOffers.put(owner, nativeCommands.guestCatalogue(owner, offers).stream()
                                .filter(offer -> !ledger.assetUncertain(offer.asset())).toList());
                    } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                        peerOffers.put(owner, offers.stream().filter(offer -> !offer.action().startsWith("ALLIANCE_")).toList());
                    }
                    sendView(owner);
                    sendEvents(owner);
                }
            }else if(session.peerSessionId()!=null&&session.remotePlayerId()!=null&&service.isPeerConnected(session.remotePlayerId())){
                acknowledgeEvents();
                for(var entry:pending().entrySet())send(session.remotePlayerId(),"REQUEST",Map.of("lease",lease,"id",entry.getKey(),"offer",entry.getValue()));
            }
        }catch(Exception|LinkageError ex){offers=List.of();problem="势力操作等待恢复："+ex.getClass().getSimpleName();}
    }
    private void sendEvents(String owner){
        String key=hostLease(owner);long cursor=eventCursors.getOrDefault(key,0L);
        if(cursor>eventJournal.cursor()){eventProblem="本机事件存档落后于客机，请核对存档";return;}
        Map<String,Object> page=new LinkedHashMap<>(eventJournal.page(cursor));page.put("lease",key);
        send(owner,"EVENTS",page);
    }
    private void acknowledgeEvents(){send(session.remotePlayerId(),"EVENT_ACK",Map.of("lease",lease,"stream",eventJournal.stream(),"cursor",eventJournal.cursor(),"token",eventJournal.stream().isEmpty()?"":eventJournal.token(eventJournal.cursor())));}
    private void sendView(String owner){
        List<Receipt> own=new ArrayList<>(ledger.view(owner));own.sort(Comparator.comparingInt((Receipt r)->r.status()==Status.WAITING||r.status()==Status.RUNNING?0:1).thenComparing(Comparator.comparingLong(Receipt::revision).reversed()));
        if(own.size()>48)own=new ArrayList<>(own.subList(0,48));List<Offer> menu=new ArrayList<>(peerOffers.getOrDefault(owner, List.of()));
        while(true){Map<String,Object> body=Map.of("lease",hostLease(owner),"offers",menu.stream().map(Offer::data).toList(),"receipts",own.stream().map(Receipt::data).toList(),"problem",problem());
            if(json(body).getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=88*1024){send(owner,"VIEW",body);return;}
            if(!menu.isEmpty())menu.remove(menu.size()-1);else if(!own.isEmpty()&&own.get(own.size()-1).status()!=Status.WAITING&&own.get(own.size()-1).status()!=Status.RUNNING)own.remove(own.size()-1);else throw new IllegalStateException("view cap");}
    }
    public void handle(CoopMessages.Message message){
        try{
            if(!available()||message.type()!=CoopMessages.Type.NEX_COMMAND||!Objects.equals(message.sessionId(),session.sessionId()))return;
            Map<String,Object> envelope=CoopJson.parseObject(message.payloadJson());String kind=str(envelope,"kind"),body=(String)envelope.get("body");
            if(body==null||body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>96*1024)return;
            Map<String,Object> value=CoopJson.parseObject(body);String owner=message.senderId();
            if(host()) {
                if(!ready(owner)||!hostLease(owner).equals(str(value,"lease")))return;
                if("EVENT_ACK".equals(kind)){
                    long cursor=number(value,"cursor");
                    if(cursor==0&&str(value,"stream").isEmpty()&&str(value,"token").isEmpty()){
                        Long previous=eventCursors.put(hostLease(owner),0L);if(previous==null||previous.longValue()!=0L)nextRefresh=0;return;
                    }
                    if(!eventJournal.validCursor(str(value,"stream"),cursor,str(value,"token"))){eventProblem="玩家事件检查点与主机存档不一致，请核对存档";return;}
                    Long previous=eventCursors.put(hostLease(owner),cursor);if(previous==null||previous.longValue()!=cursor)nextRefresh=0;
                    return;
                }
                if(!"REQUEST".equals(kind))return;
                String id=text(str(value,"id"),160),offerId=text(str(value,"offer"),160);Receipt old=ledger.find(owner,id);
                if(old!=null){if(old.offer().id().equals(offerId))receipt(owner,old);return;}
                Offer offer=peerOffers.getOrDefault(owner, List.of()).stream().filter(o->o.id().equals(offerId)).findFirst().orElse(null);
                if(offer==null){send(owner,"STALE",Map.of("id",id,"lease",hostLease(owner)));return;}
                receipt(owner,ledger.submit(owner,id,offer));
            }else {
                if(!Objects.equals(owner,session.remotePlayerId())||!lease.equals(str(value,"lease"))||message.seq()<=lastViewSeq)return;
                if("EVENTS".equals(kind)){
                    try{eventJournal.receive(value);eventProblem="";acknowledgeEvents();}
                    catch(RuntimeException ex){eventProblem="事件补发等待核对："+ex.getMessage();throw ex;}
                }
                else if("VIEW".equals(kind)){
                    if(!(value.get("offers") instanceof List<?> menu)||menu.size()>128||!(value.get("receipts") instanceof List<?> rows)||rows.size()>128)throw new IllegalArgumentException("view cap");
                    List<Offer> parsed=menu.stream().map(o->Offer.from(map(o))).toList();if(parsed.stream().map(Offer::id).distinct().count()!=parsed.size())throw new IllegalArgumentException("duplicate menu");
                    List<Receipt> parsedRows=rows.stream().map(o->Receipt.from(map(o))).toList();for(Receipt r:parsedRows)checkOwn(r);
                    offers=parsed;receipts=parsedRows;for(Receipt r:receipts)ack(r);problem=str(value,"problem");
                }else if("RECEIPT".equals(kind)){Receipt r=Receipt.from(map(value.get("receipt")));checkOwn(r);List<Receipt> rows=new ArrayList<>(receipts);rows.removeIf(x->x.id().equals(r.id()));rows.add(r);while(rows.size()>128)rows.remove(0);receipts=List.copyOf(rows);ack(r);}
                else if("STALE".equals(kind)){Map<String,Object> p=pending();p.remove(text(str(value,"id"),160));data.put(PENDING,json(p));problem="原生状态已变化，请刷新后重新请求";}
                else return;lastViewSeq=message.seq();
            }
        }catch(Exception|LinkageError ex){problem="已拒绝无效势力操作消息："+ex.getClass().getSimpleName();}
    }
    private void checkOwn(Receipt r){if(!r.owner().equals(session.localPlayerId()))throw new IllegalArgumentException("foreign receipt");}
    private void ack(Receipt r){if(r.status()!=Status.WAITING&&r.status()!=Status.RUNNING){Map<String,Object> p=pending();p.remove(r.id());data.put(PENDING,json(p));}}
    public void request(String offerId){
        if(!available())return;Offer offer=offers.stream().filter(o->o.id().equals(offerId)).findFirst().orElseThrow();String id=UUID.randomUUID().toString();
        if(host()){ledger.submit(session.localPlayerId(),id,offer);decide(session.localPlayerId(),id,true);}
        else{Map<String,Object> p=pending();if(p.size()>=8)throw new IllegalStateException("最多八个待确认请求");p.put(id,offerId);data.put(PENDING,json(p));}nextRefresh=0;
    }
    public void decide(String owner,String id,boolean approve){
        if(!available()||!host())return;if(!owner.equals(session.localPlayerId())&&!ready(owner)){problem="玩家离线，等待恢复后再确认";return;}
        if(Global.getCombatEngine()!=null){problem="战斗中暂缓势力操作";return;}
        Receipt r=ledger.decide(owner,id,approve,offer->nativeCommands.executeFor(owner,session.localPlayerId(),offer));receipt(owner,r);nextRefresh=0;
    }
    public void reviewed(String owner,String id){if(available()&&host()){receipt(owner,ledger.reviewed(owner,id));nextRefresh=0;}}
}
