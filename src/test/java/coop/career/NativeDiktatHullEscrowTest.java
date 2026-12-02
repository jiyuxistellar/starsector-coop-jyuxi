package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.career.NativeDiktatHandoverLedger.Choice.DIRECT;
import static coop.career.NativeDiktatHandoverLedger.Stage.APPROVED;
import static coop.career.NativeDiktatHandoverLedger.Stage.CANCELLED;
import static coop.career.NativeDiktatHandoverLedger.Stage.COMMITTED;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatHullEscrowTest {
    @Test void latestHostCommitMatchesGuestEarlierSaveWithoutReapplyingPersonalEffects() {
        var actor = new Actor();
        var offer = offer("guest");
        var proof = NativeDiktatHandoverLedger.Escrow.capture(offer, "authentic-condition");
        var decision = new NativeDiktatHandoverLedger.Entry(offer, COMMITTED, proof);
        var save = new LinkedHashMap<String, Object>();
        var escrow = new NativeDiktatHullEscrow(save, "campaign", "guest");
        var calls = new AtomicInteger();
        assertSame(actor.ziggurat, actor.members.get(0));
        assertTrue(escrow.reconcile(decision, actor.fleet, ignored -> "earlier-condition", captured -> {
            assertEquals(proof, captured);
            assertFalse(actor.members.contains(actor.ziggurat));
            calls.incrementAndGet();
            return true;
        }));
        var reloaded = new NativeDiktatHullEscrow(save, "campaign", "guest");
        assertTrue(reloaded.reconcile(decision, actor.fleet, ignored -> "authentic-condition", ignored -> fail()));
        assertEquals(proof, reloaded.detach(new NativeDiktatHandoverLedger.Entry(offer,
                NativeDiktatHandoverLedger.Stage.COMMITTING, proof), actor.fleet, ignored -> fail()));
        assertFalse(reloaded.restore(new NativeDiktatHandoverLedger.Entry(offer, CANCELLED, null), actor.fleet,
                (member, condition) -> fail()));
        assertEquals(1, calls.get());
        assertTrue(actor.members.contains(actor.other));
        assertNull(actor.ziggurat.getFleetData());
    }

    @Test void guestEscrowCanReturnOnlyOriginalHullWithValidatedCancellation() {
        var actor = new Actor();
        var offer = offer("guest");
        var save = new LinkedHashMap<String, Object>();
        var escrow = new NativeDiktatHullEscrow(save, "campaign", "guest");
        assertNull(escrow.preview(offer("wrong-guest"), actor.fleet, ignored -> "authentic-condition"));
        var ready = escrow.preview(offer, actor.fleet, ignored -> "authentic-condition");
        assertSame(actor.data, actor.ziggurat.getFleetData());
        var approved = new NativeDiktatHandoverLedger.Entry(offer, APPROVED, ready);
        assertNull(escrow.detach(approved, actor.fleet, ignored -> "changed-condition"));
        var proof = escrow.detach(approved, actor.fleet, ignored -> "authentic-condition");
        assertNotNull(proof);
        assertEquals(proof, escrow.detach(approved, actor.fleet, ignored -> fail()));
        assertEquals(List.of(actor.other), actor.members);
        assertFalse(escrow.restore(new NativeDiktatHandoverLedger.Entry(offer, COMMITTED, proof), actor.fleet,
                (member, condition) -> fail()));
        var cancelled = new NativeDiktatHandoverLedger.Entry(offer, CANCELLED, proof);
        assertFalse(escrow.restore(cancelled, actor.fleet, (member, condition) -> false));
        assertFalse(actor.members.contains(actor.ziggurat));
        assertTrue(escrow.restore(cancelled, actor.fleet, (member, saved) -> {
            assertSame(actor.ziggurat, member);
            assertEquals("authentic-condition", saved);
            return true;
        }));
        assertTrue(escrow.restore(cancelled, actor.fleet, (member, condition) -> fail()));
        assertEquals(List.of(actor.other, actor.ziggurat), actor.members);
    }

    @Test void storedDetachResumesAfterNativeRemoveThrowsAndRejoinUsesExistingOriginal() {
        var actor = new Actor();
        var permit = offer("guest");
        var save = new LinkedHashMap<String, Object>();
        var escrow = new NativeDiktatHullEscrow(save, "campaign", "host", "guest");
        var proof = escrow.preview(permit, actor.fleet, ignored -> "original");
        var approved = new NativeDiktatHandoverLedger.Entry(permit, APPROVED, proof);
        actor.throwAfterRemove = true;
        assertThrows(IllegalStateException.class, () -> escrow.detach(approved, actor.fleet, ignored -> "original"));
        assertEquals(List.of(actor.other), actor.members);
        var reloaded = new NativeDiktatHullEscrow(save, "campaign", "host", "guest");
        var committed = new NativeDiktatHandoverLedger.Entry(permit, COMMITTED, proof);
        assertTrue(reloaded.reconcile(committed, actor.fleet, ignored -> fail(), received -> {
            assertEquals(proof, received);
            return true;
        }));
        assertNull(new NativeDiktatHullEscrow(save, "campaign", "other-host", "guest").pending(committed));
        assertEquals(1, actor.removals);
    }

    private static NativeDiktatHandoverLedger.Offer offer(String player) {
        return new NativeDiktatHandoverLedger.Offer("handover", player, "patrol", "commander", "ziggurat", DIRECT);
    }

    private static final class Actor {
        final List<FleetMemberAPI> members = new ArrayList<>();
        boolean throwAfterRemove;
        int removals;
        final FleetDataAPI data = proxy(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getMembersListCopy" -> new ArrayList<>(members);
            case "removeFleetMember" -> {
                members.remove(args[0]);
                removals++;
                if (throwAfterRemove) throw new IllegalStateException("Simulated interruption");
                yield null;
            }
            case "addFleetMember" -> { members.add((FleetMemberAPI) args[0]); yield null; }
            default -> throw new AssertionError(method);
        });
        final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getFleetData" -> data;
            case "isAlive" -> true;
            case "isDespawning", "isInHyperspaceTransition" -> false;
            case "getBattle" -> null;
            default -> throw new AssertionError(method);
        });
        final FleetMemberAPI ziggurat = ship("ziggurat");
        final FleetMemberAPI other = ship("other");

        private FleetMemberAPI ship(String id) {
            var hull = proxy(ShipHullSpecAPI.class, (method, args) -> "getBaseHullId".equals(method) ? id : null);
            var ship = (FleetMemberAPI) Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),
                    new Class<?>[]{FleetMemberAPI.class}, (self, method, args) -> switch (method.getName()) {
                        case "getId" -> id;
                        case "getHullSpec" -> hull;
                        case "getFleetData" -> members.contains(self) ? data : null;
                        case "equals" -> self == args[0];
                        case "hashCode" -> System.identityHashCode(self);
                        default -> throw new AssertionError(method.getName());
                    });
            members.add(ship);
            return ship;
        }
    }

    @FunctionalInterface private interface Call { Object invoke(String method, Object[] args); }

    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> call.invoke(method.getName(), args)));
    }
}
