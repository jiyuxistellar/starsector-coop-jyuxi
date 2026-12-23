package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.cb.MilitaryCustomBounty;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.career.CoopMilitaryBountyOffers.PREVIEW_FLEET;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopMilitaryBountyPreviewTest {
    private static final String SAVED_PREVIEW = "coop.career.guestMilitaryBountyPreview.v1";

    @Test
    void restoredPreviewRetainsReceiptUntilOwnedTagsAreReleased() {
        try (var room = new Room()) {
            var target = new Fleet();
            target.memory.set(PREVIEW_FLEET, "original");
            target.tag = target.failRemoval = true;
            var unrelated = new Fleet();
            unrelated.memory.set(PREVIEW_FLEET, "later");
            unrelated.tag = true;
            room.data.put(SAVED_PREVIEW, List.of(room.mission, "original", List.of(target.api, unrelated.api)));

            assertDoesNotThrow(room.offers::advance);
            assertTrue(room.data.containsKey(SAVED_PREVIEW));
            assertEquals("original", target.memory.get(PREVIEW_FLEET));

            target.failRemoval = false;
            room.offers.advance();
            assertFalse(room.data.containsKey(SAVED_PREVIEW));
            assertFalse(target.tag);
            assertFalse(target.memory.contains(PREVIEW_FLEET));
            assertTrue(unrelated.tag);
            assertEquals("later", unrelated.memory.get(PREVIEW_FLEET));
            room.offers.advance();
            assertEquals(1, room.mission.aborted);
        }
    }

    @Test
    void anInterruptedReservationCanBeRecoveredBeforeOpeningAnotherOffer() {
        try (var room = new Room()) {
            var first = new Fleet();
            var second = new Fleet();
            second.failAddition = true;
            assertThrows(IllegalStateException.class,
                    () -> room.offers.reserve(SAVED_PREVIEW, room.mission, "original", List.of(first.api, second.api)));
            assertTrue(room.data.containsKey(SAVED_PREVIEW));
            assertTrue(first.tag);
            assertFalse(room.offers.reserve(SAVED_PREVIEW, new Mission(), "later", List.of(new Fleet().api)));

            var reloaded = new CoopMilitaryBountyOffers(room.sector, "host", () -> 10L, (player, market) -> false);
            reloaded.advance();
            assertFalse(first.tag);
            assertFalse(second.tag);
            assertFalse(first.memory.contains(PREVIEW_FLEET));
            assertFalse(second.memory.contains(PREVIEW_FLEET));
            assertTrue(room.data.isEmpty());
            assertEquals(1, room.mission.aborted);
        }
    }

    @Test
    void differentSourcesCanReserveIndependentlyAndRecoverTogether() {
        try (var room = new Room()) {
            var first = new Fleet();
            var second = new Fleet();
            var third = new Fleet();
            String east = SAVED_PREVIEW + ".east";
            String west = SAVED_PREVIEW + ".west";
            String north = SAVED_PREVIEW + ".north";
            assertTrue(room.offers.reserve(east, room.mission, "a", List.of(first.api)));
            assertTrue(room.offers.reserve(west, new Mission(), "b", List.of(second.api)));
            assertFalse(room.offers.reserve(east, new Mission(), "c", List.of(third.api)));
            assertTrue(room.offers.reserve(north, new Mission(), "c", List.of(third.api)));
            first.failRemoval = true;
            room.offers.advance();
            assertTrue(first.tag);
            assertFalse(second.tag);
            assertFalse(third.tag);
            first.failRemoval = false;
            room.offers.advance();
            assertTrue(room.data.isEmpty());
        }
    }

    @Test
    void settledContractsDoNotTakeUpTheNativeBountyQuota() {
        try (var room = new Room()) {
            var rows = CareerBoard.table(room.data,"guestMilitaryBounties");
            for (int index = 0; index < 512; index++) {
                String id = java.util.UUID.randomUUID().toString();
                rows.put("finished-" + index,new CoopGuestMilitaryBounty.Contract(id,"host","A","finished-"+index,
                        "flagship-"+index,1000,0,1L,"","",false,"PAID").encode());
            }
            assertTrue(CoopGuestMilitaryBounty.hasCapacity(room.sector));
            assertEquals(512,CoopGuestMilitaryBounty.contracts(room.sector,"A").size());
            assertTrue(CoopGuestMilitaryBounty.contracts(room.sector,"B").isEmpty());
        }
    }

    @Test
    void nativeUnderworldCreatorIdsAreScopedToTheirOwnContractType() {
        for (String creator : List.of("CBTrader","CBPatrol","CBMercUW")) {
            assertTrue(CoopVanillaRemnantBounty.knownCreatorId("ucb",creator));
            assertFalse(CoopVanillaRemnantBounty.knownCreatorId("mcb",creator));
        }
        assertFalse(CoopVanillaRemnantBounty.knownCreatorId("ucb","CBRemnant"));
    }

    private static final class Fleet {
        final MemoryAPI memory = ApiProxies.memory(new HashMap<>());
        boolean tag;
        boolean failRemoval;
        boolean failAddition;
        final CampaignFleetAPI api = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getMemoryWithoutUpdate" -> memory;
            case "hasTag" -> Tags.NON_CLICKABLE.equals(args[0]) && tag;
            case "addTag" -> {
                if (failAddition) throw new IllegalStateException("native fleet lost during reserve");
                tag = true;
                yield null;
            }
            case "removeTag" -> {
                if (failRemoval) throw new IllegalStateException("native fleet temporarily unavailable");
                tag = false;
                yield null;
            }
            default -> null;
        });
    }

    private static final class Mission extends MilitaryCustomBounty {
        int aborted;
        @Override public void abort() { aborted++; }
    }

    private static final class Room implements AutoCloseable {
        final SectorAPI previousSector = Global.getSector();
        final SettingsAPI previousSettings = Global.getSettings();
        final FactoryAPI previousFactory = Global.getFactory();
        final Map<String, Object> data = new HashMap<>();
        final SectorAPI sector = proxy(SectorAPI.class,
                (method, args) -> method.equals("getPersistentData") ? data : null);
        final Mission mission;
        final CoopMilitaryBountyOffers offers;

        Room() {
            Global.setSector(sector);
            Global.setSettings(ApiProxies.whiteSettings());
            var cargo = proxy(CargoAPI.class, (method, args) -> null);
            Global.setFactory(proxy(FactoryAPI.class, (method, args) -> method.equals("createCargo") ? cargo : null));
            mission = new Mission();
            offers = new CoopMilitaryBountyOffers(sector, "host", () -> 10L, (player, market) -> false);
        }

        @Override public void close() {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
            Global.setFactory(previousFactory);
        }
    }
}
