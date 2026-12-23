package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.GenericMissionManager;
import com.fs.starfarer.api.impl.campaign.intel.SurveyPlanetMissionIntel;
import com.fs.starfarer.api.util.MutableValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerSurveyContractLifecycleTest {
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();

    @BeforeEach void settings() {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach void restore() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test void twoSeatsRejectPreviouslySurveyedWorldAndOnlyTimelyOriginalContractPaysAfterReload() {
        var host = new Station("host", 100);
        host.makeCurrent();
        var manager = new GenericMissionManager();
        var prior = host.site("old-data");
        var posted = host.post(prior, manager);
        var firstOffer = host.card("A", prior.id);
        var secondOffer = host.card("B", prior.id);
        assertTrue(posted.isPosted());
        var a = new Station("A", 99);
        var b = new Station("B", 99);
        a.site(prior.id).full = true;
        b.site(prior.id).full = true;
        assertFalse(a.surveys.localRequest(firstOffer, firstOffer.choices().get(0)));
        assertFalse(b.surveys.localRequest(secondOffer, secondOffer.choices().get(0)));
        var priorReport = new HashMap<String, Object>();
        a.surveys.write(priorReport);
        assertEquals(List.of(), priorReport.get("surveyWork"));
        prior.full = true;
        assertEquals("可用操作已变化，请刷新", host.accept("A", firstOffer));
        assertEquals("可用操作已变化，请刷新", host.accept("B", secondOffer));
        assertTrue(host.ledger.pending("A").isEmpty());
        assertTrue(host.ledger.pending("B").isEmpty());

        var onTime = host.site("on-time");
        var acceptedNative = host.post(onTime, manager);
        var offerA = host.card("A", onTime.id);
        var staleOfferB = host.card("B", onTime.id);
        var localOnTime = a.site(onTime.id);
        a.time = 105;
        assertTrue(a.surveys.localRequest(offerA, offerA.choices().get(0)));
        assertEquals("已接取原生行星调查委托", host.accept("A", offerA));
        assertEquals("可用操作已变化，请刷新", host.accept("B", staleOfferB));
        assertTrue(acceptedNative.isAccepted());
        assertSame(acceptedNative, onTime.planet.getMemoryWithoutUpdate().get("$spm_eventRef"));
        assertFalse(host.listeners.contains(acceptedNative), "the host's native payout listener is detached");
        localOnTime.full = true;
        a.surveys.reportPlayerSurveyedPlanet(localOnTime.planet);
        var recoveredOwner = new CareerPlanetSurveys(a.sector, "host", "A");
        var ownerReport = new HashMap<String, Object>();
        recoveredOwner.write(ownerReport);
        onTime.full = true;
        host.time = 111;
        host.makeCurrent();
        var restoredContracts = new CareerPlanetSurveys(host.sector, "host", "host");
        restoredContracts.host("B", ownerReport);
        assertTrue(host.ledger.pending("A").isEmpty());
        restoredContracts.host("A", ownerReport);
        restoredContracts.host("A", ownerReport);
        assertTrue(acceptedNative.isCompleted());
        var rewards = host.ledger.pending("A");
        assertEquals(List.of("CREDITS", CareerPlanetSurveys.REP), rewards.stream().map(CareerTransfers.Effect::kind).toList());
        var reward = rewards.get(0);
        assertEquals(20_000, reward.quantity());
        var payment = host.ledger.transport(reward);
        a.makeCurrent();
        assertEquals("APPLIED", a.ledger.applyHosted("A", reward, (String) payment.get("assetAuthority"), a.player));
        assertEquals("APPLIED", a.ledger.applyHosted("A", reward, (String) payment.get("assetAuthority"), a.player));
        assertEquals(70_000f, a.wallet.get());
        assertEquals(50_000f, b.wallet.get());

        host.makeCurrent();
        var late = host.site("late");
        var lateNative = host.post(late, manager);
        var lateOffer = host.card("B", late.id);
        var localLate = b.site(late.id);
        assertTrue(b.surveys.localRequest(lateOffer, lateOffer.choices().get(0)));
        assertEquals("已接取原生行星调查委托", host.accept("B", lateOffer));
        host.time = 244;
        manager.getActive().get(manager.getActive().size() - 1).advance(130f);
        assertTrue(lateNative.isEnding());
        b.time = 244;
        localLate.full = true;
        b.surveys.reportPlayerSurveyedPlanet(localLate.planet);
        var lateReport = new HashMap<String, Object>();
        b.surveys.write(lateReport);
        late.full = true;
        restoredContracts = new CareerPlanetSurveys(host.sector, "host", "host");
        restoredContracts.host("B", lateReport);
        assertTrue(lateNative.isFailed());
        assertEquals(List.of(CareerPlanetSurveys.REP), host.ledger.pending("B").stream().map(CareerTransfers.Effect::kind).toList());
        assertEquals(-1, host.ledger.pending("B").get(0).quantity());
        assertEquals(50_000f, b.wallet.get());
    }

    private static final class Station {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, Site> sites = new HashMap<>();
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<Object> listeners = new ArrayList<>();
        final MutableValue wallet = new MutableValue(50_000f);
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> null);
        final SectorAPI sector;
        final CampaignFleetAPI player;
        final CareerPlanetSurveys surveys;
        final CareerTransfers ledger;
        final CareerBoard board;
        long time;

        Station(String seat, long time) {
            this.time = time;
            var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "getTimestamp" -> this.time;
                case "getElapsedDaysSince" -> (float) (this.time - ((Number) args[0]).longValue());
                case "convertToDays" -> args[0];
                default -> null;
            });
            var faction = proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId" -> "hegemony";
                case "getDisplayName" -> "Hegemony";
                case "isHostileTo" -> true;
                default -> null;
            });
            var contractMarket = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getFaction" -> faction;
                case "getSize" -> 5;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (name, args) -> "getMarketsCopy".equals(name) ? List.of(contractMarket) : null);
            var payload = proxy(CargoAPI.class, (name, args) -> "getCredits".equals(name) ? wallet : null);
            player = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> payload;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var intelManager = proxy(IntelManagerAPI.class, (name, args) -> switch (name) {
                case "queueIntel" -> { intel.add((IntelInfoPlugin) args[0]); yield null; }
                case "getIntel" -> List.copyOf(intel);
                default -> null;
            });
            var eventMemory = memory(new HashMap<>());
            var listenerManager = coop.testing.ApiProxies.listenerManager(listeners);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getMemoryWithoutUpdate" -> eventMemory;
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getFaction" -> faction;
                case "getIntelManager" -> intelManager;
                case "getListenerManager" -> listenerManager;
                case "getClock" -> clock;
                case "getPlayerFleet" -> player;
                case "getScripts" -> List.of();
                case "getEntityById" -> sites.containsKey(args[0]) ? sites.get(args[0]).planet : null;
                default -> null;
            });
            surveys = new CareerPlanetSurveys(sector, "host", seat);
            ledger = new CareerTransfers(save, seat);
            board = new CareerBoard(save, new CareerBoard.Actions() {
                @Override public List<CareerBoard.Card> view(String actor) { return surveys.cards(actor); }
                @Override public String execute(String actor, CareerBoard.Card card, String action) {
                    return surveys.take(actor, card, action);
                }
            });
        }

        Site site(String id) {
            return sites.computeIfAbsent(id, address -> new Site(address, location));
        }

        void makeCurrent() { Global.setSector(sector); }

        SurveyPlanetMissionIntel post(Site site, GenericMissionManager manager) {
            makeCurrent();
            var original = new SurveyPlanetMissionIntel(site.planet);
            original.setPlayerVisibleTimestamp(time);
            manager.getActive().add(original);
            return original;
        }

        CareerBoard.Card card(String actor, String id) {
            return surveys.cards(actor).stream().filter(row -> id.equals(row.target())).findFirst().orElseThrow();
        }

        String accept(String actor, CareerBoard.Card card) {
            makeCurrent();
            return board.apply(actor, UUID.randomUUID().toString(), card.id(), card.revision(), "take");
        }
    }

    private static final class Site {
        final String id;
        final PlanetAPI planet;
        boolean full;

        Site(String id, LocationAPI location) {
            this.id = id;
            var state = memory(new HashMap<>());
            var market = proxy(MarketAPI.class, (name, args) -> "getSurveyLevel".equals(name)
                    ? (full ? MarketAPI.SurveyLevel.FULL : MarketAPI.SurveyLevel.NONE) : null);
            planet = proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getMarket" -> market;
                case "getMemoryWithoutUpdate" -> state;
                case "isAlive" -> true;
                default -> null;
            });
        }
    }
}
