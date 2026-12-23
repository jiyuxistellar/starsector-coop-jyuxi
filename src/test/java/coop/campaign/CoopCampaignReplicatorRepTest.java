package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import coop.testing.RecordingNetService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static coop.testing.ProxyDefaults.defaultValue;
import static coop.testing.TestSessions.activeGuestSession;
import static coop.testing.TestSessions.activeHostSession;

class CoopCampaignReplicatorRepTest {

    @AfterEach
    void clearGlobalSector() {
        Global.setSector(null);
    }

    @Test
    void guestPersonReputationChangeReportsDeltaToHost() {
        RecordingNetService service = new RecordingNetService(CoopConnectionRole.GUEST);
        CoopCampaignReplicator replicator = new CoopCampaignReplicator(
                service, activeGuestSession(), () -> 1234L);

        replicator.onPlayerReputationChange(person("p_contact", null), -0.03f);

        assertEquals(1, service.sent.size());
        CoopMessages.Message message = service.sent.get(0);
        assertEquals(CoopMessages.Type.GUEST_REP_DELTA, message.type());
        assertEquals("PERSON", CoopMessages.requiredPayloadString(message, "targetType"));
        assertEquals("p_contact", CoopMessages.requiredPayloadString(message, "targetId"));
        assertEquals(-0.03f, CoopMessages.requiredPayloadFloat(message, "delta"));
    }

    @Test
    void hostAppliesGuestPersonDeltaAndRebroadcastsCanonicalResult() {
        RecordingNetService service = new RecordingNetService(CoopConnectionRole.HOST);
        RecordingRelationship relationship = new RecordingRelationship(0.1f);
        PersonAPI person = person("p_contact", relationship.proxy());
        Global.setSector(sectorWithPerson(person));
        CoopCampaignReplicator replicator = new CoopCampaignReplicator(
                service, activeHostSession(), () -> 5678L);

        replicator.handle(CoopMessages.guestRepDelta(
                "session-a", 7L, 5000L, "PERSON", "p_contact", -0.25f));

        assertEquals(-0.15f, relationship.rel, 0.0001f);
        assertEquals(1, service.sent.size());
        CoopMessages.Message message = service.sent.get(0);
        assertEquals(CoopMessages.Type.REP_DELTA, message.type());
        assertEquals("PERSON", CoopMessages.requiredPayloadString(message, "targetType"));
        assertEquals("p_contact", CoopMessages.requiredPayloadString(message, "targetId"));
        assertEquals(-0.25f, CoopMessages.requiredPayloadFloat(message, "delta"));
        assertEquals(-0.15f, CoopMessages.requiredPayloadFloat(message, "resultingValue"), 0.0001f);
    }

    @Test
    void personalFactionAndNativeCommanderReputationNeverForwardAndSurviveHostRefreshAndReload() {
        var f = new GuestStanding();
        Global.setSector(f.sector);
        assertEquals("APPLIED", CoopPersonalReputation.applyFaction(f.sector, "guest-player", "resign", "original",
                "sindrian_diktat", -.10f, null));
        assertThrows(IllegalStateException.class, () -> CoopPersonalReputation.capturePerson(f.sector, "guest-player",
                "paid-parley", "original", f.contact, .30f, RepLevel.COOPERATIVE, () -> {
                    f.contactStanding.rel += .30f;
                    f.replicator.onPlayerReputationChange(f.contact, .30f);
                    throw new IllegalStateException("dialog ended after native reputation changed");
                }));
        assertTrue(f.wire.sent.isEmpty());
        assertEquals(.30f, f.factionStanding, .0001f);
        assertEquals(.40f, f.contactStanding.rel, .0001f);

        // Host resends canonical standing after the authenticated actor reconnects. The live value
        // proves the interrupted original callback did land. Replaying its receipt must not redo it.
        f.replicator = new CoopCampaignReplicator(f.wire, activeGuestSession(), () -> 62000L);
        f.replicator.handle(CoopMessages.repDelta("session-a", 1L, 10L, "PERSON", "p_contact", .10f, .20f));
        f.replicator.handle(CoopMessages.repDelta("session-a", 2L, 10L, "FACTION", "sindrian_diktat", .12f, .52f));
        f.replicator.handle(CoopMessages.playerRepSnapshot("session-a", 3L, 11L,
                CoopRepDelta.encodeFactionStandings(Map.of("sindrian_diktat", .60f))));
        f.replicator.tickPlayerRepSync();
        assertEquals(.50f, f.factionStanding, .0001f);
        assertEquals(.50f, f.contactStanding.rel, .0001f);
        assertEquals("APPLIED", CoopPersonalReputation.capturePerson(f.sector, "guest-player", "paid-parley",
                "original", f.contact, .30f, RepLevel.COOPERATIVE, () -> { throw new AssertionError("native replay"); }));
        assertEquals("APPLIED", CoopPersonalReputation.applyFaction(f.sector, "guest-player", "resign", "original",
                "sindrian_diktat", -.10f, null));
        assertEquals("REVIEW", CoopPersonalReputation.applyFaction(f.sector, "guest-player", "resign", "changed",
                "sindrian_diktat", -.20f, null));
        assertEquals(.60f, CoopPersonalReputation.project(f.sector, "other-guest", CoopRepDelta.TargetType.FACTION,
                "sindrian_diktat", .60f, .60f));
        // The periodic non-player sync is mandatory, and cannot carry personal deltas.
        assertEquals(1,f.wire.sent.size());
        var poll=f.wire.sent.get(0);
        assertEquals(CoopMessages.Type.FACTION_REL_DELTA,poll.type());
        assertEquals("ASK",CoopMessages.requiredPayloadString(poll,"diplomacySync"));
        assertEquals(java.util.Set.of("diplomacySync","lease","nonce","after","term","proof"),
                CoopMessages.payload(poll).raw().keySet());

        f.replicator.onPlayerReputationChange("sindrian_diktat", .02f);
        assertEquals(2,f.wire.sent.size());
        assertEquals(CoopMessages.Type.GUEST_REP_DELTA, f.wire.sent.get(1).type());
    }

