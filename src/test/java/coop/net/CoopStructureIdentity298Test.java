package coop.net;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import coop.handshake.CoopChecksum;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.*;
import coop.session.*;
import coop.testing.RecordingNetService;
import coop.time.CoopTimeLock;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ProxyDefaults.defaultValue;

/** Finite production seed-lock comparison using independent live API worlds and actual messages.
 * The authenticated handshake/connection is a public session API boundary, not a real socket.
 * Real supplied-save fixtures retain only physical primitives, with no market/player/save graph.
 * Proposed root integration: currentSectorFingerprintSnapshot defaults to structureSnapshot;
 * legacy CoopSectorFingerprint.snapshot remains the full dynamic market diagnostic.
 */
class CoopStructureIdentity298Test {
    SectorAPI previousSector;SettingsAPI previousSettings;
    final List<End> opened=new ArrayList<>();
    @BeforeEach void setup(){previousSector=Global.getSector();previousSettings=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void restore(){for(var e:opened){e.world.use();e.pump.close();}Global.setSector(previousSector);Global.setSettings(previousSettings);coop.ui.CoopSessionIntelFeed.uninstall();}
    @FunctionalInterface interface Read {Object value(String method,Object[] args)throws Exception;}
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Read h){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            if(m.getName().equals("hashCode"))return System.identityHashCode(p);
            if(m.getName().equals("equals"))return p==a[0];
            if(m.getName().equals("toString"))return type.getSimpleName()+"-fixture";
            Object v=h.value(m.getName(),a==null?new Object[0]:a);return v==null?defaultValue(m.getReturnType()):v;
        });
    }
    /** The physical fixture now supplies actual parent/focus objects and verified system centers.
     * Dynamic markets remain explicit test inputs of this existing regression. */
    static final class World {
        final coop.testing.GraphWorld299.World graph;
        final JSONObject definition;final List<StarSystemAPI> systems;
        final Map<String,Object> saved=new LinkedHashMap<>();final SectorAPI sector;
        String seed="MN-2014524622338312087",faction="independent";int size=4;
        boolean colony,visited;float angle;
        World()throws Exception{this(minimal());}
        World(JSONObject data)throws Exception{
            graph=new coop.testing.GraphWorld299.World(data);definition=graph.definition;systems=graph.systems;
            var ordinary=api(MarketAPI.class,(m,a)->switch(m){case "getId"->"derinkuyu_market";case "getSize"->size;case "getFactionId"->faction;case "getStarSystem"->systems.get(0);default->null;});
            var promoted=api(MarketAPI.class,(m,a)->switch(m){case "getId"->"new_player_colony";case "getSize"->3;case "getFactionId"->"player";case "getStarSystem"->systems.get(0);default->null;});
            var economy=api(EconomyAPI.class,(m,a)->m.equals("getMarketsCopy")?(colony?new ArrayList<>(List.of(ordinary,promoted)):new ArrayList<>(List.of(ordinary))):null);
            sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},(p,m,a)->{
                if(m.getName().equals("getEconomy"))return economy;
                if(m.getName().equals("getPersistentData"))return saved;
                if(m.getName().equals("getSeedString"))return seed;
                try{return m.invoke(graph.sector,a);}catch(java.lang.reflect.InvocationTargetException ex){throw ex.getCause();}
            });
        }
        void use(){graph.faction=faction;graph.size=size;graph.colony=colony;graph.visited=visited;graph.angle=angle;Global.setSector(sector);}
        JSONObject firstBody()throws Exception{return definition.getJSONArray("systems").getJSONObject(0).getJSONArray("planets").getJSONObject(1);}
        String campaign(){return Objects.toString(saved.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID),"");}
        void campaign(String id){saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,id);}
        static JSONObject minimal()throws Exception{return coop.testing.GraphWorld299.minimal();}
    }
    static CoopSectorFingerprint.Snapshot identity(World w){w.use();return CoopSeedSync.currentSectorFingerprintSnapshot();}
    static JSONObject real(String alias)throws Exception{return coop.testing.GraphWorld299.fixture("S1-"+alias+"-current");}

    @TestFactory Collection<DynamicTest> ordinaryMarketStateDoesNotChangeTheSameGeneratedWorld(){
        var tests=new ArrayList<DynamicTest>();for(String field:List.of("faction","size","colony"))tests.add(DynamicTest.dynamicTest(field,()->{
            var host=new World();var guest=new World();
            switch(field){case "faction"->guest.faction="pirates";case "size"->guest.size=6;case "colony"->guest.colony=true;}
            assertNotEquals(CoopSectorFingerprint.snapshot(host.sector).fingerprint(),CoopSectorFingerprint.snapshot(guest.sector).fingerprint(),"legacy diagnostic must continue detecting actual dynamic state differences");
            var a=identity(host);var b=identity(guest);assertTrue(a.isAvailable()&&b.isAvailable());
            assertEquals(a.fingerprint(),b.fingerprint(),"normal market mutation must not reject the same physical world before the dynamic baseline can be reconciled");
        }));return tests;
    }
    @Test void actualThreeSavedWorldsRetainAll259SystemsAnd1095BodiesIncludingBothDeepSpaces()throws Exception{
        var h=new World(real("H"));var a=new World(real("A"));var b=new World(real("B"));a.faction="pirates";b.faction="pirates";
        assertEquals(259,h.systems.size());assertEquals(1095,h.systems.stream().mapToInt(s->s.getPlanets().size()).sum());
        assertEquals(2,h.systems.stream().filter(s->s.getId().equals("deep space")).count());
        var expected=identity(h);assertEquals(1354,expected.entryCount());
        assertEquals(expected.fingerprint(),identity(a).fingerprint());assertEquals(expected.fingerprint(),identity(b).fingerprint());
        h.systems.removeIf(s->s.getId().equals("deep space")&&s.getHyperspaceAnchor().getLocation().x<-50000);
        assertNotEquals(expected.fingerprint(),identity(h).fingerprint(),"same-id systems cannot collapse into one map slot");
    }
    @TestFactory Collection<DynamicTest> realPhysicalStructureChangesStillReject(){
        var tests=new ArrayList<DynamicTest>();for(String field:List.of("systemId","anchor","systemType","planetType","radius","focus","orbitRadius","period","missingPlanet"))tests.add(DynamicTest.dynamicTest(field,()->{
            var h=new World();var g=new World();var system=g.definition.getJSONArray("systems").getJSONObject(0);var body=g.firstBody();
            switch(field){
                case "systemId"->system.put("systemId","another-system");case "anchor"->system.getJSONArray("anchor").put(0,9000);
                case "systemType"->system.put("systemType","BINARY_FAR");
                case "planetType"->body.put("type","desert");case "radius"->body.put("radius",140);
                case "focus"->body.getJSONObject("orbit").put("focusId","another-star");case "orbitRadius"->body.getJSONObject("orbit").put("radius",6000);
                case "period"->body.getJSONObject("orbit").put("period",200);
                case "missingPlanet"->{
                    var onlyStar=new JSONArray().put(system.getJSONArray("planets").getJSONObject(0));
                    var replacement=new JSONObject(system.toString()).put("planets",onlyStar);
                    g=new World(new JSONObject().put("systems",new JSONArray().put(replacement)));
                }
            }
            assertNotEquals(identity(h).fingerprint(),identity(g).fingerprint(),"physical divergence remains a seed-lock rejection: "+field);
        }));return tests;
    }
    @Test void nativeBodyLabelsDoNotBecomeFalseTerrainDifferences()throws Exception{
        var h=new World();var g=new World();g.firstBody().put("id","different-native-label");
        assertEquals(identity(h).fingerprint(),identity(g).fingerprint(),"native generated IDs are labels, with physical divergence tested separately");
    }
    @Test void visitAngleAndCurrentLocationDoNotBecomeFalseTerrainDifferences()throws Exception{
        var h=new World();var g=new World();g.visited=true;g.angle=71.8f;
        assertEquals(identity(h).fingerprint(),identity(g).fingerprint());
    }
    @Test void legacyStoredDigestNeverMasksARealLiveBodyChange()throws Exception{
        var h=new World();var g=new World();h.saved.put(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT,"stale-legacy-hash");g.saved.put(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT,"stale-legacy-hash");
        g.firstBody().put("type","lava");assertNotEquals(identity(h).fingerprint(),identity(g).fingerprint());
    }
    @Test void identityDigestCanonicalAndCountComeFromTheSameSnapshot()throws Exception{
        var w=new World();var s=identity(w);assertEquals(3,s.entryCount());assertEquals(CoopChecksum.sha256Text(s.canonical()),s.fingerprint());assertEquals(s.canonical(),CoopSeedSync.currentSectorFingerprintCanonical());
    }

    record End(World world,RecordingNetService net,CoopSessionState state,CoopNetPump pump){}
    static CoopHandshakeManifest manifest(){return new CoopHandshakeManifest("0.98a-RC8","0.2.98","fixture",List.of());}
    End end(World w,CoopConnectionRole role,CoopSessionState state){
        w.use();var net=new RecordingNetService(role,3);var pump=new CoopNetPump(net,state,()->1000L,
                CoopStructureIdentity298Test::manifest,()->false,CoopSeedSync::seedForLoadedSector,
                CoopSeedSync::currentSectorFingerprint,CoopSeedSync::currentSectorSeedString,new CoopTimeLock(),
                w::campaign,w::campaign,()->false,CoopSeedSync::currentSectorFingerprintCanonical,()->false,()->{},CoopSeedSync::currentSectorFingerprintSnapshot);
        var e=new End(w,net,state,pump);opened.add(e);return e;
    }
    static CoopSessionState hostState(){var ids=new AtomicLong();var s=new CoopSessionState(()->"H-"+ids.incrementAndGet());s.startHost("H");return s;}
    static CoopSessionState guestState(String name){var ids=new AtomicLong();var s=new CoopSessionState(()->name+"-"+ids.incrementAndGet());s.startGuest(name);return s;}
    static void advance(End e){e.world.use();e.pump.advance(0f);}
    End join(End host,String name,World w,boolean expectJoin)throws Exception{
        var state=guestState(name);String id=state.localPlayerId();host.state.hostAcceptGuest(new CoopPlayerInfo(id,name),3);
        host.net.connectedPeerIds.add(id);host.net.remoteSenderId=id;
        String session=host.state.hostAcceptHandshakeForPeer(id);var lease=host.state.peerRegistry().peerSessionId(id);
        state.guestAcceptLobby(host.state.provisionalLobbyId(),new CoopPlayerInfo(host.state.localPlayerId(),"H"));state.guestAcceptHandshake(session,lease);
        advance(host);var request=host.net.lastOfType(CoopMessages.Type.SEED_LOCK_REQUEST);
        var guest=end(w,CoopConnectionRole.GUEST,state);guest.net.remoteSenderId=host.state.localPlayerId();guest.net.inbound.add(request.withSenderId(host.state.localPlayerId()));advance(guest);
        var reply=guest.net.lastOfType(expectJoin?CoopMessages.Type.SEED_LOCK_ACK:CoopMessages.Type.SEED_LOCK_REJECT);
        if(expectJoin){assertNotNull(state.seedLong());assertEquals(CoopMessages.payload(request).requiredString("sectorFingerprint"),CoopMessages.payload(reply).requiredString("sectorFingerprint"));}
        else assertEquals(CoopLobbyState.REJECTED,state.connectionState());
        host.net.remoteSenderId=id;host.net.inbound.add(reply.withSenderId(id));advance(host);
        if(expectJoin)assertTrue(host.state.peerRegistry().find(id).orElseThrow().seedLocked());
        return guest;
    }
    @TestFactory Collection<DynamicTest> actualSeedLockPipelineAcceptsMutableMarketStateForTwoThroughFourPlayers(){
        var cases=new ArrayList<DynamicTest>();for(int count:List.of(2,3,4)){int size=count;cases.add(DynamicTest.dynamicTest(size+" players",()->{
            var h=end(new World(),CoopConnectionRole.HOST,hostState());
            for(int seat=1;seat<size;seat++){var w=new World();w.faction="pirates";w.size=4+seat;w.colony=seat>1;join(h,"ABC".substring(seat-1,seat),w,true);}
            assertEquals(size-1,h.state.peerRegistry().snapshot().size());assertTrue(h.state.peerRegistry().snapshot().stream().allMatch(p->p.seedLocked()&&p.handshakeValidated()));
        }));}return cases;
    }
    @TestFactory Collection<DynamicTest> aBadLaterWorldCannotEvictOtherAlreadySeedLockedPlayers(){
        var cases=new ArrayList<DynamicTest>();for(int count:List.of(3,4)){int size=count;cases.add(DynamicTest.dynamicTest(size+" players",()->{
            var h=end(new World(),CoopConnectionRole.HOST,hostState());var good=new ArrayList<End>();
            for(int seat=1;seat<size-1;seat++)good.add(join(h,"ABC".substring(seat-1,seat),new World(),true));
            var bad=new World();bad.firstBody().put("type","lava");var g=join(h,"ABC".substring(size-2,size-1),bad,false);
            assertTrue(g.state.handshakeRejectReason().startsWith("sectorFingerprint:"));assertNotNull(h.state.sessionId());
            for(var e:good)assertTrue(h.state.peerRegistry().find(e.state.localPlayerId()).orElseThrow().seedLocked());
        }));}return cases;
    }
    @TestFactory Collection<DynamicTest> campaignAndSeedGuardsStillRejectTheWrongWorld(){
        var cases=new ArrayList<DynamicTest>();for(String kind:List.of("seed","campaign"))cases.add(DynamicTest.dynamicTest(kind,()->{
            var h=end(new World(),CoopConnectionRole.HOST,hostState());var w=new World();
            if(kind.equals("seed"))w.seed="MN-unrelated-seed";else w.campaign("unrelated-campaign");
            var g=join(h,"A",w,false);assertTrue(g.state.handshakeRejectReason().startsWith(kind.equals("seed")?"seedString:":"campaignId:"));assertNull(g.state.seedLong());
        }));return cases;
    }

    @TestFactory Collection<DynamicTest> incompatibleManifestsCannotReachSeedLock(){
        var cases=new ArrayList<DynamicTest>();for(String kind:List.of("game","mods"))cases.add(DynamicTest.dynamicTest(kind,()->{
            var h=end(new World(),CoopConnectionRole.HOST,hostState());var g=guestState("A");String id=g.localPlayerId();
            h.state.hostAcceptGuest(new CoopPlayerInfo(id,"A"),3);h.net.remoteSenderId=id;h.net.connectedPeerIds.add(id);
            var remote=kind.equals("game")?new CoopHandshakeManifest("different-game","0.2.98","fixture",List.of())
                    :new CoopHandshakeManifest("0.98a-RC8","0.2.98","fixture",List.of(new CoopHandshakeManifest.ModEntry("extra-mod","Extra","1","0.98a-RC8","mods/extra",List.of(),Map.of())));
            h.net.inbound.add(CoopMessages.handshakeManifest(1,1000,remote,false).withSenderId(id));advance(h);
            var result=h.net.lastOfType(CoopMessages.Type.HANDSHAKE_RESULT);assertEquals("false",CoopMessages.payload(result).requiredString("accepted"));
            assertFalse(h.state.handshakeValidated());assertTrue(h.net.sent.stream().noneMatch(m->m.type()==CoopMessages.Type.SEED_LOCK_REQUEST));
        }));return cases;
    }
}
