package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel.BountyResult;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel.BountyResultType;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.LuddicPathBaseBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathCellsIntel;
import com.fs.starfarer.api.impl.campaign.intel.bases.PirateBaseIntel.BaseBountyData;
import coop.campaign.CoopBarSync;
import coop.combat.CoopStationFleetIdentity;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopPatherBaseBountyTest {
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();

    @BeforeEach void config() {
        Global.setSettings(proxy(SettingsAPI.class,(m,a) -> switch (m) {
            case "getFloat" -> switch ((String) a[0]) {
                case "luddicPathBaseBountySmall" -> 100000f;
                case "unitsPerLightYear" -> 2000f;
                default -> 0f;
            };
            case "getUnitsPerLightYear" -> 2000f;
            default -> null;
        }));
    }

    @AfterEach void reset() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test void actualPatherQuotePaysTheOriginalGuestAfterVictoryAndColdReturn() throws Exception {
        var world = new World();
        var offer = world.postBounty();
        assertEquals(180f,offer.bountyDuration);
        assertSame(world.issuer,offer.bountyFaction);
        assertTrue(offer.baseBounty >= 90000 && offer.baseBounty <= 110000);
        var publicOffer = CoopRegionalBountyIntel.Offer.parse(((List<?>) CoopJson.parse(CoopRegionalBountyIntel.snapshot(world.sector))).get(0));
        assertEquals((int)offer.baseBounty,(int)publicOffer.rate());
        assertEquals(CoopRegionalBountyIntel.Kind.PATHER_BASE,publicOffer.kind());
        var mirror = new World();
        CoopRegionalBountyIntel.reconcile(mirror.sector,coop.compat.CoopNexCommandLedger.json(List.of(publicOffer.wire())));
        assertSame(mirror.baseSite,mirror.intel.stream().filter(CoopRegionalBountyIntel.class::isInstance).findFirst().orElseThrow().getMapLocation(null));
        Global.setSector(world.sector);

        String target = world.bind();
        CoopEncounterRounds.confirmDefeat(world.save,"round","observer",target,190L);
        CoopPatherBaseBounty.witness(world.sector,"H","round","observer",target);
        CoopPatherBaseBounty.advance(world.sector,"H");
        assertTrue(world.effects("A").isEmpty());
        assertTrue(world.effects("observer").isEmpty());
        offer.bountyElapsedDays = 179.5f;
        CoopEncounterRounds.confirmDefeat(world.save,"round","A",target,191L);
        CoopPatherBaseBounty.witness(world.sector,"H","round","A",target);
        world.endOffer();
        CoopPatherBaseBounty.advance(world.sector,"H");
        assertTrue(world.effects("A").isEmpty());
        CoopEncounterRounds.recordReturnOutcome(world.save,"round","A",true);
        CoopEncounterRounds.settleDefeatReturn(world.save,"round","A",target);
        var oldSave = new LinkedHashMap<>(world.save);
        var reloaded = proxy(SectorAPI.class,(m,a) -> "getPersistentData".equals(m) ? oldSave : null);
        CoopPatherBaseBounty.advance(reloaded,"H");
        CoopPatherBaseBounty.advance(reloaded,"H");
        var effects = new CareerTransfers(oldSave,"H");
        var receipt = effects.pending("A");
        assertEquals(2,receipt.size());
        assertEquals((int)offer.baseBounty,receipt.stream().filter(e -> e.kind().equals("CREDITS")).findFirst().orElseThrow().quantity());
        var reputation = receipt.stream().filter(e -> e.kind().equals(PersonalStoryStanding.KIND)).findFirst().orElseThrow();
        var standing = CoopJson.parseObject(reputation.payload());
        assertEquals(Factions.HEGEMONY,standing.get("faction"));
        assertEquals(offer.repChange,Float.valueOf((String)standing.get("delta")));
        assertTrue(effects.pending("observer").isEmpty());
        assertTrue(effects.pending("H").isEmpty());
    }

    @ParameterizedTest @ValueSource(strings = {"deadline","replacement","lost","native-paid"})
    void expiredOrWrongNativeResultsDoNotPayTheDelegatedSeat(String caseName) throws Exception {
        var world = new World();
        var offer = world.postBounty();
        String target = world.bind();
        if ("deadline".equals(caseName)) {
            offer.bountyElapsedDays = offer.bountyDuration + .01f;
            world.endOffer();
        }
        if ("replacement".equals(caseName)) world.stationFlags.set(MemFlags.STATION_FLEET,world.station("replacement"));
        if ("native-paid".equals(caseName)) field(world.base,"result",new BountyResult(BountyResultType.END_PLAYER_BOUNTY,100000,null));
        CoopEncounterRounds.confirmDefeat(world.save,"round","A",target,191L);
        CoopPatherBaseBounty.witness(world.sector,"H","round","A",target);
        CoopEncounterRounds.recordReturnOutcome(world.save,"round","A",!"lost".equals(caseName));
        CoopEncounterRounds.settleDefeatReturn(world.save,"round","A",target);
        CoopPatherBaseBounty.advance(world.sector,"H");
        assertTrue(world.effects("A").isEmpty());
        if ("deadline".equals(caseName)) assertEquals("[]",CoopRegionalBountyIntel.snapshot(world.sector));
    }

    @Test void twoVisitorsCannotBuyTheSameNativeCellLeadAndTheOriginalPaymentSurvivesDisconnect() throws Exception {
        var world = new World();
        var event = new LuddicPathBaseBarEvent(world.base);
        assertTrue(CoopBarSync.writeEventSeed(event,1071L));
        PortsideBarData.getInstance().addEvent(event);
        assertTrue(event.shouldShowAtMarket(world.port));
        var buyer = world.visitor();
        var observer = world.visitor();
        CoopGuestMirrorHandle.publish("A",buyer);
        CoopGuestMirrorHandle.publish("observer",observer);
        try {
            var transfers = new CareerTransfers(world.save,"H");
            var rumors = new CareerBaseRumors(world.sector,"H",transfers);
            rumors.visit("A",Map.of("rumorPort","city"));
            rumors.visit("observer",Map.of("rumorPort","city"));
            var choice = rumors.cards("A").get(0);
            var other = rumors.cards("observer").get(0);
            assertEquals("已向消息人询问",rumors.execute("A",choice,"ask"));
            assertEquals("此处已没有这条传闻",rumors.execute("observer",other,"ask"));
            var debit = transfers.pending("A").get(0);
            assertEquals(-LuddicPathBaseBarEvent.COST,debit.quantity());
            assertTrue(transfers.pending("observer").isEmpty());
            CoopGuestMirrorHandle.clearIfSame("A",buyer);
            var loaded = new CareerBaseRumors(world.sector,"H",transfers);
            transfers.acknowledge("A",debit.id(),"APPLIED");
            loaded.advance();
            loaded.advance();
            assertTrue(world.base.isPlayerVisible());
            assertTrue(transfers.pending("A").isEmpty());
            assertEquals("A",loaded.cards("observer").get(0).owner());
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A",buyer);
            CoopGuestMirrorHandle.clearIfSame("observer",observer);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void invalidatedNativeQuoteRefundsTheOriginalPayerOnceAfterReconnect(boolean baseDestroyed) throws Exception {
        var world = new World();
        var event = new LuddicPathBaseBarEvent(world.base);
        assertTrue(CoopBarSync.writeEventSeed(event, 1071L));
        PortsideBarData.getInstance().addEvent(event);
        var buyer = new CareerAssetCheckpointTest.Assets("A", 35_000);
        var other = new CareerAssetCheckpointTest.Assets("B", 45_750);
        var buyerMirror = world.visitor();
        var otherMirror = world.visitor();
        CoopGuestMirrorHandle.publish("A", buyerMirror);
        CoopGuestMirrorHandle.publish("B", otherMirror);
        try {
            var host = new CareerTransfers(world.save, "H");
            var rumors = new CareerBaseRumors(world.sector, "H", host);
            var atBar = Map.<String, Object>of("rumorPort", "city");
            rumors.visit("A", atBar);
            rumors.visit("B", atBar);
            var original = rumors.cards("A").get(0);
            var otherOriginal = rumors.cards("B").get(0);
            assertEquals("已向消息人询问", rumors.execute("A", original, "ask"));
            assertEquals("此处已没有这条传闻", rumors.execute("B", otherOriginal, "ask"));
            var debit = host.pending("A").get(0);
            var ticket = (String) host.transport(debit).get("assetAuthority");
            assertEquals("APPLIED", buyer.transfers.applyHosted("A", debit, ticket, buyer.fleet));
            assertEquals(35_000 - LuddicPathBaseBarEvent.COST, buyer.wallet.get());

            CoopGuestMirrorHandle.clearIfSame("A", buyerMirror);
            if (baseDestroyed) world.baseAlive = false;
            else assertTrue(CoopBarSync.writeEventSeed(event, 1072L));
            var reloadedHost = new CareerTransfers(world.save, "H");
            var reloadedRumors = new CareerBaseRumors(world.sector, "H", reloadedHost);
            reloadedRumors.advance();
            assertFalse(world.base.isPlayerVisible());
            CareerBarMarketOffersTest.settle(reloadedHost, buyer, debit);
            reloadedRumors.advance();
            reloadedRumors.advance();
            assertFalse(world.base.isPlayerVisible(), "the original fee cannot purchase an invalidated quote");
            assertTrue(reloadedHost.pending("B").isEmpty());
            assertEquals(1, reloadedHost.pending("A").size());
            var refund = reloadedHost.pending("A").get(0);
            assertEquals(-debit.quantity(), refund.quantity());
            CareerBarMarketOffersTest.settle(reloadedHost, buyer, refund);
            reloadedRumors.advance();
            assertTrue(reloadedHost.pending("A").isEmpty());
            assertEquals(35_000, buyer.wallet.get());
            assertEquals(45_750, other.wallet.get());

            reloadedRumors.visit("B", atBar);
            assertEquals("此处已没有这条传闻", reloadedRumors.execute("B", otherOriginal, "ask"));
            assertEquals(baseDestroyed ? 0 : 1, reloadedRumors.cards("B").size());
        } finally {
            CoopGuestMirrorHandle.clearIfSame("A", buyerMirror);
            CoopGuestMirrorHandle.clearIfSame("B", otherMirror);
        }
    }

    private static void field(LuddicPathBaseIntel intel, String name, Object value) throws ReflectiveOperationException {
        var field = LuddicPathBaseIntel.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(intel,value);
    }

    private static final class World {
        final Map<String,Object> save = new LinkedHashMap<>();
        boolean baseAlive = true;
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI sectorFlags = memory(new LinkedHashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI stationFlags = memory(new LinkedHashMap<>());
        final FactionAPI issuer = proxy(FactionAPI.class,(m,a) -> "getId".equals(m) ? Factions.HEGEMONY : null);
        final StarSystemAPI location = proxy(StarSystemAPI.class,(m,a) -> switch (m) {
            case "getId" -> "active-pather-system";
            case "getName" -> "Pather System";
            default -> null;
        });
        final SectorEntityToken baseSite = proxy(SectorEntityToken.class,(m,a) -> switch (m) {
            case "getId" -> "original-left-path-base";
            case "getName" -> "Original Pather Base";
            case "getStarSystem","getContainingLocation" -> location;
            case "getLocation" -> new Vector2f();
            case "hasTag" -> Tags.STATION.equals(a[0]);
            case "isAlive" -> baseAlive;
            case "getMemoryWithoutUpdate","getMemory" -> stationFlags;
            default -> null;
        });
        final SectorEntityToken city = proxy(SectorEntityToken.class,(m,a) -> switch (m) {
            case "getId" -> "city-body";
            case "getName" -> "City";
            case "getContainingLocation" -> location;
            case "getLocation" -> new Vector2f(100,100);
            default -> null;
        });
        final MarketAPI baseMarket = market("base-market",baseSite);
        final MarketAPI port = market("city",city);
        final CampaignFleetAPI fleet = station("host-native-station");
        final EconomyAPI economy = proxy(EconomyAPI.class,(m,a) -> switch (m) {
            case "getMarket" -> "city".equals(a[0]) ? port : "base-market".equals(a[0]) ? baseMarket : null;
            case "getMarketsCopy" -> List.of(baseMarket,port);
            default -> null;
        });
        final IntelManagerAPI manager = proxy(IntelManagerAPI.class,(m,a) -> switch (m) {
            case "getIntel" -> a == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>)a[0])::isInstance).toList();
            case "addIntel","queueIntel" -> {
                var row = (BaseIntelPlugin)a[0];
                row.setPlayerVisibleTimestamp(190L);
                intel.add(row);
                yield null;
            }
            case "removeIntel" -> intel.remove(a[0]);
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class,(m,a) -> switch (m) {
            case "getEntityById" -> "original-left-path-base".equals(a[0]) ? baseSite : null;
            case "getMemoryWithoutUpdate" -> sectorFlags;
            case "getIntelManager" -> manager;
            case "getEconomy" -> economy;
            case "getPersistentData" -> save;
            case "getClock" -> proxy(CampaignClockAPI.class,(method,args) -> "getTimestamp".equals(method) ? 190L : null);
            default -> null;
        });
        final LuddicPathBaseIntel base;

        World() throws Exception {
            Global.setSector(sector);
            stationFlags.set(MemFlags.STATION_FLEET,fleet);
            var unsafe = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            unsafe.setAccessible(true);
            base = (LuddicPathBaseIntel)((sun.misc.Unsafe)unsafe.get(null)).allocateInstance(LuddicPathBaseIntel.class);
            field(base,"entity",baseSite);
            field(base,"market",baseMarket);
            field(base,"system",location);
            intel.add(base);
            new PortsideBarData();
            new LuddicPathCellsIntel(port,false);
        }

        private MarketAPI market(String id,SectorEntityToken body) {
            return proxy(MarketAPI.class,(m,a) -> switch (m) {
                case "getId","getName" -> id;
                case "getFaction" -> issuer;
                case "getFactionId" -> issuer.getId();
                case "getSize" -> 5;
                case "getPrimaryEntity" -> body;
                case "getConnectedEntities" -> Set.of(body);
                case "getLocationInHyperspace" -> new Vector2f();
                case "isInEconomy" -> true;
                default -> null;
            });
        }

        CampaignFleetAPI station(String id) {
            var flags = memory(new LinkedHashMap<>(Map.of(MemFlags.STATION_MARKET,baseMarket)));
            return proxy(CampaignFleetAPI.class,(m,a) -> switch (m) {
                case "getId" -> id;
                case "isStationMode","isAlive" -> true;
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
        }

        CampaignFleetAPI visitor() {
            return proxy(CampaignFleetAPI.class,(m,a) -> switch (m) {
                case "isAlive" -> true;
                case "getLocation" -> city.getLocation();
                case "getContainingLocation" -> location;
                default -> null;
            });
        }

        BaseBountyData postBounty() throws Exception {
            var method = LuddicPathBaseIntel.class.getDeclaredMethod("setBounty");
            method.setAccessible(true);
            method.invoke(base);
            base.makeKnown();
            field(base,"sentBountyUpdate",true);
            var data = LuddicPathBaseIntel.class.getDeclaredField("bountyData");
            data.setAccessible(true);
            return (BaseBountyData)data.get(base);
        }

        void endOffer() throws Exception {
            var method = LuddicPathBaseIntel.class.getDeclaredMethod("endBounty");
            method.setAccessible(true);
            base.setPlayerVisibleTimestamp(null);
            method.invoke(base);
        }

        String bind() {
            String target = CoopStationFleetIdentity.id(fleet);
            CoopEncounterRounds.seal(save,"round","","A","A",Set.of("A","observer"),Set.of(target));
            CoopPatherBaseBounty.bind(sector,"H","round","A",target,fleet);
            return target;
        }

        List<CareerTransfers.Effect> effects(String player) { return new CareerTransfers(save,"H").pending(player); }
    }
}
