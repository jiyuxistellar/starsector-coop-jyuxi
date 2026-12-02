package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.*;
import coop.testing.GraphWorld299;
import coop.testing.RecordingNetService;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Candidate299 draft, not executed by its author. Audited real-save primitives are the native
 * load output boundary; GraphWorld299 supplies actual API focus references and containing systems.
 * Default production 5-arg Pump and real seed-lock handlers execute. Lobby admission/manifests are
 * explicit accepted API inputs, not sockets/native XML/renderer/defeat/four physical computers.
 * Keep the separately frozen analysis299/CoopReloadedSeedIdentity299Test.java and attempt1/2 intact.
 */
class CoopReloadedSeedIdentity299Test {
    SettingsAPI oldSettings;
    SectorAPI oldSector;
    final List<End> opened=new ArrayList<>();

    @BeforeEach void before() {
        oldSettings=Global.getSettings();
        oldSector=Global.getSector();
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }
    @AfterEach void after() {
        try {
            for(var e:opened) {
                e.world().use();
                e.pump().close();
            }
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
            coop.ui.CoopSessionIntelFeed.uninstall();
        }
    }
    static JSONObject fixture(String alias) throws Exception {
        var value=GraphWorld299.fixture("S2-"+alias);
        for(String field:List.of("seedString","coopCampaignId","storedFingerprint","sourceSaveSha256"))
            assertFalse(value.getString(field).isBlank(),field);
        assertEquals(223,value.getJSONArray("systems").length(),"real S2 systems must not be reduced");
        assertEquals(13,value.getJSONArray("externalFocusEntities").length(),"real focus roots must be modeled");
        return value;
    }
    static final class Loaded {
        final GraphWorld299.World world;
        final String stored;
        Loaded(JSONObject input) throws Exception {
            world=new GraphWorld299.World(input);
            stored=input.getString("storedFingerprint");
            assertEquals(937,world.bodies.size(),"all actual S2 native bodies must participate");
        }
        void use() {world.use();}
        String recompute() {
            use();
            assertEquals(stored,world.saved.get(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT));
            // Real onGameLoad helper: no test supplier substitutes an independently computed hash.
            CoopSeedSync.storeCurrentSectorFingerprint();
            var live=CoopSeedSync.currentSectorFingerprintSnapshot();
            assertTrue(live.isAvailable());
            assertTrue(live.canonical().startsWith("coop-structure-v3\n"),"candidate stable physical graph schema");
            assertEquals(live.fingerprint(),world.saved.get(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT));
            assertNotEquals(stored,live.fingerprint(),"legacy stored market digest cannot become live handshake identity");
            return live.fingerprint();
        }
    }
    record End(Loaded world,RecordingNetService net,CoopSessionState state,CoopNetPump pump) {}
    record Pending(End guest,CoopMessages.Message request) {}
    static CoopHandshakeManifest manifest() {
        return new CoopHandshakeManifest("0.98a-RC8","0.2.99","fixture",List.of());
    }
    End endpoint(Loaded world,CoopConnectionRole role,CoopSessionState state) {
        world.use();
        var net=new RecordingNetService(role,3);
        // Production constructor binds actual SeedSync providers including physical snapshot.
        var pump=new CoopNetPump(net,state,()->1000L,CoopReloadedSeedIdentity299Test::manifest,()->false);
        var e=new End(world,net,state,pump);
        opened.add(e);
        return e;
    }
    static CoopSessionState hostState() {
        var ids=new AtomicLong();
        var state=new CoopSessionState(()->"H299-"+ids.incrementAndGet());
        state.startHost("H");
        return state;
    }
    static CoopSessionState guestState(String name) {
        var ids=new AtomicLong();
        var state=new CoopSessionState(()->name+"299-"+ids.incrementAndGet());
        state.startGuest(name);
        return state;
    }
    static void frame(End e) {e.world().use();e.pump().advance(0f);}
    End register(End host,String name,Loaded input) {
        var state=guestState(name);
        String id=state.localPlayerId();
        host.state().hostAcceptGuest(new CoopPlayerInfo(id,name),3);
        host.net().connectedPeerIds.add(id);
        String sid=host.state().hostAcceptHandshakeForPeer(id);
        String lease=host.state().peerRegistry().peerSessionId(id);
        state.guestAcceptLobby(host.state().provisionalLobbyId(),
                new CoopPlayerInfo(host.state().localPlayerId(),"H"));
        state.guestAcceptHandshake(sid,lease);
        var guest=endpoint(input,CoopConnectionRole.GUEST,state);
        guest.net().remoteSenderId=host.state().localPlayerId();
        return guest;
    }
    List<Pending> offersForWholeLobby(End host,List<End> guests) {
        assertEquals(guests.size(),host.state().peerRegistry().snapshot().size());
        assertTrue(host.state().peerRegistry().snapshot().stream()
                .allMatch(p->p.handshakeValidated()&&!p.seedLocked()&&!p.hasSeedLockOffer()));
        host.net().remoteSenderId=guests.get(0).state().localPlayerId();
        frame(host); // Canonical offer to primary.
        frame(host); // Existing offer fan-out to every registered secondary.
        var primary=host.net().sent.stream().filter(m->m.type()==CoopMessages.Type.SEED_LOCK_REQUEST)
                .findFirst().orElseThrow(()->new AssertionError("no primary request"));
        var pending=new ArrayList<Pending>();
        for(int i=0;i<guests.size();i++) {
            var guest=guests.get(i);
            String id=guest.state().localPlayerId();
            var request=i==0?primary:host.net().strictRoutes.getOrDefault(id,List.of()).stream()
                    .filter(m->m.type()==CoopMessages.Type.SEED_LOCK_REQUEST)
                    .findFirst().orElseThrow(()->new AssertionError("no per-peer request for "+id));
            assertTrue(host.state().peerRegistry().find(id).orElseThrow().hasSeedLockOffer());
            pending.add(new Pending(guest,request));
        }
        return pending;
    }
    void exchange(End host,Pending pending,boolean accept) throws Exception {
        var guest=pending.guest();
        guest.net().inbound.add(pending.request().withSenderId(host.state().localPlayerId()));
        frame(guest);
        var response=guest.net().lastOfType(accept?CoopMessages.Type.SEED_LOCK_ACK:CoopMessages.Type.SEED_LOCK_REJECT);
        String id=guest.state().localPlayerId();
        host.net().remoteSenderId=id;
        host.net().inbound.add(response.withSenderId(id));
        frame(host);
        if(accept) {
            assertNotNull(guest.state().seedLong());
            assertTrue(host.state().peerRegistry().find(id).orElseThrow().seedLocked());
            assertEquals(CoopMessages.payload(pending.request()).requiredString("sectorFingerprint"),
                    CoopMessages.payload(response).requiredString("sectorFingerprint"));
        } else {
            assertEquals(CoopLobbyState.REJECTED,guest.state().connectionState());
            assertNull(guest.state().seedLong());
            assertTrue(guest.net().sent.stream().noneMatch(m->m.type()==CoopMessages.Type.SEED_LOCK_ACK));
        }
    }

