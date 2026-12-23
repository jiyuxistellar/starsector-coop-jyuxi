package coop.net;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import coop.combat.*;
import coop.interaction.CoopInteractionGate;
import coop.session.CoopSessionState;
import coop.testing.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.json.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Same fixture and complete ordered observations run against the frozen 109 and new JARs. */
class CoopNetReceiveEquivalence310Test {
    @TestFactory Stream<DynamicTest> ownerLossApplication() {
        var cases = List.of("legacy", "legacy-duplicate", "shared", "shared-duplicate", "other-owner",
                "pre-session", "malformed", "combat-defer", "screen-defer", "null-sector-defer",
                "pending-15", "pending-16", "pending-replace", "intent-failure", "receipt-failure",
                "fleet-exception", "fleet-failed-write", "unknown-member", "uncertain-intent",
                "receipt-cap", "intent-cap", "completed-intents", "persisted-receipt", "null-settings");
        return cases.stream().map(id -> DynamicTest.dynamicTest(id, () -> {
            try (var r = new Rig(CoopConnectionRole.GUEST)) {
                boolean shared = !id.startsWith("legacy");
                String ledger = shared ? "shared:round:guest-player" : "legacy-round";
                var outcome = new CoopAllyBattleOutcome(id.equals("other-owner") ? "other-player" : "guest-player",
                        List.of(id.equals("unknown-member") ? "missing" : "x"),
                        List.of(new CoopAllyBattleOutcome.Survivor("y", .4f, .3f)));
                var message = CoopMessages.allyBattleResult("session-a", 9, 1000, ledger, "host-player", outcome);
                switch (id) {
                    case "pre-session" -> r.session.reset();
                    case "malformed" -> message = new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,
                            "session-a", 9, 1000, "{}", "host-player");
                    case "combat-defer" -> r.state = GameState.COMBAT;
                    case "screen-defer" -> r.blocked = true;
                    case "null-sector-defer" -> Global.setSector(null);
                    case "null-settings" -> Global.setSettings(null);
                    case "intent-failure" -> r.disk.failPut = "coop.applyingSharedLoss:" + ledger;
                    case "receipt-failure" -> r.disk.failPut = "coop.appliedSharedLoss:" + ledger;
                    case "fleet-exception" -> r.fleetSupplierThrows = true;
                    case "fleet-failed-write" -> r.fleet.failRemove = true;
                    case "uncertain-intent" -> r.disk.put("coop.applyingSharedLoss:" + ledger, "unfinished");
                    case "persisted-receipt" -> r.disk.put("coop.appliedSharedLoss:" + ledger, true);
                    case "intent-cap", "completed-intents" -> {
                        for (int i=0; i<256; i++) {
                            r.disk.put("coop.applyingSharedLoss:shared:old"+i, "unfinished");
                            if (id.equals("completed-intents")) r.disk.put("coop.appliedSharedLoss:shared:old"+i, true);
                        }
                    }
                    case "receipt-cap" -> {
                        Map<String,SectorAPI> receipts = get(r.pump, "pendingSharedLossReceipts");
                        for(int i=0;i<256;i++) receipts.put("old"+i,r.sector);
                    }
                    case "pending-15", "pending-16", "pending-replace" -> {
                        Map<String,CoopMessages.Message> pending = get(r.pump, "pendingSharedAllyResults");
                        int count=id.equals("pending-15")?15:16;
                        for(int i=0;i<count;i++) pending.put("old"+i,message);
                        if(id.equals("pending-replace")) { pending.remove("old0"); pending.put(ledger,message); }
                        r.state=GameState.COMBAT;
                    }
                    default -> { }
                }
                r.trace.clear();
                invoke(r.pump,"handleAllyBattleResult",message);
                r.observe("first");
                if (id.endsWith("duplicate")) {
                    invoke(r.pump,"handleAllyBattleResult",message);
                    r.observe("duplicate");
                    assertEquals(1,r.fleet.removes,"duplicate loss cannot remove a second hull");
                }
                if (Set.of("combat-defer","screen-defer","null-sector-defer", "intent-failure", "receipt-failure",
                        "fleet-exception","fleet-failed-write").contains(id)) {
                    r.state=GameState.CAMPAIGN; r.blocked=false; r.disk.failPut="";
                    r.fleetSupplierThrows=false; r.fleet.failRemove=false; Global.setSector(r.sector);
                    r.clock.set(2200);
                    invoke(r.pump,"flushSharedAllyResults");
                    invoke(r.pump,"handleAllyBattleResult",message);
                    r.observe("retry");
                    if (!Set.of("fleet-exception","fleet-failed-write").contains(id))
                        assertEquals(1,r.fleet.removes,"receipt recovery must not repeat native deletion");
                }
                if (Set.of("other-owner","pre-session","malformed","uncertain-intent","intent-cap","receipt-cap","persisted-receipt").contains(id))
                    assertEquals(0,r.fleet.removes,"refused result cannot change the local fleet");
                emit("owner-loss/"+id,r.output);
            }
        }));
    }

    @TestFactory Stream<DynamicTest> combatDatagramReception() {
        var cases=new ArrayList<String>();
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))
            for(String mode:List.of("input","bad-input","frame","state","foreign-session","foreign-sender","mixed"))
                cases.add(role+"/"+mode);
        return cases.stream().map(id->DynamicTest.dynamicTest(id,()->{
            var parts=id.split("/");var role=CoopConnectionRole.valueOf(parts[0]);String mode=parts[1];
            try(var r=new Rig(role)) {
                String sender=role==CoopConnectionRole.HOST?"guest-player":"host-player";
                String input=new CoopCombatInputCommand("session-a","battle-a",sender,"lease-a",1,80,
                        "ship-a",1,0,-1,3,1,true,false,"").encodeBody();
                CoopMessages.Type type=switch(mode){case "input","bad-input"->CoopMessages.Type.COMBAT_INPUT;
                    case "frame"->CoopMessages.Type.COMBAT_AUTHORITY_FRAME;default->CoopMessages.Type.FLEET_SNAPSHOT;};
                String token=CoopMessages.wireToken(mode.equals("foreign-session")?"other-session":"session-a");
                String senderToken=CoopMessages.wireToken(mode.equals("foreign-sender")?"intruder":sender);
                String body=mode.equals("bad-input")?"broken input":mode.equals("input")?input:"opaque-frame";
                r.net.inboundDatagrams.add(CoopMessages.datagram(token,senderToken,type,
                        List.of(new CoopMessages.DatagramSection(1,100,0,body),new CoopMessages.DatagramSection(2,101,1,body))));
                if(mode.equals("mixed")) {
                    r.net.inboundDatagrams.add("malformed");
                    r.net.inboundDatagrams.add(CoopMessages.datagram(token,senderToken,CoopMessages.Type.COMBAT_INPUT,3,100,input));
                    r.net.inboundDatagrams.add(CoopMessages.datagram(token,senderToken,CoopMessages.Type.FLEET_SNAPSHOT,4,100,"later"));
                }
                r.trace.clear();invoke(r.pump,"drainCombatDatagrams");
                var inbox=get(r.pump,"datagramInbox");
                var deferred=(Collection<?>)get(inbox,"deferred");
                JSONArray output=new JSONArray().put(new JSONArray(r.trace)).put(new JSONArray(deferred));
                output.put(r.pump.datagramDecodeFailureCount()).put(r.pump.datagramSenderMismatchCount());
                output.put((Object)get(inbox,"overflowWarned"));
                output.put(new JSONArray(r.net.inboundDatagrams));output.put(messages(r.net.sent));
                if(mode.equals("foreign-session")||mode.equals("foreign-sender"))assertTrue(deferred.isEmpty());
                if(mode.equals("bad-input"))assertEquals(role==CoopConnectionRole.HOST?1:0,r.pump.datagramDecodeFailureCount());
                emit("combat-receive/"+id,output);
            }
        }));
    }

    @TestFactory Stream<DynamicTest> readyMultiplayerDatagramsReachTheirBattleQueues() {
        var cases=new ArrayList<DynamicTest>();
        for(int players:List.of(2,3,4))for(String mode:List.of("input","stale-lease","foreign-sender","frames","frames-reverse")) {
            cases.add(DynamicTest.dynamicTest(players+" players "+mode,()->{
                var role=mode.startsWith("frames")?CoopConnectionRole.GUEST:CoopConnectionRole.HOST;
                try(var r=new Rig(role)) {
                    var guests=new LinkedHashSet<String>();guests.add("guest-player");
                    for(int i=2;i<players;i++)guests.add("guest-"+i);
                    if(role==CoopConnectionRole.HOST) {
                        for(var player:guests)if(!player.equals("guest-player")) {
                            r.session.hostAcceptGuest(new coop.session.CoopPlayerInfo(player,player),3);
                            r.session.hostAcceptHandshakeForPeer(player);
                            r.session.peerRegistry().recordSeedLock(player,TestSessions.SEED,"seed-a","fingerprint-a");
                        }
                        r.session.recordSeedLock(TestSessions.SEED,"seed-a","fingerprint-a");
                        Map<String,Object> peers=get(r.session.peerRegistry(),"peers");
                        for(var player:guests) { set(peers.get(player),"peerSessionId","lease-"+player);r.net.connectedPeerIds.add(player); }
                    }
                    var transition=new CoopBattleTransition("session-a","transition-a","battle-a","host-player",guests,0);
                    transition.apply(CoopBattleTransition.Action.OFFER,"host-player","",0);
                    for(var player:guests)transition.apply(CoopBattleTransition.Action.ACCEPT,player,"",0);
                    transition.apply(CoopBattleTransition.Action.START,"host-player","",0);
                    for(var player:guests)transition.apply(CoopBattleTransition.Action.SCENE_READY,player,"",0);
                    transition.apply(CoopBattleTransition.Action.COMMIT,"host-player","",0);
                    var bridge=get(r.pump,"battleBridge");
                    set(bridge,"sharedBattleTransition",transition);set(bridge,"localBattleActive",true);
                    set(bridge,"sawCombatFrame",true);set(bridge,"localBattleSharesTransition",true);
                    assertEquals(CoopBattleTransition.Phase.ACTIVE,transition.phase());
                    var output=new JSONArray();r.trace.clear();
                    if(role==CoopConnectionRole.HOST) {
                        long seq=0;
                        for(var player:guests) {
                            var sections=new ArrayList<CoopMessages.DatagramSection>();
                            for(int i=0;i<2;i++) {
                                var command=new CoopCombatInputCommand("session-a","battle-a",player,
                                        mode.equals("stale-lease")?"stale-lease":"lease-"+player,++seq,80,
                                        new CoopBattleEntityId(player,"same-member").wireKey(),i==0?1:-1,0,0,3,-1,false,false,"");
                                sections.add(new CoopMessages.DatagramSection(seq,100,0,command.encodeBody()));
                            }
                            r.net.inboundDatagrams.add(CoopMessages.datagram(CoopMessages.wireToken("session-a"),
                                    CoopMessages.wireToken(mode.equals("foreign-sender")?"intruder":player),
                                    CoopMessages.Type.COMBAT_INPUT,sections));
                        }
                        invoke(r.pump,"drainCombatDatagrams");
                        var queue=(Collection<?>)get(bridge,"queuedCombatInputs");
                        assertEquals(mode.equals("input")?2*(players-1):0,queue.size());
                        output.put(new JSONArray(queue.stream().map(Object::toString).toList()));
                        output.put(r.pump.datagramSenderMismatchCount());
                    } else {
                        var entities=new ArrayList<CoopCombatAuthorityFrame.EntityState>();var random=new Random(310);
                        for(int i=0;i<32;i++)entities.add(new CoopCombatAuthorityFrame.EntityState(
                                new CoopBattleEntityId(i%2==0?"host-player":"guest-player","member-"+i+"-"+random.nextLong()).wireKey(),
                                i%2==0?"host-player":"guest-player",CoopSharedCombatFrame.EntityKind.SHIP,
                                CoopSharedCombatFrame.Side.FRIENDLY,"hull-"+i,"Ship "+random.nextLong(),
                                random.nextFloat()*2000,random.nextFloat()*2000,random.nextFloat()*100,random.nextFloat()*100,
                                random.nextFloat()*360,random.nextFloat()*20,.5f,.3f,false,false,CoopShieldType.NONE,0,0,0,true,"","",""));
                        var frame=new CoopCombatAuthorityFrame("session-a","battle-a","host-player",41,1234,entities,List.of(),List.of());
                        var packets=new ArrayList<>(CoopCombatAuthorityFrameTransfer.encodeDatagrams(frame,
                                CoopMessages.wireToken("session-a"),CoopMessages.wireToken("host-player"),1000));
                        assertTrue(packets.size()>1,"actual transfer must exercise fragment ordering");
                        if(mode.equals("frames-reverse"))Collections.reverse(packets);
                        output.put(new JSONArray(packets));
                        for(var packet:packets) {
                            r.net.inboundDatagrams.add(packet);invoke(r.pump,"drainCombatDatagrams");
                            var assembler=(CoopCombatAuthorityFrameAssembler)get(bridge,"authorityFrameAssembler");
                            var latest=(CoopCombatAuthorityFrame)get(bridge,"latestRemoteAuthorityFrame");
                            output.put(new JSONArray().put(assembler.pendingFrameCount()).put(assembler.completedFrameCount())
                                    .put(assembler.rejectedChunkCount()).put(latest==null?JSONObject.NULL:latest.encodeBody()));
                        }
                        var latest=(CoopCombatAuthorityFrame)get(bridge,"latestRemoteAuthorityFrame");
                        assertNotNull(latest);assertEquals(32,latest.entities().size());assertEquals(41,latest.authorityTick());
                        output.put((Object)get(bridge,"latestRemoteAuthorityReceivedAtMillis"));
                    }
                    output.put(new JSONArray(r.trace)).put(messages(r.net.sent)).put(r.pump.datagramDecodeFailureCount());
                    emit("ready-udp/"+players+"/"+mode,output);
                }
            }));
        }
        return cases.stream();
    }

    @TestFactory Stream<DynamicTest> combatSocketProofAndResultOrigins() {
        var cases=new ArrayList<DynamicTest>();
        for(var type:List.of(CoopMessages.Type.COMBAT_PAUSE,CoopMessages.Type.DELEGATED_BATTLE,
                CoopMessages.Type.COMBAT_SYNC,CoopMessages.Type.BATTLE_STATUS)) {
            for(int condition=0;condition<3;condition++) {
                int stage=condition;
                cases.add(DynamicTest.dynamicTest("socket-"+type+"-"+stage,()->{
                    try(var r=new Rig(CoopConnectionRole.HOST)) {
                        r.proof=stage==2;if(stage==0)r.session.reset();
                        r.trace.clear();
                        var packet=new CoopMessages.Message(type,"session-a",3,1000,"{}","guest-player");
                        String error="";
                        var dispatch=CoopNetPump.class.getDeclaredMethod("handleBattleMessage",CoopMessages.Message.class);
                        dispatch.setAccessible(true);
                        set(r.pump,"dispatchingConnectionGeneration",77L);
                        try{dispatch.invoke(r.pump,packet);}catch(Exception e){error=e.getClass().getName();}
                        var output=new JSONArray().put(new JSONArray(r.trace)).put(messages(r.net.sent)).put(error);
                        if(stage==0)assertEquals(0,r.proofCalls);
                        else assertEquals(type==CoopMessages.Type.BATTLE_STATUS?0:1,r.proofCalls);
                        emit("socket-proof/"+type+"-"+stage,output);
                    }
                }));
            }
        }
        for(String mode:List.of("valid","blank-sender","wrong-owner","foreign-session","unknown-peer","unready-peer","foreign-battle","legacy","legacy-multi")) {
            cases.add(DynamicTest.dynamicTest("result-origin-"+mode,()->{
                try(var r=new Rig(CoopConnectionRole.HOST)) {
                    String sender=mode.equals("blank-sender")?" ":mode.equals("unknown-peer")?"unknown":"guest-player";
                    String owner=mode.equals("wrong-owner")?"other-owner":sender.trim();
                    String sid=mode.equals("foreign-session")?"other-session":"session-a";
                    String battle=mode.startsWith("legacy")?"opaque":CoopBattleIdentity.createId(
                            mode.equals("foreign-battle")?"other-session":"session-a",owner.isEmpty()?"guest-player":owner,5);
                    if(mode.equals("legacy-multi"))r.capacity=3;
                    if(mode.equals("unready-peer"))r.session.peerRegistry().clear();
                    var packet=new CoopMessages.Message(CoopMessages.Type.BATTLE_RESULT,sid,3,1000,"{}",sender);
                    r.trace.clear();boolean accepted=(boolean)invoke(r.pump,"acceptsBattleResultOrigin",packet,battle,owner);
                    assertEquals(mode.equals("valid")||mode.equals("legacy"),accepted);
                    emit("result-origin/"+mode,new JSONArray().put(accepted).put(new JSONArray(r.trace)).put(messages(r.net.sent)));
                }
            }));
        }
        return cases.stream();
    }

    @TestFactory Stream<DynamicTest> interactionRecognitionAndRelease() {
        var cases=new ArrayList<String>();
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))
            for(String mode:List.of("empty","dialog","null-target","colony","old-to-new","old-to-empty","same","rejected","release-callback"))
                cases.add(role+"/"+mode);
        cases.add("HOST/shared");cases.add("HOST/shared-callback");
        return cases.stream().map(id->DynamicTest.dynamicTest(id,()->{
            var parts=id.split("/");var role=CoopConnectionRole.valueOf(parts[0]);String mode=parts[1];
            try(var r=new Rig(role)) {
                String old=Set.of("old-to-new","old-to-empty","same","release-callback","shared","shared-callback").contains(mode)?"old":null;
                if(old!=null) { set(r.pump,"localInteractionEntityId",old);r.gate.arbitrate(old,r.session.localPlayerId(),"Old"); }
                if(!Set.of("empty","old-to-empty").contains(mode))r.dialogOpen=true;
                r.targetId=mode.equals("same")?"old":"new";
                r.targetPresent=!mode.equals("null-target");
                r.tab=mode.equals("colony")?CoreUITabId.OUTPOSTS:null;
                if(mode.equals("rejected")){
                    Object tracker=get(r.pump,"rejectTracker");
                    invoke(tracker,"onRejected","new","host-player");
                }
                if(mode.startsWith("shared")) {
                    r.fleetTarget=true;r.plugin=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl();
                    var bridge=get(r.pump,"battleBridge");
                    set(bridge,"acceptedHostEntryDialog",r.dialog);set(bridge,"acceptedHostEntryTarget","new");
                }
                if(mode.equals("release-callback")||mode.equals("shared-callback"))r.onSend=()->set(r.pump,"localInteractionEntityId","changed-in-send");
                r.trace.clear();invoke(r.pump,"detectLocalInteraction",r.sector);
                var output=new JSONArray().put(new JSONArray(r.trace)).put(messages(r.net.sent));
                output.put(nullable(get(r.pump,"localInteractionEntityId")));
                output.put(claims(r.gate));output.put(r.dismisses);
                if(mode.equals("same"))assertTrue(r.net.sent.isEmpty());
                if(mode.equals("rejected")){assertTrue(r.net.sent.isEmpty());assertEquals(1,r.dismisses);}
                if(mode.equals("old-to-new"))assertEquals(CoopMessages.Type.INTERACTION_RELEASE,r.net.sent.get(0).type());
                emit("interaction-detect/"+id,output);
            }
        }));
    }

    static final class Rig implements AutoCloseable {
        final SettingsAPI oldSettings=Global.getSettings();final SectorAPI oldSector=Global.getSector();final FactoryAPI oldFactory=Global.getFactory();
        final List<String> trace=new ArrayList<>();final Disk disk=new Disk(trace);final Fleet fleet=new Fleet(trace);
        final AtomicLong clock=new AtomicLong(1000);final Net net;final CoopSessionState session;
        final SectorAPI sector;final CoopNetPump pump;final CoopInteractionGate gate;final JSONArray output=new JSONArray();
        GameState state=GameState.CAMPAIGN;boolean blocked,dialogOpen,targetPresent=true,fleetSupplierThrows;
        String targetId="new";CoreUITabId tab;int dismisses,proofCalls,capacity=1;Runnable onSend;boolean proof=true,fleetTarget;InteractionDialogPlugin plugin;InteractionDialogAPI dialog;
        Rig(CoopConnectionRole role)throws Exception {
            net=new Net(role,this);session=role==CoopConnectionRole.HOST?TestSessions.activeHostSession():TestSessions.activeGuestSession();session.releaseLobby();
            SectorEntityToken target=api(SectorEntityToken.class,(n,a)->{
                trace.add("target."+n);return switch(n){case "getId"->targetId;case "getName"->"Target "+targetId;default->null;};});
            CampaignFleetAPI targetFleet=api(CampaignFleetAPI.class,(n,a)->{
                trace.add("targetFleet."+n);return switch(n){case "getId"->targetId;case "getName"->"Target "+targetId;default->null;};});
            dialog=api(InteractionDialogAPI.class,(n,a)->{
                trace.add("dialog."+n);return switch(n){case "getInteractionTarget"->targetPresent?(fleetTarget?targetFleet:target):null;case "getPlugin"->plugin;
                    case "dismiss"->{dismisses++;yield null;} default->null;};});
            CampaignUIAPI ui=api(CampaignUIAPI.class,(n,a)->{
                trace.add("ui."+n+(n.equals("addMessage")?":"+a[0]:""));return switch(n){
                    case "getCurrentInteractionDialog"->dialogOpen?dialog:null;case "getCurrentCoreTab"->tab;
                    case "isShowingDialog"->blocked; default->null;};});
            FleetDataAPI emptyData=api(FleetDataAPI.class,(n,a)->n.equals("getMembersListCopy")?List.of():null);
            CampaignFleetAPI ownPlayer=api(CampaignFleetAPI.class,(n,a)->n.equals("getFleetData")?emptyData:null);
            Global.setFactory(api(FactoryAPI.class,(n,a)->null));
            sector=api(SectorAPI.class,(n,a)->{
                trace.add("sector."+n);return switch(n){case "getPersistentData"->disk;case "getCampaignUI"->ui;case "getPlayerFleet"->fleetTarget?ownPlayer:null;default->null;};});
            Global.setSettings(api(SettingsAPI.class,(n,a)->{
                if(n.equals("getCurrentState"))trace.add("settings.getCurrentState");
                return switch(n){case "getCurrentState"->state;case "getColor"->java.awt.Color.WHITE;default->null;};}));
            Global.setSector(sector);coop.ui.CoopHudNotice.clear();
            pump=new CoopNetPump(net,session,()->{trace.add("clock:"+clock.get());return clock.get();});
            pump.installAllyFleetOpsForTest(()->{trace.add("fleet.supplier");if(fleetSupplierThrows)throw new IllegalStateException("fleet unavailable");return fleet;});
            gate=get(pump,"interactionGate");trace.clear();
        }
        void observe(String label)throws Exception {
            var snapshot=new JSONArray().put(label).put(new JSONArray(trace));
            snapshot.put(new JSONArray(fleet.members.entrySet().stream().map(e->new JSONArray().put(e.getKey()).put(new JSONArray(e.getValue()))).toList()));
            snapshot.put(fleet.removes).put(fleet.finishes).put(disk.entries());
            snapshot.put(new JSONArray((Collection<?>)get(pump,"appliedAllyLedgerIds")));
            Map<String,CoopMessages.Message> pending=get(pump,"pendingSharedAllyResults");
            snapshot.put(new JSONArray(pending.entrySet().stream().map(e->new JSONArray().put(e.getKey()).put(message(e.getValue()))).toList()));
            Map<String,SectorAPI> receipts=get(pump,"pendingSharedLossReceipts");snapshot.put(new JSONArray(receipts.keySet()));
            snapshot.put((Object)get(pump,"nextSharedResultRetryAt")).put(messages(net.sent));
            snapshot.put(coop.ui.CoopHudNotice.current(1000));output.put(snapshot);
        }
        public void close(){pump.close();Global.setSector(oldSector);Global.setSettings(oldSettings);Global.setFactory(oldFactory);coop.ui.CoopHudNotice.clear();coop.ui.CoopSessionIntelFeed.uninstall();coop.fleet.CoopGuestMirrorHandle.clear();}
    }
    static final class Net extends RecordingNetService {
        final Rig rig;
        Net(CoopConnectionRole role,Rig rig){super(role);this.rig=rig;}
        @Override public boolean isPeerConnectionProven(long generation,String sender){rig.trace.add("net.proof:"+generation+":"+sender);rig.proofCalls++;return rig.proof;}
        @Override public int peerCapacity(){rig.trace.add("net.peerCapacity");return rig.capacity;}
        @Override public String pollDatagram(){rig.trace.add("net.pollDatagram");return super.pollDatagram();}
        @Override public void send(CoopMessages.Message message){rig.trace.add("net.send:"+message.type());super.send(message);if(rig.onSend!=null)rig.onSend.run();}
    }
    static final class Disk extends LinkedHashMap<String,Object> {
        final List<String> trace;String failPut="";
        Disk(List<String> trace){this.trace=trace;}
        @Override public Object get(Object key){trace.add("disk.get:"+key);return super.get(key);}
        @Override public boolean containsKey(Object key){trace.add("disk.contains:"+key);return super.containsKey(key);}
        @Override public Object put(String key,Object value){trace.add("disk.put:"+key+":"+value);if(key.equals(failPut))throw new IllegalStateException("write unavailable");return super.put(key,value);}
        @Override public Object remove(Object key){trace.add("disk.remove:"+key);return super.remove(key);}
        JSONArray entries(){return new JSONArray(super.entrySet().stream().map(e->new JSONArray().put(e.getKey()).put(e.getValue())).toList());}
    }
    static final class Fleet implements CoopAllyLossApplier.PlayerFleetOps {
        final List<String> trace;final Map<String,List<Float>> members=new LinkedHashMap<>();int removes,finishes;boolean failRemove;
        Fleet(List<String> trace){this.trace=trace;members.put("x",List.of(1f,.7f));members.put("y",List.of(.9f,.6f));}
        public List<String> memberIds(){trace.add("fleet.memberIds");return new ArrayList<>(members.keySet());}
        public String describe(String id){trace.add("fleet.describe:"+id);return id;}
        public float hullFraction(String id){trace.add("fleet.hull:"+id);return members.get(id).get(0);}
        public float cr(String id){trace.add("fleet.cr:"+id);return members.get(id).get(1);}
        public boolean remove(String id){trace.add("fleet.remove:"+id);if(failRemove)return false;removes++;return members.remove(id)!=null;}
        public boolean setHullFraction(String id,float value){trace.add("fleet.setHull:"+id+":"+value);members.put(id,List.of(value,members.get(id).get(1)));return true;}
        public boolean setCr(String id,float value){trace.add("fleet.setCr:"+id+":"+value);members.put(id,List.of(members.get(id).get(0),value));return true;}
        public void finish(){trace.add("fleet.finish");finishes++;}
    }
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,BiFunction<String,Object[],Object> body){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "equals"->p==a[0];case "hashCode"->System.identityHashCode(p);default->type.getSimpleName();};
            Object value=body.apply(m.getName(),a==null?new Object[0]:a);return value==null?ProxyDefaults.defaultValue(m.getReturnType()):value;
        });
    }
    @SuppressWarnings("unchecked") static <T>T get(Object target,String name)throws Exception{return (T)coop.testing.OwnedState.get(target,name);}
    static void set(Object target,String name,Object value){coop.testing.OwnedState.set(target,name,value);}
    static Object invoke(Object target,String name,Object...args)throws Exception {
        for(var m:target.getClass().getDeclaredMethods())if(m.getName().equals(name)&&m.getParameterCount()==args.length){m.setAccessible(true);try{return m.invoke(target,args);}catch(InvocationTargetException e){if(e.getCause() instanceof Exception x)throw x;throw e;}}
        throw new NoSuchMethodException(name);
    }
    static JSONArray claims(CoopInteractionGate gate){return new JSONArray(gate.claims().stream().map(c->new JSONArray().put(c.entityId()).put(c.playerId()).put(c.entityName()).put(c.hostSeq())).toList());}
    static Object nullable(Object value){return value==null?JSONObject.NULL:value;}
    static JSONArray message(CoopMessages.Message m){try{return new JSONArray().put(m.type().name()).put(nullable(m.sessionId())).put(m.seq()).put(m.sentAtMillis()).put(nullable(m.senderId())).put(canonical(new JSONObject(m.payloadJson())));}catch(JSONException e){throw new IllegalArgumentException(e);}}
    static JSONArray messages(Collection<CoopMessages.Message> ms){return new JSONArray(ms.stream().map(CoopNetReceiveEquivalence310Test::message).toList());}
    static Object canonical(Object value){if(value instanceof JSONObject o){JSONArray out=new JSONArray();keys(o).stream().sorted().forEach(k->out.put(new JSONArray().put(k).put(canonical(o.opt(k)))));return out;}if(value instanceof JSONArray a){JSONArray out=new JSONArray();for(int i=0;i<a.length();i++)out.put(canonical(a.opt(i)));return out;}return value;}
    static List<String> keys(JSONObject object){var result=new ArrayList<String>();for(var it=object.keys();it.hasNext();)result.add((String)it.next());return result;}
    static void emit(String id,Object value){System.out.println("COOP_EQUIVALENCE netpump310/"+id+" "+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));}
}
