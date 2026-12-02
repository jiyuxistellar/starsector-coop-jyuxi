package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.handshake.CoopChecksum;
import coop.handshake.CoopHandshakeManifest;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetPump;
import coop.session.CoopLobbyState;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.GraphWorld303;
import coop.testing.GraphWorld303.World;
import coop.testing.RecordingNetService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Native saved physical primitives only. Market/player objects and authenticated session
 * boundaries below are explicit API scaffolding, not native XML loading or graphical acceptance. */
class CoopStaticNebula303Test {
    private SettingsAPI previousSettings;
    private SectorAPI previousSector;
    private final List<End> opened=new ArrayList<>();
    @BeforeEach void before(){previousSettings=Global.getSettings();previousSector=Global.getSector();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void after(){try{for(var end:opened){end.world().use();end.pump().close();}}finally{Global.setSector(previousSector);Global.setSettings(previousSettings);coop.ui.CoopSessionIntelFeed.uninstall();}}
    private static JSONObject fixture(String alias)throws Exception{
        try(var in=CoopStaticNebula303Test.class.getResourceAsStream("/coop303/structure/"+alias+"-structure.json")){
            assertNotNull(in);var value=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            assertEquals(225,value.getJSONArray("systems").length());
            int count=0;for(int i=0;i<225;i++)count+=value.getJSONArray("systems").getJSONObject(i).getJSONArray("planets").length();
            assertEquals(989,count);return value;
        }
    }
    private static World world(JSONObject value)throws Exception{
        return new World(new JSONObject(value.toString()).put("coopCampaignId","fixture303-shared-campaign"));
    }
    private static CoopWorldIdentity.Index capture(World value){return CoopWorldIdentity.capture(value.sector);}
    private static JSONObject nebula(JSONObject value)throws Exception{
        var systems=value.getJSONArray("systems");for(int i=0;i<systems.length();i++)if(systems.getJSONObject(i).getString("systemId").equals("delta onora"))return systems.getJSONObject(i);
        throw new AssertionError("native NEBULA fixture missing");
    }
    private static JSONObject body(JSONObject value,String id)throws Exception{
        var planets=nebula(value).getJSONArray("planets");for(int i=0;i<planets.length();i++)if(planets.getJSONObject(i).getString("id").equals(id))return planets.getJSONObject(i);
        throw new AssertionError("native body missing "+id);
    }
    private static final String FIRST="system_93d:planet_7_L4",SECOND="system_93d:planet_11_L4";

    private static JSONObject gammaMarathonOrbit(String id, String hull, double radius, double phase) throws Exception {
        return new JSONObject().put("id",id).put("type",hull).put("isStar",false).put("radius",radius)
                .put("orbit",new JSONObject().put("class","COrbt").put("focusId","sun")
                        .put("radius",14294.4375).put("period",659.1881).put("relativeTestAngle",phase));
    }

    @Test void independentlyNamedAndRotatedGammaMarathonTrojanPairRetainsBothAddresses() throws Exception {
        var host = GraphWorld303.minimal();
        var planets = host.getJSONArray("systems").getJSONObject(0).getJSONArray("planets");
        planets.put(gammaMarathonOrbit("primary","gas_giant",374.77325,30.781525));
        planets.put(gammaMarathonOrbit("four","barren3",60,330.78064));
        planets.put(gammaMarathonOrbit("five","barren3",60,90.781525));
        var h = world(host);
        var a = capture(h);
        var system = h.systems.get(0);
        var four = a.entityKey(system.getEntityById("four"));
        var five = a.entityKey(system.getEntityById("five"));
        assertNotEquals(four,five);

        var guest = new JSONObject(host.toString());
        var rows = guest.getJSONArray("systems").getJSONObject(0).getJSONArray("planets");
        var opposite = rows.getJSONObject(4).put("id","other-name");
        rows.put(4,rows.getJSONObject(3).put("id","renamed"));
        rows.put(3,opposite);
        var g = world(guest);
        g.angle = 197.23f;
        var b = capture(g);
        assertEquals(a.fingerprint(),b.fingerprint());
        assertSame(g.systems.get(0).getEntityById("renamed"),b.entity(four));
        assertSame(g.systems.get(0).getEntityById("other-name"),b.entity(five));

        rows.getJSONObject(3).getJSONObject("orbit").put("relativeTestAngle",330.78064);
        var indistinguishable = world(guest);
        assertThrows(IllegalStateException.class,() -> capture(indistinguishable));
    }

    @Test void exactReportedNativeGraphFault()throws Exception{
        World h=world(fixture("S5-H")),g=world(fixture("S5-G"));
        assertEquals("NEBULA",nebula(h.definition).getString("systemType"));
        assertEquals(60,body(h.definition,FIRST).getDouble("radius"));
        assertFalse(body(h.definition,FIRST).has("orbit"));assertFalse(body(h.definition,SECOND).has("orbit"));
        if(Boolean.getBoolean("coop303.expectBaselineFault")){
            for(var w:List.of(h,g)){
                var failure=assertThrows(IllegalStateException.class,()->capture(w));
                assertEquals("Ambiguous physical body/focus graph",failure.getMessage());
            }
            return;
        }
        var a=capture(h);var b=capture(g);
        assertEquals(225,a.systemCount());assertEquals(989,a.bodyCount());assertEquals(1214,a.snapshot().entryCount());
        assertEquals(a.fingerprint(),b.fingerprint());assertEquals(a.canonical(),b.canonical());
        assertEquals(CoopChecksum.sha256Text(a.canonical()),a.fingerprint());
        h.use();assertEquals(a.fingerprint(),CoopSeedSync.currentSectorFingerprintSnapshot().fingerprint());
    }
    @Test void distinctStaticPositionsHaveIndependentStableAddresses()throws Exception{
        var h=world(fixture("S5-H"));var g=world(fixture("S5-G"));var a=capture(h);var b=capture(g);
        var hs=h.systems.stream().filter(s->s.getId().equals("delta onora")).findFirst().orElseThrow();
        var gs=g.systems.stream().filter(s->s.getId().equals("delta onora")).findFirst().orElseThrow();
        var first=hs.getEntityById(FIRST);var second=hs.getEntityById(SECOND);
        assertNotEquals(a.entityKey(first),a.entityKey(second));
        assertSame(gs.getEntityById(FIRST),b.entity(a.entityKey(first)));
        assertSame(gs.getEntityById(SECOND),b.entity(a.entityKey(second)));
        assertEquals(a.entityKey(first),a.toWireEntity(FIRST));
        assertThrows(IllegalArgumentException.class,()->b.toLocalEntity(FIRST));
    }
    @Test void positionalTieBreakersPropagateIntoOrbitingChildren()throws Exception{
        var value=fixture("S5-H");var planets=nebula(value).getJSONArray("planets");
        for(String id:List.of(FIRST,SECOND))planets.put(new JSONObject().put("id",id+"_testmoon").put("type","barren").put("radius",30).put("isStar",false)
                .put("orbit",new JSONObject().put("class","COrbt").put("focusId",id).put("radius",300).put("period",50)));
        var h=world(value);var index=capture(h);assertEquals(1216,index.snapshot().entryCount());
        var system=h.systems.stream().filter(s->s.getId().equals("delta onora")).findFirst().orElseThrow();
        assertNotEquals(index.entityKey(system.getEntityById(FIRST+"_testmoon")),index.entityKey(system.getEntityById(SECOND+"_testmoon")));
    }
    @Test void serializedOrderBodyLabelsDisplayNamesAndOrbitalPhaseAreNotWorldDifferences()throws Exception{
        var h=world(fixture("S5-H"));var input=fixture("S5-G");renameBodies(input);var g=world(input);
        Collections.reverse(g.systems);g.angle=217.125f;g.displayName="another display label";h.angle=12.75f;
        assertEquals(capture(h).fingerprint(),capture(g).fingerprint());
    }
    @ParameterizedTest @ValueSource(ints={0,1})
    void movingAConflictingStaticBodyChangesPermanentIdentity(int coordinate)throws Exception{
        var h=world(fixture("S5-H"));var value=fixture("S5-G");var point=body(value,FIRST).getJSONArray("position");point.put(coordinate,point.getDouble(coordinate)+10);
        assertNotEquals(capture(h).fingerprint(),capture(world(value)).fingerprint());
    }
    @ParameterizedTest @ValueSource(strings={"static","orbit"})
    void trulyCoincidentBodiesAndOrbitSymmetryRemainUnavailable(String kind)throws Exception{
        JSONObject value;
        if(kind.equals("static")){
            value=fixture("S5-H");body(value,SECOND).put("position",new JSONArray(body(value,FIRST).getJSONArray("position").toString()));
        }else{
            value=GraphWorld303.minimal();var bodies=value.getJSONArray("systems").getJSONObject(0).getJSONArray("planets");bodies.put(new JSONObject(bodies.getJSONObject(1).toString()).put("id","same-orbit-twin"));
        }
        var w=world(value);assertThrows(IllegalStateException.class,()->capture(w));
    }
    @Test void unverifiedNonNebulaDuplicatesStillFailClosed()throws Exception{
        var value=fixture("S5-H");nebula(value).put("systemType","SINGLE");
        var w=world(value);assertThrows(IllegalStateException.class,()->capture(w));
    }
    @Test void nonfiniteFixedCoordinatesFailClosed()throws Exception{
        var value=fixture("S5-H");body(value,FIRST).getJSONArray("position").put(0,1e99);
        assertThrows(IllegalStateException.class,()->capture(world(value)));
    }
    @Test void actualOrbitStructureChangesStillChangePermanentIdentity()throws Exception{
        var h=world(fixture("S5-H"));var value=fixture("S5-G");var rows=nebula(value).getJSONArray("planets");
        boolean changed=false;for(int i=0;i<rows.length();i++){var orbit=rows.getJSONObject(i).optJSONObject("orbit");if(orbit!=null){orbit.put("radius",orbit.getDouble("radius")+100);changed=true;break;}}
        assertTrue(changed);assertNotEquals(capture(h).fingerprint(),capture(world(value)).fingerprint());
    }
    @ParameterizedTest @ValueSource(ints={2,3,4})
    void twoThroughFourPlayersSeedLockTheSameNativeStaticWorld(int players)throws Exception{
        var host=endpoint(world(fixture("S5-H")),CoopConnectionRole.HOST,hostState());var guests=new ArrayList<End>();
        for(int i=1;i<players;i++)guests.add(register(host,"ABC".substring(i-1,i),world(fixture("S5-G"))));
        for(var offer:offersForWholeLobby(host,guests))exchange(host,offer,true);
        assertEquals(players-1,host.state().peerRegistry().snapshot().size());assertTrue(host.state().peerRegistry().snapshot().stream().allMatch(p->p.seedLocked()));
    }
    @ParameterizedTest @ValueSource(ints={2,3,4})
    void twoThroughFourPlayersRejectARealStaticChangeWithoutDisturbingEarlierPlayers(int players)throws Exception{
        var host=endpoint(world(fixture("S5-H")),CoopConnectionRole.HOST,hostState());var guests=new ArrayList<End>();
        for(int i=1;i<players;i++){
            var value=fixture("S5-G");if(i==players-1)body(value,FIRST).getJSONArray("position").put(0,-1234.5);
            guests.add(register(host,"ABC".substring(i-1,i),world(value)));
        }
        var offers=offersForWholeLobby(host,guests);for(int i=0;i<offers.size();i++)exchange(host,offers.get(i),i<offers.size()-1);
        for(int i=0;i<guests.size()-1;i++)assertTrue(host.state().peerRegistry().find(guests.get(i).state().localPlayerId()).orElseThrow().seedLocked());
        assertTrue(guests.get(guests.size()-1).state().handshakeRejectReason().startsWith("sectorFingerprint:"));
    }
    private static void renameBodies(JSONObject value)throws Exception{
        Map<String,String> labels=new LinkedHashMap<>();var systems=value.getJSONArray("systems");int next=0;
        for(int i=0;i<systems.length();i++){var rows=systems.getJSONObject(i).getJSONArray("planets");for(int n=0;n<rows.length();n++){var p=rows.getJSONObject(n);labels.put(p.getString("id"),"local303-body-"+(next++));}}
        var external=value.getJSONArray("externalFocusEntities");for(int i=0;i<external.length();i++){var p=external.getJSONObject(i);labels.put(p.getString("id"),"local303-focus-"+(next++));}
        for(int i=0;i<systems.length();i++){
            var s=systems.getJSONObject(i);s.put("nativePrimaryStarId",labels.getOrDefault(s.optString("nativePrimaryStarId",""),s.optString("nativePrimaryStarId","")));
            var rows=s.getJSONArray("planets");for(int n=0;n<rows.length();n++){var p=rows.getJSONObject(n);p.put("id",labels.get(p.getString("id")));var orbit=p.optJSONObject("orbit");if(orbit!=null)orbit.put("focusId",labels.get(orbit.getString("focusId")));}
        }
        for(int i=0;i<external.length();i++){var p=external.getJSONObject(i);p.put("id",labels.get(p.getString("id")));}
    }
    private record End(World world, RecordingNetService net, CoopSessionState state, CoopNetPump pump) {}
    private record Pending(End guest, CoopMessages.Message request) {}

    private static CoopHandshakeManifest manifest() {
        return new CoopHandshakeManifest("0.98a-RC8", "0.2.103", "fixture", List.of());
    }

    private End endpoint(World world, CoopConnectionRole role, CoopSessionState state) {
        world.use();
        var net = new RecordingNetService(role, 3);
        // Production constructor chooses actual SeedSync providers; no fingerprint supplier stub.
        var pump = new CoopNetPump(net, state, () -> 1000L, CoopStaticNebula303Test::manifest, () -> false);
        var result = new End(world, net, state, pump);
        opened.add(result);
        return result;
    }

    private static CoopSessionState hostState() {
        var ids = new AtomicLong();
        var state = new CoopSessionState(() -> "H303-" + ids.incrementAndGet());
        state.startHost("H");
        return state;
    }

    private static CoopSessionState guestState(String name) {
        var ids = new AtomicLong();
        var state = new CoopSessionState(() -> name + "303-" + ids.incrementAndGet());
        state.startGuest(name);
        return state;
    }

    private static void frame(End end) { end.world().use(); end.pump().advance(0f); }

    private End register(End host, String name, World input) {
        var state = guestState(name);
        String id = state.localPlayerId();
        host.state().hostAcceptGuest(new CoopPlayerInfo(id, name), 3);
        host.net().connectedPeerIds.add(id);
        String session = host.state().hostAcceptHandshakeForPeer(id);
        String lease = host.state().peerRegistry().peerSessionId(id);
        state.guestAcceptLobby(host.state().provisionalLobbyId(),
                new CoopPlayerInfo(host.state().localPlayerId(), "H"));
        state.guestAcceptHandshake(session, lease);
        var guest = endpoint(input, CoopConnectionRole.GUEST, state);
        guest.net().remoteSenderId = host.state().localPlayerId();
        return guest;
    }

    private static List<Pending> offersForWholeLobby(End host, List<End> guests) {
        assertEquals(guests.size(), host.state().peerRegistry().snapshot().size());
        assertTrue(host.state().peerRegistry().snapshot().stream()
                .allMatch(peer -> peer.handshakeValidated() && !peer.seedLocked() && !peer.hasSeedLockOffer()));
        host.net().remoteSenderId = guests.get(0).state().localPlayerId();
        frame(host);
        frame(host);
        var primary = host.net().sent.stream().filter(message -> message.type() == CoopMessages.Type.SEED_LOCK_REQUEST)
                .findFirst().orElseThrow(() -> new AssertionError("no primary SEED_LOCK offer"));
        var offers = new ArrayList<Pending>();
        for (int i = 0; i < guests.size(); i++) {
            var guest = guests.get(i);
            String id = guest.state().localPlayerId();
            var request = i == 0 ? primary : host.net().strictRoutes.getOrDefault(id, List.of()).stream()
                    .filter(message -> message.type() == CoopMessages.Type.SEED_LOCK_REQUEST)
                    .findFirst().orElseThrow(() -> new AssertionError("no per-peer SEED_LOCK offer for " + id));
            assertTrue(host.state().peerRegistry().find(id).orElseThrow().hasSeedLockOffer());
            offers.add(new Pending(guest, request));
        }
        return offers;
    }

    private static void exchange(End host, Pending pending, boolean accept) throws Exception {
        var guest = pending.guest();
        guest.net().inbound.add(pending.request().withSenderId(host.state().localPlayerId()));
        frame(guest);
        var response = guest.net().lastOfType(accept
                ? CoopMessages.Type.SEED_LOCK_ACK : CoopMessages.Type.SEED_LOCK_REJECT);
        String id = guest.state().localPlayerId();
        host.net().remoteSenderId = id;
        host.net().inbound.add(response.withSenderId(id));
        frame(host);
        if (accept) {
            assertNotNull(guest.state().seedLong());
            assertTrue(host.state().peerRegistry().find(id).orElseThrow().seedLocked());
            assertEquals(CoopMessages.payload(pending.request()).requiredString("sectorFingerprint"),
                    CoopMessages.payload(response).requiredString("sectorFingerprint"));
        } else {
            assertEquals(CoopLobbyState.REJECTED, guest.state().connectionState());
            assertNull(guest.state().seedLong());
            assertTrue(guest.net().sent.stream().noneMatch(message -> message.type() == CoopMessages.Type.SEED_LOCK_ACK));
        }
    }
}
