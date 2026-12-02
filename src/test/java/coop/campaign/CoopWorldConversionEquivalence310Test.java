package coop.campaign;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.events.OfficerManagerEvent;
import coop.net.*;
import coop.seed.CoopWorldIdentityRegistry;
import coop.testing.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.function.BiFunction;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Existing 109 entries only. Ordered reads, writes, partial failures and complete messages are
 * emitted for separate-JVM comparison; no candidate helper or normalized trace is used. */
class CoopWorldConversionEquivalence310Test {
    @BeforeAll static void shipFixture() throws Exception {
        CoopMarketApplyEquivalence309Test.temporary=Files.createTempDirectory("coop-world310-prism");
        CoopMarketApplyEquivalence309Test.prismFixture();
    }
    @BeforeEach void settings() { Global.setSettings(ApiProxies.whiteSettings()); }
    @AfterEach void cleanup() {
        Global.setSector(null); Global.setFactory(null); Global.setSettings(null);
        CoopWorldIdentityRegistry.invalidate();
    }

    @TestFactory List<DynamicTest> worldCaptureDiffEmissionKeepsGroupOrderAndFailureCutoff() {
        var tests=new ArrayList<DynamicTest>();
        for(var role:List.of(CoopConnectionRole.HOST,CoopConnectionRole.GUEST))
            for(String mode:List.of("changed","throttled","null-location","no-sector","send-1","send-2","send-3","send-4")) {
                String id="capture/"+role+"/"+mode;
                tests.add(DynamicTest.dynamicTest(id,()->{
                    var rig=new WorldRig(role);rig.poll();rig.trace.clear();rig.net.sent.clear();
                    rig.owner="pirates";rig.level=MarketAPI.SurveyLevel.FULL;rig.ruins=true;rig.scanned=true;rig.time+=CoopCampaignReplicator.SKELETON_POLL_INTERVAL_MILLIS;
                    if(mode.equals("throttled"))rig.time-=CoopCampaignReplicator.SKELETON_POLL_INTERVAL_MILLIS-1;
                    if(mode.equals("null-location"))rig.nullLocation=true;
                    if(mode.equals("no-sector"))Global.setSector(null);
                    if(mode.startsWith("send-"))rig.net.failAt=Integer.parseInt(mode.substring(5));
                    rig.poll();String first=rig.result();
                    rig.net.failAt=0;rig.time+=CoopCampaignReplicator.SKELETON_POLL_INTERVAL_MILLIS;rig.poll();
                    assertFalse(rig.rep.replayGuard().isReplaying());
                    emit(id,"first="+first+"\nretry="+rig.result());
                }));
            }
        return tests;
    }

    @TestFactory List<DynamicTest> personBuildRetainsEmptyPolicySetterOrderSkillsAndPartialFailure() {
        var tests=new ArrayList<DynamicTest>();
        for(var role:CoopPersonDetail.Role.values())
            for(String mode:List.of("full","empty","mixed","no-stats","no-memory","setter-fails","skill-fails","bad-gender")) {
                String id="person/"+role+"/"+mode;
                tests.add(DynamicTest.dynamicTest(id,()->{
                    var rig=new PersonRig(mode);var rep=replicator(CoopConnectionRole.GUEST,new RecordingNetService(CoopConnectionRole.GUEST));
                    var skills=new LinkedHashMap<String,Float>();skills.put("navigation",1f);skills.put("helmsmanship",2f);
                    String text=mode.equals("empty")?"":"field";
                    var detail=new CoopPersonDetail("person-310","Kira","Han",mode.equals("bad-gender")?"UNKNOWN":"FEMALE",text,
                        mode.equals("mixed")?"":text,text,mode.equals("mixed")?"":text,text,5,1234L,role,3000,600,2,70f,skills);
                    Object person=invoke(rep,"buildPerson",new Class<?>[]{CoopPersonDetail.class},detail);
                    assertEquals(!Set.of("setter-fails","skill-fails").contains(mode)&&!(role==CoopPersonDetail.Role.MERC&&mode.equals("no-memory")),person!=null);
                    emit(id,"returned="+(person!=null)+"\ntrace="+rig.trace+"\nstate="+rig.state+"\nmemory="+rig.memory);
                }));
            }
        return tests;
    }

