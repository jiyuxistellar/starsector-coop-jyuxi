package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PlanetSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.CoreScript;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.events.ht.HyperspaceTopographyEventIntel;
import com.fs.starfarer.api.impl.campaign.rulecmd.HT_CMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopScavengerChartGuard;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2.SlipstreamSegment;
import com.fs.starfarer.api.util.MutableValue;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopScavengerChartsTest {
    @Test void originalChartDebitsOnlyItsBuyerAndNativeRevelationSurvivesReadBack() {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        try {
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getFloat" -> "unitsPerLightYear".equals(args[0]) ? 2000f : 240_000f;
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
            var save = new HashMap<String, Object>();
            var authority = CareerEngineFixture.sector(save, new ArrayList<IntelInfoPlugin>());
            Global.setSector(authority);
            var fleets = new HashMap<String, CampaignFleetAPI>();
            var place = proxy(LocationAPI.class, (method, args) -> switch (method) {
                case "getFleets" -> List.copyOf(fleets.values());
                case "getEntityById" -> fleets.get(args[0]);
                default -> null;
            });
            var faction = proxy(FactionAPI.class, (method, args) -> null);
            var seller = fleet("seller", place, faction, new HashMap<>(Map.of(MemFlags.MEMORY_KEY_SCAVENGER, true)));
            fleets.put("seller", seller);
            CoopGuestMirrorHandle.publish("A", fleet("A", place, faction, new HashMap<>()));
            CoopGuestMirrorHandle.publish("B", fleet("B", place, faction, new HashMap<>()));
            var host = new CareerTransfers(save, "H");
            var charts = new CoopScavengerCharts(authority, "H", host);
            var a = new ChartSeat("A");
            var b = new ChartSeat("B");
            var aOffer = charts.cards("A").get(0);
            var bOffer = charts.cards("B").get(0);
            assertTrue(charts.execute("A", aOffer, aOffer.choices().get(0).id()).contains("付款回执"));
            assertTrue(charts.execute("B", bOffer, bOffer.choices().get(0).id()).contains("变化"));
            charts.advance(new CareerTopography(authority));
            var debit = host.pending("A").get(0);
            assertEquals(-HT_CMD.getDataCost(60), debit.quantity());
            var story = host.transport(debit);
            Global.setSector(a.sector);
            assertEquals("APPLIED", a.transfers.applyHosted("A", debit, (String) story.get("assetAuthority"), a.fleet));
            var proof = CareerAssetCheckpoint.validate(CareerAssetCheckpoint.portable(a.sector, "A"), "A");
            assertEquals(1, host.acceptCheckpoint("A", proof));
            assertEquals(200_000f - HT_CMD.getDataCost(60), a.wallet.get());
            assertEquals(200_000f, b.wallet.get());

            Global.setSector(authority);
            var resumed = new CoopScavengerCharts(authority, "H", host);
            resumed.advance(new CareerTopography(authority));
            var reveal = host.pending("A").get(0);
            assertEquals(CoopScavengerCharts.REVEAL, reveal.kind());
            Global.setSector(a.sector);
            assertEquals("APPLIED", a.transfers.apply("A", reveal, a.fleet));
            assertEquals("APPLIED", a.transfers.apply("A", reveal, a.fleet));
            assertTrue(a.visible.discovered);
            assertFalse(a.distant.discovered);
            assertFalse(a.temporary.discovered);
            Global.setSector(b.sector);
            assertEquals("REFUSED", b.transfers.apply("B", reveal, b.fleet));
            assertFalse(b.visible.discovered);
            assertTrue(host.pending("B").isEmpty());
            assertTrue(resumed.cards("B").isEmpty());

            var codec = new XStream(new DomDriver());
            codec.allowTypes(new Class<?>[]{SlipstreamSegment.class, Vector2f.class});
            assertTrue(((SlipstreamSegment) codec.fromXML(codec.toXML(a.visible))).discovered);
            assertFalse(((SlipstreamSegment) codec.fromXML(codec.toXML(b.visible))).discovered);
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(settings);
        }
    }

    @Test void nativeEntryDiscoversTheVisitedSystemWithoutEnteringTheOtherSeatsSystem() {
        var a = new UnvisitedSystem();
        var b = new UnvisitedSystem();
        CoreScript.markSystemAsEntered(a.system, false);
        assertTrue(a.entered.get());
        assertEquals(MarketAPI.SurveyLevel.SEEN, a.level.get());
        assertFalse(b.entered.get());
        assertEquals(MarketAPI.SurveyLevel.NONE, b.level.get());
        CoreScript.markSystemAsEntered(b.system, false);
        assertTrue(b.entered.get());
        assertEquals(MarketAPI.SurveyLevel.SEEN, b.level.get());
    }

    private static final class UnvisitedSystem {
        final AtomicBoolean entered = new AtomicBoolean();
        final AtomicReference<MarketAPI.SurveyLevel> level = new AtomicReference<>(MarketAPI.SurveyLevel.NONE);
        final StarSystemAPI system;

        UnvisitedSystem() {
            var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getSurveyLevel" -> level.get();
                case "setSurveyLevel" -> { level.set((MarketAPI.SurveyLevel) args[0]); yield null; }
                default -> null;
            });
            var type = proxy(PlanetSpecAPI.class, (method, args) -> "getName".equals(method) ? "Barren" : null);
            var planet = proxy(PlanetAPI.class, (method, args) -> switch (method) {
                case "getMarket" -> market;
                case "getSpec" -> type;
                default -> null;
            });
            system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
                case "getPlanets" -> List.of(planet);
                case "setEnteredByPlayer" -> { entered.set(Boolean.TRUE.equals(args[0])); yield null; }
                default -> null;
            });
        }
    }

    @Test void staleNativeConfirmationCannotDebitAnNpcMirror() {
        var place = proxy(LocationAPI.class, (method, args) -> null);
        var faction = proxy(FactionAPI.class, (method, args) -> null);
        var flags = new HashMap<String, Object>();
        var seller = fleet("seller", place, faction, flags);
        var dialog = proxy(InteractionDialogAPI.class, (method, args) ->
                "getInteractionTarget".equals(method) ? seller : null);
        var guard = new CoopScavengerChartGuard();
        assertFalse(guard.execute("stock", dialog, List.of(), Map.of()));
        flags.put(CoopMirrorTags.NPC_MIRROR_TAG, "real-seller");
        assertTrue(guard.execute("guest", dialog, List.of(), Map.of()));
    }

    private static SlipstreamSegment segment(float x) {
        var segment = new SlipstreamSegment();
        segment.loc = new Vector2f(x, 0f);
        segment.width = 200f;
        return segment;
    }

    private static CampaignTerrainAPI stream(boolean temporary, SlipstreamSegment... tiles) {
        var nativeStream = new SlipstreamTerrainPlugin2() {
            @Override public List<SlipstreamSegment> getSegments() { return List.of(tiles); }
            @Override public boolean isDynamic() { return temporary; }
        };
        return proxy(CampaignTerrainAPI.class, (method, args) -> "getPlugin".equals(method) ? nativeStream : null);
    }

    private static final class ChartSeat {
        final SlipstreamSegment visible = segment(1000f);
        final SlipstreamSegment distant = segment(95_000f);
        final SlipstreamSegment temporary = segment(1000f);
        final MutableValue wallet = new MutableValue(200_000f);
        final SectorAPI sector;
        final CampaignFleetAPI fleet;
        final CareerTransfers transfers;

        ChartSeat(String player) {
            var saved = new HashMap<String, Object>();
            var cargo = proxy(CargoAPI.class, (method, args) -> "getCredits".equals(method) ? wallet : null);
            var roster = proxy(FleetDataAPI.class, (method, args) -> null);
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> cargo;
                case "getFleetData" -> roster;
                default -> null;
            });
            var terrain = List.of(stream(false, visible, distant), stream(true, temporary));
            var hyper = proxy(LocationAPI.class, (method, args) -> "getTerrainCopy".equals(method) ? terrain : null);
            var economy = proxy(EconomyAPI.class, (method, args) -> "getMarketsCopy".equals(method) ? List.of() : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPlayerFleet" -> fleet;
                case "getPersistentData" -> saved;
                case "getEconomy" -> economy;
                case "getHyperspace" -> hyper;
                default -> null;
            });
            transfers = new CareerTransfers(saved, player);
        }
    }

    @Test void eachGuestCanBuyTheSameOfferAfterARefusalButOnlyThePaidOwnerReceivesIt() {
        var previous = Global.getSector();
        try {
            for (String buyer : List.of("A", "B", "C")) {
                Map<String, Object> save = new HashMap<>();
                var sector = CareerEngineFixture.sector(save, new ArrayList<IntelInfoPlugin>());
                Global.setSector(sector);
                Map<String, CampaignFleetAPI> fleets = new HashMap<>();
                var location = proxy(LocationAPI.class, (name, args) -> switch (name) {
                    case "getFleets" -> List.copyOf(fleets.values());
                    case "getEntityById" -> fleets.get(args[0]);
                    default -> null;
                });
                var faction = proxy(FactionAPI.class, (name, args) -> null);
                Map<String, Object> tags = new HashMap<>(Map.of(MemFlags.MEMORY_KEY_SCAVENGER, true));
                var seller = fleet("seller", location, faction, tags);
                fleets.put("seller", seller);
                for (String seat : List.of("A", "B", "C")) CoopGuestMirrorHandle.publish(seat, fleet(seat, location, faction, new HashMap<>()));
                var transfers = new CareerTransfers(save, "host");
                var chart = new CoopScavengerCharts(sector, "H", transfers);
                var research = new CareerTopography(sector);
                String other = buyer.equals("A") ? "B" : "A";
                var initial = chart.cards(other).get(0);
                chart.execute(other, initial, initial.choices().get(0).id());
                assertTrue(CoopScavengerCharts.saleHeld(seller));
                assertTrue(chart.cards(buyer).isEmpty());
                chart.advance(research);
                var refused = transfers.pending(other).get(0);
                transfers.acknowledge(buyer, refused.id(), "APPLIED");
                assertEquals("PENDING", transfers.status(refused.id()));
                transfers.acknowledge(other, refused.id(), "REFUSED");
                chart.advance(research);
                assertFalse(CoopScavengerCharts.saleHeld(seller));
                var next = chart.cards(buyer).get(0);
                chart.execute(buyer, next, next.choices().get(0).id());
                chart.advance(research);
                var debit = transfers.pending(buyer).get(0);
                assertEquals(-HT_CMD.getDataCost(60), debit.quantity());
                transfers.acknowledge(buyer, debit.id(), "APPLIED");
                chart.advance(research);
                chart.advance(research);
                int points = HyperspaceTopographyEventIntel.get().getProgress();
                assertEquals(HT_CMD.getDataPoints(60), points);
                assertEquals(List.of(CoopScavengerCharts.REVEAL), transfers.pending(buyer).stream().map(CareerTransfers.Effect::kind).toList());
                assertTrue(transfers.pending(other).isEmpty());
                assertTrue(chart.cards("H").isEmpty());
                assertTrue(CoopScavengerCharts.saleHeld(seller));
                assertTrue(chart.cards(buyer).isEmpty());
                assertTrue(chart.cards(other).isEmpty());
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
        }
    }

    private static CampaignFleetAPI fleet(String id, LocationAPI location, FactionAPI faction, Map<String, Object> flags) {
        var memory = memory(flags);
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "getId", "getName" -> id;
            case "getContainingLocation" -> location;
            case "getFaction" -> faction;
            case "getFleetPoints" -> 60;
            case "getLocation", "getLocationInHyperspace" -> new Vector2f(25f, 30f);
            case "getMemoryWithoutUpdate" -> memory;
            case "isAlive" -> true;
            default -> null;
        });
    }
}
