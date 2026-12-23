package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.net.*;
import coop.seed.CoopWorldIdentityRegistry;
import coop.session.*;
import coop.testing.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Stream;
import org.json.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;

/** Actual 110 entry points only. Records complete ordered native effects/queries and message
 * envelopes; the same compiled fixture runs against old and candidate packaged production JARs. */
class CoopWorldReceiveEquivalence311Test {
    @BeforeEach void settings() { Global.setSettings(ApiProxies.whiteSettings()); CoopWorldIdentityRegistry.invalidate(); }
    @AfterEach void cleanup() { Global.setSector(null); CoopWorldIdentityRegistry.invalidate(); }

    @TestFactory Stream<DynamicTest> consumePermissionsLedgerAndRecovery() {
        List<DynamicTest> tests=new ArrayList<>();
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST)) {
            for(var kind:List.of("SALVAGE","EXPLORE","CONSUME","CONSTRUCT","PARLEY"))
                for(String mode:List.of("normal","not-consumed","no-hyperspace","plain-collision","coop-id","remove-fails"))
                    tests.add(test("consume/"+role+"/"+kind+"/"+mode,()->{
                        Rig r=new Rig(role,mode); boolean consumed=!mode.equals("not-consumed");
                        String id=mode.equals("coop-id")?"coop-target":"target";
                        r.track(id); r.trace.clear();r.receive(id,kind,consumed,"","guest-player");
                        String first=r.result(id,kind); r.receive(id,kind,consumed,"","guest-player");
                        assertEquals(consumed?1:0,r.salvages);assertFalse(r.rep.replayGuard().isReplaying());
                        int expected=consumed&&!Set.of("no-hyperspace","plain-collision","remove-fails").contains(mode)?1:0;
                        assertEquals(expected,r.removed.size());
                        assertFalse(r.tracked().contains(id));
                        assertEquals(role==CoopConnectionRole.HOST?2:0,r.net.sent.size());
                        emit("consume/"+role+"/"+kind+"/"+mode,new JSONArray().put(first).put(r.result(id,kind)));
                    }));
            for(String mode:List.of("stats-fails","stats-clears-ledger","stats-drops-sector","stats-resets-session",
                    "remove-changes-role","remove-resets-session","missing-entity","no-sector"))
                tests.add(test("effects/"+role+"/"+mode,()->{
                    Rig r=new Rig(role,mode);r.track("target");r.trace.clear();
                    r.receive("target","CONSUME",true,"","guest-player");
                    assertFalse(r.rep.replayGuard().isReplaying()); assertEquals(1,r.salvages);
                    assertFalse(r.tracked().contains("target"));
                    if(Set.of("stats-drops-sector","no-sector","missing-entity").contains(mode))assertTrue(r.removed.isEmpty());
                    if(mode.equals("stats-resets-session")||mode.equals("remove-resets-session")||mode.equals("remove-changes-role"))assertTrue(r.net.sent.isEmpty());
                    emit("effects/"+role+"/"+mode,r.result("target","CONSUME"));
                }));
        }
        return tests.stream();
    }

    @TestFactory Stream<DynamicTest> typedNativeDeltaApplications() {
        List<DynamicTest> tests=new ArrayList<>();
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST)) {
            for(String mode:List.of("normal","already","blank-state","missing-entity","no-entity-memory","set-fails"))
                tests.add(test("objective/"+role+"/"+mode,()->{
                    Rig r=new Rig(role,mode);if(mode.equals("already"))r.owner="pirates";
                    r.trace.clear();r.receive("target","OBJECTIVE_OWNERSHIP",false,mode.equals("blank-state")?" ":"pirates","guest-player");
                    assertEquals(Set.of("normal","already","no-entity-memory").contains(mode)?"pirates":"hegemony",r.owner);
                    assertFalse(r.rep.replayGuard().isReplaying());emit("objective/"+role+"/"+mode,r.result("target","OBJECTIVE_OWNERSHIP"));
                }));
            for(String mode:List.of("normal","already","FULL","invalid","missing-entity","set-fails"))
                tests.add(test("survey/"+role+"/"+mode,()->{
                    Rig r=new Rig(role,mode);if(mode.equals("already"))r.survey=MarketAPI.SurveyLevel.FULL;
                    r.trace.clear();r.receive("target","SURVEY",false,mode.equals("invalid")?"UNKNOWN":mode.equals("FULL")?"FULL":"PRELIMINARY","guest-player");
                    MarketAPI.SurveyLevel expected=mode.equals("already")||mode.equals("FULL")?MarketAPI.SurveyLevel.FULL
                        :Set.of("invalid","missing-entity","set-fails").contains(mode)?MarketAPI.SurveyLevel.NONE:MarketAPI.SurveyLevel.PRELIMINARY;
                    assertEquals(expected,r.survey);emit("survey/"+role+"/"+mode,r.result("target","SURVEY"));
                }));
            for(String mode:List.of("normal","already","false","missing-entity","no-market-memory"))
                tests.add(test("ruins/"+role+"/"+mode,()->{
                    Rig r=new Rig(role,mode);if(mode.equals("already"))r.marketMemory.values.put(CoopSkeletonMutationWatcher.RUINS_EXPLORED_FLAG,true);
                    r.trace.clear();r.receive("target","RUINS_EXPLORED",false,mode.equals("false")?"false":"true","guest-player");
                    assertEquals(Set.of("normal","already").contains(mode),Boolean.TRUE.equals(r.marketMemory.values.get(CoopSkeletonMutationWatcher.RUINS_EXPLORED_FLAG)));
                    emit("ruins/"+role+"/"+mode,r.result("target","RUINS_EXPLORED"));
                }));
            for(int bits=0;bits<16;bits++) {
                final int flags=bits;
                tests.add(test("gate/"+role+"/flags-"+flags,()->{
                    // Guests report the local scan only. Global switches are host publications.
                    Rig r=new Rig(role,"normal");r.trace.clear();r.gate(flags);
                    assertEquals((flags&1)!=0,Boolean.TRUE.equals(r.entityMemory.values.get(GateEntityPlugin.GATE_SCANNED)));
                    assertEquals(role==CoopConnectionRole.GUEST && (flags&2)!=0,Boolean.TRUE.equals(r.sectorMemory.values.get(GateEntityPlugin.GATES_ACTIVE)));
                    assertEquals(role==CoopConnectionRole.GUEST && (flags&4)!=0,Boolean.TRUE.equals(r.sectorMemory.values.get(GateEntityPlugin.PLAYER_CAN_USE_GATES)));
                    assertEquals(role==CoopConnectionRole.GUEST && (flags&8)!=0,Boolean.TRUE.equals(r.sectorMemory.values.get(GateEntityPlugin.CAN_SCAN_GATES)));
                    emit("gate/"+role+"/flags-"+flags,r.result("target","GATE_ACTIVATED"));
                }));
            }
            for(String mode:List.of("already","missing-entity","no-sector-memory","no-entity-memory","notify-fails","sector-set-fails","gate-set-fails","second-memory-null"))
                tests.add(test("gate/"+role+"/"+mode,()->{
                    Rig r=new Rig(role,mode);
                    if(mode.equals("already")){r.entityMemory.values.put(GateEntityPlugin.GATE_SCANNED,true);r.sectorMemory.values.put(GateEntityPlugin.GATES_ACTIVE,true);r.sectorMemory.values.put(GateEntityPlugin.PLAYER_CAN_USE_GATES,true);r.sectorMemory.values.put(GateEntityPlugin.CAN_SCAN_GATES,true);}
                    r.trace.clear();r.gate(15);
                    assertFalse(r.rep.replayGuard().isReplaying());
                    if(mode.equals("notify-fails"))assertTrue(Boolean.TRUE.equals(r.entityMemory.values.get(GateEntityPlugin.GATE_SCANNED)));
                    if(mode.equals("missing-entity"))assertEquals(role==CoopConnectionRole.GUEST,Boolean.TRUE.equals(r.sectorMemory.values.get(GateEntityPlugin.GATES_ACTIVE)));
                    emit("gate/"+role+"/"+mode,r.result("target","GATE_ACTIVATED"));
                }));
            for(String kind:List.of("DECIV","COMMISSION","STORAGE_UNLOCK","SPAWN"))
                for(String mode:List.of("normal","duplicate","no-sector","native-fails"))
                    tests.add(test("special/"+role+"/"+kind+"/"+mode,()->{
                        Rig r=new Rig(role,mode);String state=switch(kind){case "DECIV"->"true#17";case "COMMISSION"->"hegemony";case "SPAWN"->new CoopWorldEntitySpawn("new-pod","cargo_pods","hyperspace",2,3,4,5,Map.of()).encode();default->"true";};
                        String target=kind.equals("SPAWN")?"new-pod":kind.equals("COMMISSION")?CoopCommissionSync.ENTITY_ID:"target";
                        r.trace.clear();r.receive(target,kind,false,state,"guest-player");
                        if(mode.equals("duplicate"))r.receive(target,kind,false,state,"guest-player");
                        if(role==CoopConnectionRole.HOST&&Set.of("DECIV","COMMISSION").contains(kind)) {
                            assertNull(r.rep.worldLedger().latestState(CoopWorldDelta.Kind.valueOf(kind),target));assertTrue(r.net.sent.isEmpty());
                        }
                        if(kind.equals("STORAGE_UNLOCK")&&!Set.of("no-sector","native-fails").contains(mode))assertEquals(true,r.persistent.get(CoopStorageUnlock.flagKey("target")));
                        if(kind.equals("COMMISSION")&&role==CoopConnectionRole.GUEST&&!Set.of("no-sector","native-fails").contains(mode))assertEquals("hegemony",r.characterMemory.values.get(CoopCommissionSync.MEMORY_KEY));
                        assertFalse(r.rep.replayGuard().isReplaying());if(kind.equals("SPAWN")&&!Set.of("no-sector","native-fails").contains(mode)){assertEquals(new Vector2f(2,3),r.positions.get("spawn-native"));assertEquals(new Vector2f(4,5),r.velocities.get("spawn-native"));}
                        emit("special/"+role+"/"+kind+"/"+mode,r.result(target,kind));
                    }));
        }
        return tests.stream();
    }

    @TestFactory Stream<DynamicTest> threeAndFourPlayerReportsRemainOrderedAndIdempotent() { return threeAndFourPlayerReportsRemainOrderedAndIdempotent(4); }
    @TestFactory Stream<DynamicTest> smallWorld() { return threeAndFourPlayerReportsRemainOrderedAndIdempotent(3); }
    private Stream<DynamicTest> threeAndFourPlayerReportsRemainOrderedAndIdempotent(int max) {
        var tests=new ArrayList<DynamicTest>();
        for(int players=2;players<=max;players++) {
            final int count=players;
            tests.add(test("multiplayer/"+count,()->{
                Rig r=new Rig(CoopConnectionRole.HOST,"normal");
                for(int i=2;i<count;i++){String id="guest-"+i;r.session.peerRegistry().register(new CoopPlayerInfo(id,"G"+i));r.session.peerRegistry().markHandshakeValidated(id,"session-a");r.session.peerRegistry().recordSeedLock(id,123,"seed-a","fingerprint-a");}
                for(int i=1;i<count;i++){String id="salvage-"+i;r.entities.put(id,r.entity(id));r.track(id);}
                r.trace.clear();
                for(int i=1;i<count;i++)r.receive("salvage-"+i,"CONSUME",true,"",i==1?"guest-player":"guest-"+i);
                for(int i=count-1;i>=1;i--)r.receive("salvage-"+i,"CONSUME",true,"",i==1?"guest-player":"guest-"+i);
                assertEquals(count-1,r.salvages);assertEquals(count-1,r.removed.size());assertEquals(2*(count-1),r.net.sent.size());
                assertEquals(count-1,r.session.peerRegistry().size());emit("multiplayer/"+count,r.result("salvage-1","CONSUME"));
            }));
        }
        return tests.stream();
    }

    static DynamicTest test(String id,Checked action){return DynamicTest.dynamicTest(id,action::run);}
    interface Checked{void run() throws Exception;}
    static final class Rig {
        final List<String> trace=new ArrayList<>();final String mode;
        final Mem sectorMemory=new Mem("sector-memory"),entityMemory=new Mem("entity-memory"),marketMemory=new Mem("market-memory"),characterMemory=new Mem("character-memory");
        final Map<String,Object> persistent=new LinkedHashMap<>();final Map<String,SectorEntityToken> entities=new LinkedHashMap<>();
        final Map<String,Vector2f> positions=new LinkedHashMap<>(),velocities=new LinkedHashMap<>();final Map<String,Object> settings=new LinkedHashMap<>();
        final List<String> removed=new ArrayList<>();final Net net;final CoopSessionState session;final CoopCampaignReplicator rep;
        SectorAPI sector;LocationAPI location;int salvages;int memoryReads;long time=1000;String owner="hegemony";MarketAPI.SurveyLevel survey=MarketAPI.SurveyLevel.NONE;
        Rig(CoopConnectionRole role,String mode) {
            this.mode=mode;net=new Net(role,trace);session=role==CoopConnectionRole.HOST?TestSessions.activeHostSession():TestSessions.activeGuestSession();
            location=api(LocationAPI.class,"hyperspace",trace,(n,a)->switch(n){
                case "getId"->"hyperspace";case "getAllEntities"->new ArrayList<>(entities.values());
                case "removeEntity"->{if(mode.equals("remove-fails"))throw new IllegalStateException("native-remove");removed.add(((SectorEntityToken)a[0]).getId());if(mode.equals("remove-changes-role"))net.role=CoopConnectionRole.GUEST;if(mode.equals("remove-resets-session"))session.reset();yield null;}
                case "addCustomEntity"->{if(mode.equals("native-fails"))throw new IllegalStateException("native-create");var e=entity("spawn-native");entities.put("spawn-native",e);yield e;}
                default->null;});
            var economy=api(EconomyAPI.class,"economy",trace,(n,a)->{if(mode.equals("native-fails"))throw new IllegalStateException("native-economy");return null;});
            var character=api(CharacterDataAPI.class,"character",trace,(n,a)->n.equals("getMemoryWithoutUpdate")?characterMemory.proxy:null);
            sector=api(SectorAPI.class,"sector",trace,(n,a)->switch(n){
                case "getMemoryWithoutUpdate","getMemory"->mode.equals("no-sector-memory")?null:sectorMemory.proxy;
                case "getHyperspace"->mode.equals("no-hyperspace")?null:location;
                case "getEntityById"->mode.equals("missing-entity")?null:entities.get((String)a[0]);
                case "getAllLocations"->mode.equals("missing-entity")?List.of():List.of(location);
                case "getStarSystems"->List.of();case "getEconomy"->economy;
                case "getCharacterData"->mode.equals("native-fails")?null:character;
                case "getPersistentData"->{if(mode.equals("native-fails"))throw new IllegalStateException("native-persistent");yield persistent;}
                default->null;});
            entities.put("target",entity("target"));
            if(mode.equals("coop-id"))entityMemory.values.put(CoopWorldEntitySpawn.COOP_ENTITY_TAG,"coop-target");
            Global.setSector(mode.equals("no-sector")?null:sector);
            rep=new CoopCampaignReplicator(net,session,()->{trace.add("clock="+time);return time;});
            rep.setStatsSink(new CoopCampaignReplicator.StatsSink(){public void onTrade(String p,String m,long c){}public void onMissionClaimed(String p){}public void onColonyFounded(String p){}public void onSalvageConsumed(){
                trace.add("stats.salvage");salvages++;
                switch(mode){case "stats-fails"->throw new IllegalStateException("stats-write");case "stats-clears-ledger"->rep.worldLedger().clear();case "stats-drops-sector"->Global.setSector(null);case "stats-resets-session"->session.reset();}
            }});
        }
        void gate(int bits){receive("target","GATE_ACTIVATED",false,CoopSkeletonMutationWatcher.encodeGateState((bits&1)!=0,(bits&2)!=0,(bits&4)!=0,(bits&8)!=0),"guest-player");}
        void receive(String id,String kind,boolean consumed,String state,String actor) {
            var m=CoopMessages.worldDelta("session-a",17,900,id,kind,consumed,state,actor);
            m=new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),m.payloadJson(),actor);
            assertTrue(rep.handle(m));
        }
        @SuppressWarnings("unchecked")
        Set<String> tracked() {
            try {
                var source = (Object) rep;
                Field baseline;
                try {
                    baseline = CoopCampaignReplicator.class.getDeclaredField("trackedSalvageables");
                } catch (NoSuchFieldException movedToWatcher) {
                    Field watcher = CoopCampaignReplicator.class.getDeclaredField("localWorld");
                    watcher.setAccessible(true);
                    source = watcher.get(rep);
                    baseline = source.getClass().getDeclaredField("tracked");
                }
                baseline.setAccessible(true);
                return (Set<String>) baseline.get(source);
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(ex);
            }
        }
        void track(String id){tracked().add(id);}
        SectorEntityToken entity(String id) {
            Vector2f position=new Vector2f(),velocity=new Vector2f();positions.put(id,position);velocities.put(id,velocity);
            var market=api(MarketAPI.class,"market-"+id,trace,(n,a)->switch(n){
                case "getId"->"market-"+id;case "getSurveyLevel"->survey;
                case "setSurveyLevel"->{if(mode.equals("set-fails"))throw new IllegalStateException("native-survey");survey=(MarketAPI.SurveyLevel)a[0];yield null;}
                case "getConditions"->List.of();case "getMemoryWithoutUpdate","getMemory"->mode.equals("no-market-memory")?null:marketMemory.proxy;
                default->null;});
            var plugin=api(CustomCampaignEntityPlugin.class,"plugin-"+id,trace,(n,a)->{if(mode.equals("notify-fails")&&n.equals("advance"))throw new IllegalStateException("native-notify");return null;});
            Class<? extends SectorEntityToken> type=mode.equals("plain-collision")?SectorEntityToken.class:CustomCampaignEntityAPI.class;
            return api(type,"entity-"+id,trace,(n,a)->switch(n){
                case "getId"->id;case "hasTag"->false;case "getContainingLocation"->location;
                case "getMemoryWithoutUpdate","getMemory"->{memoryReads++;yield mode.equals("no-entity-memory")||mode.equals("second-memory-null")&&memoryReads>=3?null:entityMemory.proxy;}
                case "getMarket"->market;case "getFaction"->api(FactionAPI.class,"faction-"+owner,trace,(x,b)->x.equals("getId")?owner:null);
                case "setFaction"->{if(mode.equals("set-fails"))throw new IllegalStateException("native-faction");owner=(String)a[0];yield null;}
                case "getCustomPlugin"->plugin;case "getLocation"->position;case "getVelocity"->velocity;
                case "setSensorProfile","setDiscoverable","setDiscoveryXP"->{settings.put(id+":"+n,a[0]);yield null;}
                default->null;});
        }
        String result(String id,String kind) {
            JSONArray data=new JSONArray();
            for(var e:persistent.entrySet()) {
                Object value=e.getValue();
                if(value instanceof GateEntityPlugin.GateData gates){JSONArray scanned=new JSONArray();for(var gate:gates.scanned)scanned.put(gate.toString());value=scanned;}
                data.put(new JSONArray().put(e.getKey()).put(value));
            }
            return new JSONArray().put(new JSONArray(trace)).put(messages(net.sent)).put(new JSONArray(removed)).put(owner).put(survey.name())
                .put(new JSONObject(sectorMemory.values).toString()).put(new JSONObject(entityMemory.values).toString())
                .put(new JSONObject(marketMemory.values).toString()).put(new JSONObject(characterMemory.values).toString())
                .put(data).put(positions.toString()).put(velocities.toString()).put(new JSONObject(settings).toString()).put(salvages).put(rep.worldLedger().isConsumed(id)).put(nullable(rep.worldLedger().latestState(CoopWorldDelta.Kind.valueOf(kind),id)))
                .put(new JSONArray(new TreeSet<>(tracked()))).put(rep.replayGuard().isReplaying()).put(nullable(session.sessionId())).toString();
        }
        final class Mem {
            final Map<String,Object> values=new LinkedHashMap<>();final MemoryAPI proxy;
            Mem(String label){proxy=api(MemoryAPI.class,label,trace,(n,a)->switch(n){
                case "get"->values.get((String)a[0]);case "contains"->values.containsKey((String)a[0]);case "getBoolean"->Boolean.TRUE.equals(values.get((String)a[0]));
                case "getInt"->values.get((String)a[0]) instanceof Number number?number.intValue():0;
                case "set"->{if(mode.equals("sector-set-fails")&&label.equals("sector-memory")||mode.equals("gate-set-fails")&&label.equals("entity-memory"))throw new IllegalStateException(label+"-set");values.put((String)a[0],a[1]);yield null;}
                case "unset"->{values.remove((String)a[0]);yield null;}default->null;});}
        }
    }
    static final class Net extends RecordingNetService {
        CoopConnectionRole role;final List<String> trace;
        Net(CoopConnectionRole role,List<String> trace){super(role,3);this.role=role;this.trace=trace;}
        @Override public CoopConnectionRole role(){if(trace!=null)trace.add("net.role="+role);return role;}
        @Override public long nextSeq(){long v=super.nextSeq();trace.add("net.seq="+v);return v;}
        @Override public void send(CoopMessages.Message m){trace.add("net.send="+message(m));super.send(m);}
    }
    interface Call{Object invoke(String name,Object[] args);}
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,String label,List<String> trace,Call call){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
        if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "toString"->label;case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->null;};
        trace.add(label+"."+m.getName()+"("+(a==null?"":Arrays.toString(a))+")");Object result=call.invoke(m.getName(),a);return result==null&&m.getReturnType().isPrimitive()?ProxyDefaults.defaultValue(m.getReturnType()):result;
    });}
    static JSONArray messages(List<CoopMessages.Message> messages){JSONArray out=new JSONArray();messages.forEach(m->out.put(message(m)));return out;}
    static JSONArray message(CoopMessages.Message m){return new JSONArray().put(m.type().name()).put(nullable(m.sessionId())).put(m.seq()).put(m.sentAtMillis()).put(nullable(m.senderId())).put(m.payloadJson());}
    static Object nullable(Object value){return value==null?JSONObject.NULL:value;}
    static void emit(String id,Object value){System.out.println("COOP_EQUIVALENCE world311/"+id+" "+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8)));}
}