    @TestFactory List<DynamicTest> personCaptureKeepsNullFilteringAndNativeGetterTiming() {
        var tests=new ArrayList<DynamicTest>();
        for(String mode:List.of("officer","merc","admin","missing-entry","blank-id","null-id","null-name","null-stats","invalid-skill","skills-fail"))
            tests.add(DynamicTest.dynamicTest(mode,()->{
                var trace=new ArrayList<String>();
                var memory=api(MemoryAPI.class,"capture-memory",trace,(n,a)->switch(n){case "is"->mode.equals("merc");case "contains"->true;case "getInt"->2;default->null;});
                var skillSpec=api(SkillSpecAPI.class,"skill-spec",trace,(n,a)->n.equals("getId")?"navigation":null);
                var skill=api(MutableCharacterStatsAPI.SkillLevelAPI.class,"skill",trace,(n,a)->switch(n){case "getSkill"->skillSpec;case "getLevel"->2f;default->null;});
                var stats=api(MutableCharacterStatsAPI.class,"capture-stats",trace,(n,a)->switch(n){
                    case "getSkillsCopy"->{if(mode.equals("skills-fail"))throw new IllegalStateException("skills-read");yield mode.equals("invalid-skill")?Arrays.asList(null,skill):List.of(skill);}
                    case "getLevel"->4;case "getXP"->1234L;default->null;});
                var faction=api(FactionAPI.class,"capture-faction",trace,(n,a)->n.equals("getId")?"independent":null);
                var personality=api(PersonalityAPI.class,"capture-personality",trace,(n,a)->n.equals("getId")?"steady":null);
                var person=api(PersonAPI.class,"capture-person",trace,(n,a)->switch(n){
                    case "getId"->mode.equals("null-id")?null:mode.equals("blank-id")?" ":"person";
                    case "getName"->mode.equals("null-name")?null:new FullName("Kira","Han",FullName.Gender.FEMALE);
                    case "getGender"->FullName.Gender.FEMALE;case "getMemoryWithoutUpdate"->memory;
                    case "getStats"->mode.equals("null-stats")?null:stats;
                    case "getPortraitSprite"->"portrait";case "getRankId"->"captain";case "getPostId"->"officer";
                    case "getFaction"->faction;case "getPersonalityAPI"->personality;default->null;});
                var entry=new OfficerManagerEvent.AvailableOfficer(person,"market",3000,600);entry.timeRemaining=70f;
                var listeners=ApiProxies.listenerManager(new ArrayList<>());
                Global.setSector(api(SectorAPI.class,"capture-sector",trace,(n,a)->n.equals("getListenerManager")?listeners:null));
                var manager=new CaptureManager(trace,entry,mode);
                var rep=replicator(CoopConnectionRole.HOST,new RecordingNetService(CoopConnectionRole.HOST));
                trace.clear();var detail=(CoopPersonDetail)invoke(rep,"capturePersonDetail",new Class<?>[]{OfficerManagerEvent.class,PersonAPI.class},manager,person);
                assertEquals(!Set.of("missing-entry","blank-id","null-id","skills-fail").contains(mode),detail!=null);
                emit("capture-person/"+mode,"detail="+(detail==null?"null":detail.encode())+"\ntrace="+trace);
            }));
        return tests;
    }

    static final class CaptureManager extends OfficerManagerEvent {
        final List<String> trace;final AvailableOfficer entry;final String mode;
        CaptureManager(List<String> trace,AvailableOfficer entry,String mode){this.trace=trace;this.entry=entry;this.mode=mode;}
        @Override public AvailableOfficer getOfficer(String id){trace.add("manager.getOfficer("+id+")");return mode.equals("admin")||mode.equals("missing-entry")?null:entry;}
        @Override public AvailableOfficer getAdmin(String id){trace.add("manager.getAdmin("+id+")");return mode.equals("admin")?entry:null;}
    }