    @ParameterizedTest @ValueSource(ints={2,3,4})
    void independentlyLoadedRealS2WorldsAcceptWithFreshV3IdentityDespiteLegacyStoredDigests(int players) throws Exception {
        var loadedHost=new Loaded(fixture("H-current"));
        String expected=loadedHost.recompute();
        var host=endpoint(loadedHost,CoopConnectionRole.HOST,hostState());
        String[] aliases={"G-current","G-bak","H-bak"};
        var guests=new ArrayList<End>();
        for(int seat=1;seat<players;seat++) {
            var loaded=new Loaded(fixture(aliases[seat-1]));
            assertEquals(loadedHost.world.seed,loaded.world.seed);
            assertEquals(loadedHost.world.campaign(),loaded.world.campaign());
            loaded.world.faction="pirates";
            loaded.world.colony=seat==1;
            loaded.world.size=seat+2;
            loaded.world.visited=true;
            loaded.world.angle=seat*39.5f;
            assertEquals(expected,loaded.recompute());
            guests.add(register(host,String.valueOf("ABC".charAt(seat-1)),loaded));
        }
        for(var pending:offersForWholeLobby(host,guests))exchange(host,pending,true);
        assertEquals(expected,host.state().sectorFingerprint());
        assertEquals(players-1,host.state().peerRegistry().snapshot().size());
        assertTrue(host.state().peerRegistry().snapshot().stream().allMatch(p->p.seedLocked()));
        for(var guest:guests) {
            assertEquals(expected,guest.state().sectorFingerprint());
            assertEquals(expected,guest.world().world.saved.get(CoopSeedSync.PERSISTENT_SECTOR_FINGERPRINT));
        }
    }

