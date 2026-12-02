package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.fleet.CoopDiktatHullPresence;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static coop.career.NativeDiktatHandoverLedger.Stage.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatSurrenderRecoveryTest {
    @Test void anOpenNativeFleetEditorKeepsTheApprovedHullInTheOwnersHands() {
        var activeTab = new java.util.concurrent.atomic.AtomicReference<com.fs.starfarer.api.campaign.CoreUITabId>();
        var ui = ApiProxies.proxy(com.fs.starfarer.api.campaign.CampaignUIAPI.class,
                (method,args) -> method.equals("getCurrentCoreTab") ? activeTab.get() : null);
        var fleet = ApiProxies.proxy(CampaignFleetAPI.class,(method,args) -> fail("touched the fleet while it was being edited: " + method));
        var save = new HashMap<String,Object>();
        var current = ApiProxies.proxy(SectorAPI.class,(method,args) -> switch(method) {
            case "getCampaignUI" -> ui;
            case "getPlayerFleet" -> fleet;
            case "getPersistentData" -> save;
            default -> null;
        });
        var previous = Global.getSector();
        try {
            Global.setSector(current);
            var guest = new NativeDiktatSurrenderGuest(current,"campaign","host","guest",new CareerChannel.DiktatRecipient(){});
            var offer = new NativeDiktatHandoverLedger.Offer("ticket","guest","lion","captain","original",NativeDiktatHandoverLedger.Choice.DIRECT);
            var approved = new NativeDiktatHandoverLedger.Entry(offer,APPROVED,NativeDiktatHandoverLedger.Escrow.capture(offer,"condition"));
            for (var tab : List.of(com.fs.starfarer.api.campaign.CoreUITabId.FLEET,com.fs.starfarer.api.campaign.CoreUITabId.REFIT)) {
                activeTab.set(tab);
                assertNull(guest.receive(new NativeDiktatHandoverLedger.Entry(offer,AWAITING_CAPTAIN,null)));
                assertNull(guest.receive(approved));
            }
            activeTab.set(null);
            assertFalse(NativeDiktatSurrenderGuest.editingFleet(current));
        } finally { Global.setSector(previous); }
    }

    @Test void readsNativeDepartureAndDoesNotAddHullTwiceWhenFollowupIsInterrupted() {
        var game = new Patrol();
        var previous = Global.getSector();
        var previousSettings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setSector(game.sector);
        CoopGuestMirrorHandle.publish("guest", game.guest);
        try {
            var ledger = new NativeDiktatHandoverLedger(game.save, "campaign");
            var host = new NativeDiktatSurrender(game.sector, ledger, target -> false, (player, member) -> game.presence);
            var scene = NativeDiktatDialogue.read(game.memory,
                    new NativeDiktatDialogue.Contact("guest", "patrol", "commander", "member"));
            var offer = host.offer("guest", game.patrol, "member", NativeDiktatHandoverLedger.Choice.DIRECT, scene, "");
            assertNotNull(offer);
            assertTrue(host.cards("other").isEmpty());
            assertEquals(NativeDiktatSurrender.WITHDRAW, host.cards("guest").get(0).choices().get(0).id());
            var proof = NativeDiktatHandoverLedger.Escrow.capture(offer, "snapshot");
            assertNull(host.approve("other", proof, (given, condition) -> fail(), (member, condition) -> fail()));
            assertEquals(APPROVED, host.approve("guest", proof, (given, condition) -> game.ship,
                    (member, condition) -> true).stage());
            assertEquals(0, game.added);
            game.presence = CoopDiktatHullPresence.UNKNOWN;
            assertEquals(ESCROWED, host.acceptEscrow("guest", proof, (given, condition) -> fail(),
                    (member, condition) -> fail(), given -> fail()).stage());
            assertEquals(0, game.added);

            game.presence = CoopDiktatHullPresence.ABSENT;
            game.allowDeparture = false;
            assertEquals(COMMITTING, host.acceptEscrow("guest", proof, (given, condition) -> game.ship,
                    (member, condition) -> true, given -> fail()).stage());
            assertEquals(List.of(), host.cards("guest").get(0).choices());
            assertEquals(1, game.added);
            game.allowDeparture = true;
            assertEquals(COMMITTING, host.acceptEscrow("guest", proof, (given, condition) -> fail(),
                    (member, condition) -> fail(), given -> false).stage());
            assertEquals(FleetAssignment.GO_TO_LOCATION_AND_DESPAWN, game.assignment);
            game.members.clear();
            assertEquals(COMMITTING, host.acceptEscrow("guest", proof, (given, condition) -> fail(),
                    (member, condition) -> fail(), given -> fail()).stage());
            game.members.add(game.ship);
            assertEquals(COMMITTED, host.acceptEscrow("guest", proof, (given, condition) -> fail(),
                    (member, condition) -> fail(), given -> true).stage());
            var acknowledged = host.acceptEscrow("guest", proof, (given, condition) -> fail(),
                    (member, condition) -> fail(), given -> fail());
            assertTrue(host.acknowledges("guest", acknowledged));
            assertFalse(host.acknowledges("other", acknowledged));
            assertEquals(1, game.added);
        } finally {
            CoopGuestMirrorHandle.clearIfSame("guest", game.guest);
            Global.setSector(previous);
            Global.setSettings(previousSettings);
        }
    }

    @Test void waitsForTheOwnersNativeAssignmentThenTransfersOnlyTheNewlyApprovedCondition() {
        var game = new Patrol();
        var oldSector = Global.getSector();
        var oldSettings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        Global.setSector(game.sector);
        CoopGuestMirrorHandle.publish("guest", game.guest);
        try {
            var ledger = new NativeDiktatHandoverLedger(game.save, "campaign");
            var host = new NativeDiktatSurrender(game.sector, ledger, target -> false, (player, member) -> game.presence);
            var scene = NativeDiktatDialogue.read(game.memory, new NativeDiktatDialogue.Contact("guest","patrol","commander","member"));
            var permit = host.offer("guest",game.patrol,"member",NativeDiktatHandoverLedger.Choice.DIRECT,scene,"");
            var former = NativeDiktatHandoverLedger.Escrow.capture(permit,"player-aboard");
            assertEquals(AWAITING_CAPTAIN,host.approveOwner("guest",former,ignored->false).stage());
            assertFalse(host.holds("patrol"));
            var card = host.cards("guest").get(0);
            assertTrue(card.choices().stream().anyMatch(choice->NativeDiktatSurrender.CREW_ASSIGNMENTS.equals(choice.id())));
            assertTrue(host.cards("bystander").isEmpty());
            host.maintainOwnerFences();
            var crewChanged = NativeDiktatHandoverLedger.Escrow.capture(permit,"native-captain-reassigned");
            assertEquals(APPROVED,host.approve("guest",crewChanged,(offer,raw)->game.ship,(ship,raw)->raw.equals(crewChanged.condition())).stage());
            assertTrue(host.holds("patrol"));
            assertNull(host.acceptEscrow("guest",former,(offer,raw)->fail(),(ship,raw)->fail(),offer->fail()));
            game.presence = CoopDiktatHullPresence.ABSENT;
            game.allowDeparture = true;
            assertEquals(COMMITTED,host.acceptEscrow("guest",crewChanged,(offer,raw)->game.ship,(ship,raw)->true,offer->true).stage());
            assertEquals(COMMITTED,host.acceptEscrow("guest",crewChanged,(offer,raw)->fail(),(ship,raw)->fail(),offer->fail()).stage());
            assertEquals(1,game.added);
        } finally {
            CoopGuestMirrorHandle.clearIfSame("guest",game.guest);
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    @Test void permitsOnlyTheOwnerToWithdrawAnOfferedHandover() {
        var game = new Patrol();
        var ledger = new NativeDiktatHandoverLedger(game.save, "campaign");
        var offer = new NativeDiktatHandoverLedger.Offer("token", "guest", "patrol", "commander", "member",
                NativeDiktatHandoverLedger.Choice.DIRECT);
        assertTrue(ledger.offer(offer));
        var host = new NativeDiktatSurrender(game.sector, ledger, target -> false, (player, member) -> game.presence);
        var board = new CareerBoard(game.save, new CareerBoard.Actions() {
            @Override public List<CareerBoard.Card> view(String player) { return host.cards(player); }
            @Override public String execute(String player, CareerBoard.Card card, String option) { return host.withdrawOffer(player, card); }
        });
        var card = host.cards("guest").get(0);
        assertEquals("可用操作已变化，请刷新", board.apply("other", "withdraw", card.id(), card.revision(), NativeDiktatSurrender.WITHDRAW));
        assertTrue(host.holds("patrol"));
        String response = board.apply("guest", "withdraw", card.id(), card.revision(), NativeDiktatSurrender.WITHDRAW);
        assertEquals(response, board.apply("guest", "withdraw", card.id(), card.revision(), NativeDiktatSurrender.WITHDRAW));
        assertEquals(CANCELLED, ledger.entry("guest", "token").stage());
        assertFalse(host.holds("patrol"));
    }

    @Test void arrivalWaitsForTheEncounterAndTheReturnReceiptEvenAfterTheRoomPatrolIsGone() {
        var game = new Patrol();
        game.patrolPresent = false;
        var ledger = new NativeDiktatHandoverLedger(game.save, "campaign");
        var offer = acceptedOwner(ledger);
        var proof = ledger.entry("guest", offer.token()).escrow();
        var encounterHeld = new AtomicBoolean(true);
        var host = new NativeDiktatSurrender(game.sector, ledger, target -> encounterHeld.get(), (player, member) -> game.presence);
        var arrival = new NativeDiktatHandoverLedger.OwnerTerminal("REACHED_DESTINATION", "sindria");

        assertNull(host.ownerFinished("guest", proof, arrival, target -> fail()));
        assertEquals(OWNER_ATTACHED, ledger.entry("guest", offer.token()).stage());
        var damage = new NativeDiktatBattleProof.Damage("round-a", "guest-b", Set.of("escort"),
                Map.of(offer.member(), new NativeDiktatBattleProof.Injury(.48f, .73f)));
        assertTrue(NativeDiktatBattleProof.retainDamage(game.save, offer, damage));
        encounterHeld.set(false);
        assertNull(host.ownerFinished("guest", proof, arrival, target -> fail()));
        assertEquals(OWNER_ATTACHED, ledger.entry("guest", offer.token()).stage());

        assertFalse(host.acknowledgeBattleDamage("guest-b", proof, damage));
        assertTrue(host.acknowledgeBattleDamage("guest", proof, damage));
        assertEquals(COMMITTED, host.ownerFinished("guest", proof, arrival, target -> fail()).stage());
        assertEquals(COMMITTED, host.ownerFinished("guest", proof, arrival, target -> fail()).stage());
    }

    @Test void aPreviouslyRecordedArrivalCannotReleaseARestoredEncounter() {
        var game = new Patrol();
        game.patrolPresent = false;
        var ledger = new NativeDiktatHandoverLedger(game.save, "campaign");
        var offer = acceptedOwner(ledger);
        var proof = ledger.entry("guest", offer.token()).escrow();
        var sealedArrival = ledger.ownerTerminal("guest", proof,
                new NativeDiktatHandoverLedger.OwnerTerminal("REACHED_DESTINATION", "sindria"));
        var encounterHeld = new AtomicBoolean(true);
        var host = new NativeDiktatSurrender(game.sector, ledger, target -> encounterHeld.get(), (player, member) -> game.presence);
        assertEquals(sealedArrival, host.finishOwner(sealedArrival));
        assertTrue(host.holds(offer.patrol()));
        encounterHeld.set(false);
        assertEquals(COMMITTED, host.finishOwner(sealedArrival).stage());
        assertFalse(host.holds(offer.patrol()));
    }

    private static NativeDiktatHandoverLedger.Offer acceptedOwner(NativeDiktatHandoverLedger ledger) {
        var offer = new NativeDiktatHandoverLedger.Offer("transfer", "guest", "patrol", "commander", "member",
                NativeDiktatHandoverLedger.Choice.DIRECT);
        var proof = NativeDiktatHandoverLedger.Escrow.capture(offer, "original-hull");
        var route = new NativeDiktatRecipientRoute("sindria", "sindria", "askonia",
                new NativeKantaParley.Contact("commander", "", "", "MALE", Factions.DIKTAT, "", "", ""));
        assertTrue(ledger.offer(offer));
        assertTrue(ledger.approve(offer.owner(), proof, route));
        assertTrue(ledger.escrow(offer.owner(), proof));
        assertEquals(OWNER_AUTHORIZED, ledger.authorizeOwner(offer.owner(), proof, route).stage());
        assertEquals(OWNER_ATTACHED, ledger.ownerAttached(offer.owner(), proof).stage());
        return offer;
    }

    private static final class Patrol {
        final Map<String, Object> save = new HashMap<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        final LocationAPI location = ApiProxies.proxy(LocationAPI.class, (method, args) ->
                "createToken".equals(method) ? ApiProxies.proxy(SectorEntityToken.class, (name, input) -> null) : null);
        final FactionAPI faction = ApiProxies.proxy(FactionAPI.class, (method, args) -> "getId".equals(method) ? Factions.DIKTAT : null);
        final PersonAPI commander = ApiProxies.proxy(PersonAPI.class, (method, args) -> "getId".equals(method) ? "commander" : null);
        final CampaignFleetAPI guest = ApiProxies.proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            case "isAlive" -> true;
            default -> null;
        });
        final ArrayList<FleetMemberAPI> members = new ArrayList<>();
        int added;
        boolean allowDeparture;
        boolean patrolPresent = true;
        FleetAssignment assignment = FleetAssignment.INTERCEPT;
        SectorEntityToken assignmentTarget = guest;
        CoopDiktatHullPresence presence = CoopDiktatHullPresence.PRESENT;
        final FleetDataAPI recipient = ApiProxies.proxy(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getMembersListCopy" -> new ArrayList<>(members);
            case "addFleetMember" -> { members.add((FleetMemberAPI) args[0]); added++; yield null; }
            default -> null;
        });
        final FleetMemberAPI ship = ApiProxies.proxy(FleetMemberAPI.class, (method, args) -> switch (method) {
            case "getFleetData" -> members.isEmpty() ? null : recipient;
            case "getId" -> "member";
            default -> null;
        });
        final CampaignFleetAPI patrol = ApiProxies.proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId" -> "patrol";
            case "getMemoryWithoutUpdate" -> memory;
            case "getFaction" -> faction;
            case "getCommander" -> commander;
            case "getFleetData" -> recipient;
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            case "isAlive" -> true;
            case "getCurrentAssignment" -> assignment == null ? null : ApiProxies.proxy(FleetAssignmentDataAPI.class,
                    (name, arguments) -> switch (name) {
                        case "getAssignment" -> assignment;
                        case "getTarget" -> assignmentTarget;
                        default -> null;
                    });
            case "clearAssignments" -> { assignment = null; assignmentTarget = null; yield null; }
            case "addAssignment" -> {
                if (allowDeparture) { assignment = (FleetAssignment) args[0]; assignmentTarget = (SectorEntityToken) args[1]; }
                yield null;
            }
            default -> null;
        });
        final SectorAPI sector = ApiProxies.proxy(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> save;
            case "getEntityById" -> patrolPresent && "patrol".equals(args[0]) ? patrol : null;
            case "getHyperspace" -> location;
            case "getEconomy" -> ApiProxies.proxy(EconomyAPI.class, (name, arguments) -> null);
            case "getScripts" -> List.of();
            default -> null;
        });

        Patrol() {
            memory.set(NativeZigguratPostPatrol.OWNER, "guest");
            memory.set(NativeZigguratPostPatrol.MEMBER, "member");
            memory.set(NativeZigguratPostPatrol.SCHEDULE, "member.DIKTAT");
            memory.set(NativeZigguratPostPatrol.Branch.DIKTAT.flag, true);
        }
    }
}