    @TestFactory List<DynamicTest> storageCoordinatorKeepsNativeReadsIdentityAndRemovalBeforeRebuild() {
        var tests=new ArrayList<DynamicTest>();
        for(String mode:List.of("kept","missing","changed","duplicate-listing","two-local-one-id","unmatched-first","get-id-changing","get-id-throws","remove-throws","build-throws"))
            tests.add(DynamicTest.dynamicTest(mode,()->{
                var rig=new CoopMarketApplyEquivalence309Test.Rig(Submarkets.SUBMARKET_STORAGE);
                var originals=new ArrayList<FleetMemberAPI>();originals.add(rig.hulls.get(0).member);
                if(mode.equals("two-local-one-id")){rig.hulls.add(rig.new Hull("existing",.7f));originals.add(rig.hulls.get(1).member);}
                var listings=new ArrayList<CoopMarketSync.StockItem>();
                if(mode.equals("unmatched-first")||mode.equals("get-id-changing"))listings.add(ship("other",rig.detail("other",.7f)));
                if(!mode.equals("missing"))listings.add(ship("existing",rig.detail("existing",mode.equals("changed")?.9f:.7f)));
                if(mode.equals("duplicate-listing"))listings.add(ship("existing",rig.detail("existing",.3f)));
                if(mode.equals("build-throws")){listings.clear();listings.add(ship("new",rig.detail("new",.9f)));rig.fail="factory.createFleetMember";}
                final int[] idReads={0};var members=new ArrayList<FleetMemberAPI>();
                for(var original:originals)members.add((FleetMemberAPI)Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),new Class<?>[]{FleetMemberAPI.class},(p,m,a)->{
                    if(m.getName().equals("getId")){
                        rig.trace.add("wrapped.getId("+(++idReads[0])+")");
                        if(mode.equals("get-id-throws"))throw new IllegalStateException("id-read");
                        if(mode.equals("get-id-changing"))return idReads[0]==1?"unrelated":"existing";
                    }
                    if(m.getName().equals("toString"))return "wrapped-hull";
                    if(m.getName().equals("hashCode"))return System.identityHashCode(p);
                    if(m.getName().equals("equals"))return p==a[0];
                    try{return m.invoke(original,a);}catch(InvocationTargetException error){throw error.getCause();}
                }));
                var roster=api(FleetDataAPI.class,"wrapped-roster",rig.trace,(n,a)->switch(n){
                    case "getMembersListCopy"->new ArrayList<>(members);
                    case "removeFleetMember"->{if(mode.equals("remove-throws"))throw new IllegalStateException("remove");members.remove(a[0]);yield null;}
                    case "addFleetMember"->{members.add((FleetMemberAPI)a[0]);yield null;}default->null;});
                var cargo=api(CargoAPI.class,"wrapped-cargo",rig.trace,(n,a)->n.equals("getMothballedShips")?roster:null);
                rig.trace.clear();String error="";
                try{invoke(rig.replicator,"reconcileStoredHulls",new Class<?>[]{CargoAPI.class,List.class,String.class},cargo,listings,"market");}
                catch(IllegalStateException failure){error=failure.getMessage();}
                boolean originalKept=!members.isEmpty()&&Proxy.isProxyClass(members.get(0).getClass())&&members.get(0).toString().equals("wrapped-hull");
                if(mode.equals("kept"))assertTrue(originalKept);
                if(mode.equals("missing"))assertTrue(members.isEmpty());
                emit("storage/"+mode,"error="+error+"\noriginalKept="+originalKept+"\nidReads="+idReads[0]+"\nmembers="+members+"\ntrace="+rig.trace+"\nreplay="+rig.replicator.replayGuard().isReplaying());
            }));
        return tests;
    }

    static CoopMarketSync.StockItem ship(String id,String detail){return new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.SHIP,id,1,0,detail);}
    static Object invoke(Object target,String name,Class<?>[] types,Object...args)throws Exception{
        try{return coop.testing.OwnedState.invoke(target,name,types,args);}
        catch(Throwable error){if(error instanceof Exception failure)throw failure;throw new AssertionError(error);}
    }
    static CoopCampaignReplicator replicator(CoopConnectionRole role,RecordingNetService net){return new CoopCampaignReplicator(net,role==CoopConnectionRole.HOST?TestSessions.activeHostSession():TestSessions.activeGuestSession(),()->5000L);}
    static void emit(String id,String data){System.out.println("COOP_EQUIVALENCE world310/"+id+" "+Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8)));}
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,String label,List<String> trace,BiFunction<String,Object[],Object> body){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,args)->{
            Object[] a=args==null?new Object[0]:args;
            if(m.getName().equals("toString"))return label;
            if(m.getName().equals("equals"))return p==a[0];
            if(m.getName().equals("hashCode"))return System.identityHashCode(p);
            var values=new ArrayList<String>();
            for(Object value:a)values.add(value instanceof FullName name?"name:"+name.getFirst()+"/"+name.getLast()+"/"+name.getGender():String.valueOf(value));
            trace.add(label+"."+m.getName()+"("+String.join(",",values)+")");
            Object result=body.apply(m.getName(),a);return result==null?ProxyDefaults.defaultValue(m.getReturnType()):result;
        });
    }

    static final class PersonRig {
        final List<String> trace=new ArrayList<>();final Map<String,Object> state=new LinkedHashMap<>(),memory=new LinkedHashMap<>();
        PersonRig(String mode){
            var mem=api(MemoryAPI.class,"person-memory",trace,(n,a)->switch(n){case "set"->{memory.put((String)a[0],a[1]);yield null;}default->null;});
            var stats=api(MutableCharacterStatsAPI.class,"person-stats",trace,(n,a)->{
                if(n.equals("setSkillLevel")&&mode.equals("skill-fails"))throw new IllegalStateException("skill-failed");
                if(n.startsWith("set"))state.put(n+(n.equals("setSkillLevel")?"/"+a[0]:""),Arrays.toString(a));return null;});
            var person=api(PersonAPI.class,"person",trace,(n,a)->{
                if(n.equals("setRankId")&&mode.equals("setter-fails"))throw new IllegalStateException("rank-failed");
                if(n.startsWith("set")){state.put(n,n.equals("setName")?((FullName)a[0]).getFirst()+"/"+((FullName)a[0]).getLast()+"/"+((FullName)a[0]).getGender():Arrays.toString(a));return null;}
                return switch(n){case "getStats"->mode.equals("no-stats")?null:stats;case "getMemoryWithoutUpdate"->mode.equals("no-memory")?null:mem;default->null;};});
            Global.setFactory(api(FactoryAPI.class,"factory",trace,(n,a)->n.equals("createPerson")?person:null));
        }
    }

    static final class WorldNet extends RecordingNetService {
        final List<String> trace;int failAt,attempts;
        WorldNet(CoopConnectionRole role,List<String> trace){super(role);this.trace=trace;}
        @Override public void send(CoopMessages.Message message){trace.add("send/"+CoopMarketApplyEquivalence309Test.wire(message));if(++attempts==failAt)throw new IllegalStateException("send-failed:"+failAt);super.send(message);}
    }
    static final class WorldRig {
        final List<String> trace=new ArrayList<>();final WorldNet net;final CoopCampaignReplicator rep;
        String owner="hegemony";MarketAPI.SurveyLevel level=MarketAPI.SurveyLevel.SEEN;boolean ruins,scanned,nullLocation;long time=10000;
        WorldRig(CoopConnectionRole role){
            net=new WorldNet(role,trace);rep=new CoopCampaignReplicator(net,role==CoopConnectionRole.HOST?TestSessions.activeHostSession():TestSessions.activeGuestSession(),()->time);
            var sectorMem=memory("sector-memory",()->false);
            var objective=api(SectorEntityToken.class,"objective",trace,(n,a)->switch(n){case "getId"->"relay";case "getFaction"->api(FactionAPI.class,"owner",trace,(x,b)->x.equals("getId")?owner:null);case "getMemoryWithoutUpdate"->memory("objective-memory",()->false);default->null;});
            var market=api(MarketAPI.class,"planet-market",trace,(n,a)->switch(n){case "getSurveyLevel"->level;case "hasCondition"->true;case "getMemoryWithoutUpdate"->memory("ruins-memory",()->ruins);default->null;});
            var planet=api(PlanetAPI.class,"planet",trace,(n,a)->switch(n){case "getId"->"planet";case "getMarket"->market;default->null;});
            var gate=api(SectorEntityToken.class,"gate",trace,(n,a)->switch(n){case "getId"->"gate";case "getMemoryWithoutUpdate"->memory("gate-memory",()->scanned);default->null;});
            var location=api(LocationAPI.class,"location",trace,(n,a)->switch(n){case "getEntitiesWithTag"->a[0].equals("objective")?List.of(objective):List.of(gate);case "getPlanets"->List.of(planet);default->null;});
            Global.setSector(api(SectorAPI.class,"sector",trace,(n,a)->switch(n){case "getMemoryWithoutUpdate"->sectorMem;case "getAllLocations"->nullLocation?Arrays.asList(null,location):List.of(location);default->null;}));
            CoopWorldIdentityRegistry.invalidate();
        }
        MemoryAPI memory(String label,java.util.function.BooleanSupplier value){return api(MemoryAPI.class,label,trace,(n,a)->n.equals("getBoolean")?value.getAsBoolean():null);}
        void poll()throws Exception{invoke(rep,"tickSkeletonMutations",new Class<?>[]{});}
        String result()throws Exception{
            var field=CoopCampaignReplicator.class.getDeclaredField("skeletonWatcher");field.setAccessible(true);var watcher=(CoopSkeletonMutationWatcher)field.get(rep);
            return "trace="+trace+"\nmessages="+net.sent.stream().map(CoopMarketApplyEquivalence309Test::wire).toList()+"\nbaseline="+List.of(String.valueOf(watcher.objectiveOwner("relay")),String.valueOf(watcher.surveyLevel("planet")),String.valueOf(watcher.ruinsExplored("planet")),String.valueOf(watcher.gateState("gate")));
        }
    }
}