    static Stream<Arguments> badWorlds() {
        var cases=new ArrayList<Arguments>();
        for(int size:List.of(2,3,4))for(String kind:List.of("seed","campaign","physical"))
            cases.add(Arguments.of(size,kind));
        return cases.stream();
    }
    @ParameterizedTest(name="{0} players: actual {1} mismatch rejects only the wrong joining world")
    @MethodSource("badWorlds")
    void differentReloadedWorldRejectsAndKeepsPreviouslyAcceptedPeers(int players,String kind) throws Exception {
        var loadedHost=new Loaded(fixture("H-current"));
        String expected=loadedHost.recompute();
        var host=endpoint(loadedHost,CoopConnectionRole.HOST,hostState());
        var guests=new ArrayList<End>();
        for(int seat=1;seat<players-1;seat++) {
            var loaded=new Loaded(fixture(seat==1?"G-current":"H-bak"));
            assertEquals(expected,loaded.recompute());
            guests.add(register(host,String.valueOf("ABC".charAt(seat-1)),loaded));
        }
        var badData=fixture("G-bak");
        if(kind.equals("physical")) {
            boolean changed=false;
            var systems=badData.getJSONArray("systems");
            for(int i=0;i<systems.length()&&!changed;i++) {
                var bodies=systems.getJSONObject(i).getJSONArray("planets");
                if(bodies.length()>0) {
                    var body=bodies.getJSONObject(0);
                    body.put("radius",body.getDouble("radius")+7);
                    changed=true;
                }
            }
            assertTrue(changed);
        }
        var bad=new Loaded(badData);
        if(kind.equals("seed"))bad.world.seed+="-different";
        if(kind.equals("campaign"))bad.world.campaign("different-campaign");
        String badFingerprint=bad.recompute();
        if(kind.equals("physical"))assertNotEquals(expected,badFingerprint);
        else assertEquals(expected,badFingerprint,"seed/campaign are independent protected identity checks");
        var wrong=register(host,String.valueOf("ABC".charAt(players-2)),bad);
        guests.add(wrong);
        var offers=offersForWholeLobby(host,guests);
        // All registrations and requests precede responses; valid primary/secondary ACKs precede
        // the deliberately wrong late peer. At two players the primary itself is the wrong peer.
        for(int i=0;i<offers.size();i++)exchange(host,offers.get(i),i<offers.size()-1);
        String prefix=switch(kind) {
            case "seed"->"seedString:";
            case "campaign"->"campaignId:";
            default->"sectorFingerprint:";
        };
        assertTrue(wrong.state().handshakeRejectReason().startsWith(prefix),wrong.state().handshakeRejectReason());
        for(int i=0;i<guests.size()-1;i++) {
            var previous=guests.get(i);
            assertTrue(host.state().peerRegistry().find(previous.state().localPlayerId()).orElseThrow().seedLocked());
            assertEquals(expected,previous.state().sectorFingerprint());
            assertNotEquals(CoopLobbyState.REJECTED,previous.state().connectionState());
        }
        if(players>2) {
            assertTrue(host.state().handshakeValidated(),"late mismatch cannot clear shared session");
            assertEquals(expected,host.state().sectorFingerprint());
            assertTrue(host.state().peerRegistry().find(wrong.state().localPlayerId()).isEmpty());
            assertEquals(players-2,host.state().peerRegistry().snapshot().size());
        }
    }

    @Test void replacingTheDefeatedPlayerFleetDoesNotEnterPhysicalIdentityInputs() throws Exception {
        var loaded=new Loaded(fixture("H-current"));
        var reads=new AtomicLong();
        var fleet=new CampaignFleetAPI[1];
        java.util.function.BiFunction<String,Integer,CampaignFleetAPI> make=(id,count)->GraphWorld299.api(
                CampaignFleetAPI.class,(m,a)->switch(m) {
                    case "getId"->id;
                    case "getFleetData"->GraphWorld299.api(FleetDataAPI.class,(n,b)->n.equals("getNumMembers")?count:null);
                    default->null;
                });
        fleet[0]=make.apply("pre-defeat-fleet",0);
        var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},(p,m,a)-> {
            if(m.getName().equals("getPlayerFleet")) {reads.incrementAndGet();return fleet[0];}
            try {return m.invoke(loaded.world.sector,a);}
            catch(InvocationTargetException ex) {throw ex.getCause();}
        });
        Global.setSector(sector);
        var before=CoopSeedSync.currentSectorFingerprintSnapshot();
        assertTrue(before.isAvailable());
        assertTrue(before.canonical().startsWith("coop-structure-v3\n"));
        fleet[0]=make.apply("native-respawn-shuttle",1);
        loaded.world.faction="pirates";
        loaded.world.colony=true;
        loaded.world.size=3;
        loaded.world.angle=173f;
        var after=CoopSeedSync.currentSectorFingerprintSnapshot();
        assertTrue(after.isAvailable());
        assertEquals(before.fingerprint(),after.fingerprint());
        assertEquals(0,reads.get(),"fleet/defeat/respawn state must not be a physical-world hash input");
    }
}
