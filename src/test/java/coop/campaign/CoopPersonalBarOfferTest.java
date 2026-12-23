package coop.campaign;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CoopPersonalBarOfferTest {
    private static final List<String> OFFERS = List.of("CorruptPLClerkSuppliesBarEvent", "DiktatLobsterBarEvent",
            "LuddicCraftBarEvent", "LuddicFarmerBarEvent", "QuartermasterCargoSwapBarEvent",
            "TriTachLoanBarEvent", "TriTachMajorLoanBarEvent", "ScientistAICoreBarEvent",
            "PlanetaryShieldBarEvent", "HistorianBarEvent");

    @Test
    void nativeOfferTypesUseTheHostsSeedAndKeepTheStockIdentity() {
        for (var id : OFFERS) {
            var event = CoopPersonalBarOffer.create(CoopMissionBoardSync.Entry.barOffer(id, id, 98, "", 10));
            assertNotNull(event);
            assertEquals(id, event.getBarEventId());
            assertEquals(id, event.getClass().getSuperclass().getSimpleName());
            assertTrue(CoopBarSync.writeEventSeed(event, 98L));
            assertEquals(98L, CoopBarSync.readEventSeed(event));
            assertNull(CoopPersonalBarOffer.create(CoopMissionBoardSync.Entry.barOffer(id, "OtherType", 98, "", 10)));
        }
    }

    @Test
    void rebroadcastRetainsOtherSeatsAndNewOffersButCannotRepeatAnyCompletedOrInterruptedSale() {
        var save = new HashMap<String, Object>();
        var purchases = new AtomicInteger();
        for (var id : OFFERS) {
            for (var player : List.of("host", "A", "B", "C")) {
                assertFalse(CoopPersonalBarOffer.consumed(save, "room", player, id, 98));
                assertTrue(CoopPersonalBarOffer.once(save, "room", player, id, 98, purchases::incrementAndGet));
                assertTrue(CoopPersonalBarOffer.consumed(save, "room", player, id, 98));
                assertFalse(CoopPersonalBarOffer.once(save, "room", player, id, 98, () -> fail("duplicate")));
                assertFalse(CoopPersonalBarOffer.consumed(save, "room", player, id, 99));
                assertFalse(CoopPersonalBarOffer.consumed(save, "other", player, id, 98));
            }
        }
        assertEquals(4 * OFFERS.size(), purchases.get());
        assertThrows(IllegalStateException.class, () -> CoopPersonalBarOffer.once(save, "room", "B", OFFERS.get(0), 99,
                () -> { throw new IllegalStateException("native callback partially processed"); }));
        assertFalse(CoopPersonalBarOffer.once(save, "room", "B", OFFERS.get(0), 99, () -> fail("unknown outcome")));
    }

    @Test void theHostsCompletedPurchasePreservesTheOtherSeatsOriginalQuotesUntilTheNativeExpiry() {
        var slots = new java.util.LinkedHashMap<String, CoopBarPoolCapture.PersonalQuote>();
        var originals = OFFERS.stream().map(id -> CoopMissionBoardSync.Entry.barOffer(id, id, 125, "port", 5)).toList();
        assertEquals(originals, CoopBarPoolCapture.personalQuotes(originals, slots, 100, at -> 0));
        assertEquals(originals, CoopBarPoolCapture.personalQuotes(List.of(), slots, 104, at -> 104 - at));
        var replacement = CoopMissionBoardSync.Entry.barOffer(OFFERS.get(0), OFFERS.get(0), 126, "port", 8);
        assertEquals(List.of(replacement), CoopBarPoolCapture.personalQuotes(List.of(replacement), slots, 105, at -> 105 - at));
        assertEquals(List.of(replacement), CoopBarPoolCapture.personalQuotes(List.of(), slots, 110, at -> 110 - at));
        assertTrue(CoopBarPoolCapture.personalQuotes(List.of(), slots, 113, at -> 113 - at).isEmpty());
    }

    @Test void oldRejectedLoansAcceptBothInitialNativePricesButNotAnExtendedBalance() {
        for (int principal : List.of(200_000, 250_000, 1_000_000, 1_500_000)) {
            assertTrue(CoopRejectedBarLoan.freshTerms(principal, principal * 3 / 2));
            assertTrue(CoopRejectedBarLoan.freshTerms(principal, principal * 5 / 4));
            assertFalse(CoopRejectedBarLoan.freshTerms(principal, principal * 2));
            assertFalse(CoopRejectedBarLoan.freshTerms(principal, principal));
        }
    }
}
