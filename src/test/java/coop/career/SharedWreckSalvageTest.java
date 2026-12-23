package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.SleeperPodsSpecial.SleeperPodsSpecialData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.SleeperPodsSpecial.SleeperSpecialType;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class SharedWreckSalvageTest {
    private static SharedWreckSalvage.Attempt attempt(String op){return new SharedWreckSalvage.Attempt("original-ship",UUID.randomUUID().toString(),op);}
    @TestFactory Stream<DynamicTest> aWreckHasOneWinnerForEitherNativeOperation() {
        var seats=List.of("H","A","B","C");
        return seats.stream().flatMap(first->seats.stream().filter(s->!first.equals(s)).flatMap(next->Stream.of("salPerform","salDemolishConfirm").map(op->DynamicTest.dynamicTest(first+" then "+next+" "+op,()->{
            var save=new HashMap<String,Object>();var a=attempt(op);var b=attempt("salPerform");
            assertEquals("DENIED",SharedWreckSalvage.arbitrate(save,first,a,"CLAIM",false));
            assertEquals("GRANTED",SharedWreckSalvage.arbitrate(save,first,a,"CLAIM",true));
            assertEquals("GRANTED",SharedWreckSalvage.arbitrate(save,first,a,"CLAIM",true));
            assertEquals("DENIED",SharedWreckSalvage.arbitrate(save,next,b,"CLAIM",true));
            SharedWreckSalvage.arbitrate(save,next,a,"CANCEL",true);
            assertEquals("DENIED",SharedWreckSalvage.arbitrate(save,next,a,"DONE",true));
            assertEquals("AUTHORIZED",SharedWreckSalvage.arbitrate(save,first,a,"BEGIN",true));
            assertEquals("DONE",SharedWreckSalvage.arbitrate(save,first,a,"DONE",false));
            SharedWreckSalvage.arbitrate(save,first,a,"CANCEL",false);
            assertEquals("DENIED",SharedWreckSalvage.arbitrate(save,next,b,"CLAIM",true));
            assertEquals("DENIED",SharedWreckSalvage.arbitrate(save,first,a,"CLAIM",true));
        }))));
    }
    @Test void aCancelledAttemptCannotConsumeAReassignedWreck(){
        var save=new HashMap<String,Object>();var a=attempt("salPerform");var b=attempt("salPerform");
        assertEquals("CANCELLED",SharedWreckSalvage.arbitrate(save,"A",a,"CANCEL",true));
        assertEquals("DENIED",SharedWreckSalvage.arbitrate(save,"A",a,"CLAIM",true));
        assertEquals("GRANTED",SharedWreckSalvage.arbitrate(save,"B",b,"CLAIM",true));
        assertEquals("DENIED",SharedWreckSalvage.arbitrate(save,"A",a,"DONE",true));
    }

    @Test void anExpiredUnstartedWinnerCannotApplyLootAfterReassignment() {
        for (String operation : List.of("salPerform", "salDemolishConfirm", SharedWreckSalvage.OFFICER_POD, NativeRedPlanetBlueprint.PICK)) {
            var save = new HashMap<String, Object>();
            var first = attempt(operation);
            var second = attempt(operation);
            long expiry = SalvageReservations.expiresAt(1);
            assertEquals("GRANTED", SharedWreckSalvage.arbitrate(save, "A", first, "CLAIM", true, 1));
            assertEquals("DENIED", SharedWreckSalvage.arbitrate(save, "B", second, "CLAIM", true, expiry - 1));
            assertEquals("GRANTED", SharedWreckSalvage.arbitrate(save, "B", second, "CLAIM", true, expiry));
            assertEquals("DENIED", SharedWreckSalvage.arbitrate(save, "A", first, "BEGIN", true, expiry));
            assertEquals("DENIED", SharedWreckSalvage.arbitrate(save, "A", first, "DONE", true, expiry));
            assertEquals("AUTHORIZED", SharedWreckSalvage.arbitrate(save, "B", second, "BEGIN", true, expiry));
            assertEquals("DENIED", SharedWreckSalvage.arbitrate(save, "C", attempt(operation), "CLAIM", true, 2 * expiry));
            assertEquals("DONE", SharedWreckSalvage.arbitrate(save, "B", second, "DONE", false, 2 * expiry));
        }
    }

    @Test void missingOrStaleReceiptsCannotBlockLaterPlayersWrecks(){
        var save=new HashMap<String,Object>();
        var s=coop.career.fixtures.CareerEngineFixture.sector(save,new ArrayList<>());
        var box=CareerBoard.table(save,"wreckAck."+CareerBoard.hash("A"));
        var attempts=new ArrayList<SharedWreckSalvage.Attempt>();
        for(int i=0;i<6;i++){
            var a=new SharedWreckSalvage.Attempt("wreck"+i,UUID.randomUUID().toString(),"salPerform");
            attempts.add(a);var body=new LinkedHashMap<String,Object>(a.wire());body.put("verb","DONE");
            box.put(a.nonce(),coop.compat.CoopNexCommandLedger.json(body));
        }
        var sent=new HashSet<String>();
        SharedWreckSalvage.Route route=(a,v)->{sent.add(a.key());return null;};
        SharedWreckSalvage.flush(s,"A",route);SharedWreckSalvage.flush(s,"A",route);
        assertEquals(6,sent.size());
        var reply=new LinkedHashMap<String,Object>(attempts.get(0).wire());
        reply.put("decision","CANCELLED");SharedWreckSalvage.result(s,"A",reply);assertEquals(6,box.size());
        reply.put("decision","DONE");SharedWreckSalvage.result(s,"B",reply);assertEquals(6,box.size());
        SharedWreckSalvage.result(s,"A",reply);assertEquals(5,box.size());
    }

    @Test void aTemporaryPodWithDifferentRuntimeIdsHasOneMatchingSeedAndOneWinner() {
        var previous = Global.getSector();
        try {
            var save = new HashMap<String,Object>();
            var authority = CareerEngineFixture.sector(save, new ArrayList<>());
            var replica = CareerEngineFixture.sector(new HashMap<>(), new ArrayList<>());
            var first = new PodSite("authority-id");
            var other = new PodSite("replica-id");
            Global.setSector(replica);
            String key = CoopOfficerPod.key(replica, other.pod);
            assertNotNull(key);
            Global.setSector(authority);
            assertEquals(key, CoopOfficerPod.key(authority, first.pod));
            for (String actor : List.of("H", "A", "B", "C")) {
                save.clear();
                var claim = new SharedWreckSalvage.Attempt(key, UUID.randomUUID().toString(), SharedWreckSalvage.OFFICER_POD);
                assertTrue(SharedWreckSalvage.eligible(authority, first.fleet, claim));
                assertFalse(SharedWreckSalvage.eligible(authority, other.fleet,
                        new SharedWreckSalvage.Attempt("authority-id", UUID.randomUUID().toString(), SharedWreckSalvage.OFFICER_POD)));
                assertEquals("GRANTED", SharedWreckSalvage.arbitrate(save, actor, claim, "CLAIM", true));
                assertEquals("AUTHORIZED", SharedWreckSalvage.arbitrate(save, actor, claim, "BEGIN", true));
                assertEquals("DONE", SharedWreckSalvage.arbitrate(save, actor, claim, "DONE", false));
                for (String next : List.of("H", "A", "B", "C")) {
                    var retry = new SharedWreckSalvage.Attempt(key, UUID.randomUUID().toString(), SharedWreckSalvage.OFFICER_POD);
                    assertEquals("TAKEN", SharedWreckSalvage.arbitrate(save, next, retry, "CLAIM", true));
                }
            }
            first.entities.add(first.site("ambiguous"));
            assertNull(CoopOfficerPod.resolve(authority, first.location, key));
        } finally { Global.setSector(previous); }
    }

    @Test void onlyTheMatchingOldCheckoutOrOriginalNativeWreckCanCloseAnInterruptedWrite() {
        var save = new HashMap<String,Object>();
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        var wreck = proxy(SectorEntityToken.class, (name, args) -> "isExpired".equals(name) ? expired.get() : null);
        var sector = proxy(com.fs.starfarer.api.campaign.SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getEntityById" -> "original-ship".equals(args[0]) ? wreck : null;
            default -> null;
        });
        var first = attempt("salPerform");
        var competing = attempt("salPerform");
        assertEquals("GRANTED", SharedWreckSalvage.arbitrate(save, "A", first, "CLAIM", true, 0));
        assertEquals("AUTHORIZED", SharedWreckSalvage.arbitrate(save, "A", first, "BEGIN", true, 1));
        SharedWreckSalvage.reconcileAuthority(sector, "H", 2);
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(save, "C", competing, "CLAIM", true, 3));
        assertTrue(CareerBoard.table(save, "wreckReceipts").isEmpty());
        expired.set(true);
        SharedWreckSalvage.reconcileAuthority(sector, "H", 4);
        assertTrue(CareerBoard.table(save, "wreckReceipts").containsValue("DONE"));
        assertEquals("DONE", SharedWreckSalvage.arbitrate(save, "A", first, "DONE", false, 5));
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(save, "C", competing, "CLAIM", true, 6));
    }

    private static final class PodSite {
        final List<SectorEntityToken> entities = new ArrayList<>();
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> switch (name) {
            case "getId" -> "original-system";
            case "getAllEntities" -> entities;
            default -> null;
        });
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(5, 0);
            case "isAlive" -> true;
            default -> null;
        });
        final SectorEntityToken pod;

        PodSite(String id) { pod = site(id); entities.add(pod); }

        SectorEntityToken site(String id) {
            var officer = proxy(PersonAPI.class, (name, args) -> "getId".equals(name) ? "officer-" + id : null);
            var special = new SleeperPodsSpecialData(SleeperSpecialType.OFFICER, officer);
            var memory = ApiProxies.memory(new HashMap<>(Map.of(MemFlags.SALVAGE_SEED, 67L, MemFlags.SALVAGE_SPECIAL_DATA, special)));
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getContainingLocation" -> location;
                case "getCustomEntityType" -> "wreck";
                case "getMemoryWithoutUpdate" -> memory;
                case "getLocation" -> new Vector2f(0, 0);
                case "isAlive" -> true;
                default -> null;
            });
        }
    }
}