    @Test
    void lateMatchingDiplomacyDoesNotCertifyARejectedOrHalfWrittenNativeLine() {
        for(String status:java.util.List.of("APPLYING","REVIEW","UNCERTAIN")){
            for(float value:new float[]{.1f,.4f,.2f}){
                var f=new GuestStanding();
                Global.setSector(f.sector);
                var rows=new HashMap<String,String>();
                String id="original.military-standing.0";
                rows.put(id,coop.compat.CoopNexCommandLedger.json(Map.of("state",status,"target",
                    CoopRepDelta.relationshipKey(CoopRepDelta.TargetType.PERSON,"p_contact"),
                    "proof","original","before","0.1","after","0.4")));
                f.save.put("coop.personalReputation.v1.guest-player",rows);
                f.contactStanding.rel=value;
                assertEquals(value,CoopPersonalReputation.project(f.sector,"guest-player",
                    CoopRepDelta.TargetType.PERSON,"p_contact",.6f,value),.00001f);
                assertEquals("REVIEW",CoopPersonalReputation.capturePerson(f.sector,"guest-player",id,
                    "original",f.contact,.30f,RepLevel.COOPERATIVE,()->{throw new AssertionError("unguarded replay");}));
                assertEquals(.60f,CoopPersonalReputation.project(f.sector,"other",CoopRepDelta.TargetType.PERSON,
                    "p_contact",.60f,.60f),.0001f);
            }
        }
    }

    @Test void noInferenceFromASeparateAdjustmentWithTheSameFinalAmount(){
        var f=new GuestStanding();
        Global.setSector(f.sector);
        assertEquals("REVIEW",CoopPersonalReputation.capturePerson(f.sector,"guest-player","contract",
                "original",f.contact,.3f,RepLevel.COOPERATIVE,()->{f.contactStanding.rel+=.1f;return true;}));
        f.contactStanding.rel+=.2f;
        assertEquals("REVIEW",CoopPersonalReputation.capturePerson(f.sector,"guest-player","contract",
                "original",f.contact,.3f,RepLevel.COOPERATIVE,()->{throw new AssertionError("second grant");}));
    }

    private static final class GuestStanding {
        final RecordingNetService wire = new RecordingNetService(CoopConnectionRole.GUEST);
        CoopCampaignReplicator replicator = new CoopCampaignReplicator(wire, activeGuestSession(), () -> 1000L);
        final RecordingRelationship contactStanding = new RecordingRelationship(.10f);
        final PersonAPI contact = person("p_contact", contactStanding.proxy());
        final Map<String, Object> save = new HashMap<>();
        float factionStanding = .40f;
        final FactionAPI player = (FactionAPI) Proxy.newProxyInstance(FactionAPI.class.getClassLoader(),
                new Class<?>[]{FactionAPI.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getRelationship" -> factionStanding;
                    case "setRelationship" -> { factionStanding = (float) args[1]; yield null; }
                    default -> defaultValue(method.getReturnType());
                });
        final FactionAPI diktat = (FactionAPI) Proxy.newProxyInstance(FactionAPI.class.getClassLoader(),
                new Class<?>[]{FactionAPI.class}, (proxy, method, args) -> defaultValue(method.getReturnType()));
        final SectorAPI original = sectorWithPerson(contact);
        final SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getPersistentData" -> save;
                    case "getPlayerFaction" -> player;
                    case "getFaction" -> "sindrian_diktat".equals(args[0]) ? diktat : null;
                    case "getImportantPeople" -> original.getImportantPeople();
                    case "adjustPlayerReputation" -> {
                        var effect = (CustomRepImpact) ((RepActionEnvelope) args[0]).param;
                        factionStanding += effect.delta;
                        replicator.onPlayerReputationChange((String) args[1], effect.delta);
                        yield new ReputationAdjustmentResult(effect.delta);
                    }
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static PersonAPI person(String id, RelationshipAPI relationship) {
        return (PersonAPI) Proxy.newProxyInstance(
                PersonAPI.class.getClassLoader(),
                new Class<?>[]{PersonAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getId" -> id;
                    case "getRelToPlayer" -> relationship;
                    case "toString" -> "Person[" + id + "]";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static SectorAPI sectorWithPerson(PersonAPI person) {
        ImportantPeopleAPI importantPeople = (ImportantPeopleAPI) Proxy.newProxyInstance(
                ImportantPeopleAPI.class.getClassLoader(),
                new Class<?>[]{ImportantPeopleAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPerson" -> person.getId().equals(args[0]) ? person : null;
                    case "toString" -> "ImportantPeople";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
        return (SectorAPI) Proxy.newProxyInstance(
                SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getImportantPeople" -> importantPeople;
                    case "toString" -> "Sector";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static final class RecordingRelationship {
        private float rel;

        private RecordingRelationship(float rel) {
            this.rel = rel;
        }

        private RelationshipAPI proxy() {
            return (RelationshipAPI) Proxy.newProxyInstance(
                    RelationshipAPI.class.getClassLoader(),
                    new Class<?>[]{RelationshipAPI.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getRel" -> rel;
                        case "setRel" -> {
                            rel = (float) args[0];
                            yield null;
                        }
                        case "toString" -> "Relationship[" + rel + "]";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

}
