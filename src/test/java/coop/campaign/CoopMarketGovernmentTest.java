package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import com.fs.starfarer.api.impl.campaign.econ.impl.ConstructionQueue;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.ApiProxies.whiteSettings;
import static coop.testing.TestSessions.activeGuestSession;
import static coop.testing.TestSessions.activeHostSession;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopMarketGovernmentTest {
    private final SectorAPI previous = Global.getSector();
    private final com.fs.starfarer.api.SettingsAPI settings = Global.getSettings();

    @BeforeEach void settings() { Global.setSettings(whiteSettings()); }
    @AfterEach void restoreSector() { Global.setSector(previous); Global.setSettings(settings); }

    @Test void captureUpdatesExistingShopsAndGiverWithoutMovingStorageOrBuildOrders() {
        var hostPort = new Port("port-main");
        var guestPort = new Port("port-main");
        var host = host();
        var guest = guest();
        Global.setSector(hostPort.sector);
        host.rep.onEconomyTick(0);
        assertEquals(0,host.events().size());
        hostPort.transfer("hegemony",false);
        hostPort.building.setBuildProgress(31.25f);
        host.rep.onEconomyTick(1);
        var first = host.events().get(0);
        Global.setSector(guestPort.sector);
        CoopColonyProvenance.record(guestPort.market,"original-colonist");
        guest.rep.handle(new CoopMessages.Message(first.type(),first.sessionId(),first.seq(),
                first.sentAtMillis(),first.payloadJson(),"guest-other"));
        assertEquals("player",guestPort.market.getFactionId());
        guest.rep.handle(first);
        assertEquals("hegemony",guestPort.market.getFactionId());
        assertNull(CoopColonyProvenance.owner(guestPort.market));
        assertEquals("hegemony",guestPort.market.getPrimaryEntity().getFaction().getId());
        assertEquals("hegemony",guestPort.market.getPeopleCopy().get(0).getFaction().getId());
        assertSame(guestPort.giver,guestPort.market.getPeopleCopy().get(0));
        assertSame(guestPort.open,guestPort.market.getSubmarket(Submarkets.SUBMARKET_OPEN));
        assertSame(guestPort.locker,guestPort.market.getSubmarket(Submarkets.SUBMARKET_STORAGE).getCargo());
        assertEquals(26.5f,guestPort.locker.getFuel());
        assertEquals("hegemony",guestPort.market.getSubmarket(Submarkets.GENERIC_MILITARY).getFaction().getId());
        assertEquals(List.of("grounddefenses:6800"),guestPort.queue.getItems().stream().map(row -> row.id+":"+row.cost).toList());
        assertSame(guestPort.building,guestPort.market.getIndustry("spaceport"));
        assertEquals(31.25f,guestPort.building.getBuildProgress());
        guestPort.building.setBuildProgress(33f);
        guest.rep.handle(first);
        assertEquals(33f,guestPort.building.getBuildProgress());

        Global.setSector(hostPort.sector);
        hostPort.transfer("tritachyon",false);
        hostPort.building.setBuildProgress(40.5f);
        host.rep.onEconomyTick(2);
        Global.setSector(guestPort.sector);
        guest.rep.handle(host.events().get(1));
        guest.rep.handle(first);
        assertEquals("tritachyon",guestPort.market.getFactionId());
        assertEquals(40.5f,guestPort.building.getBuildProgress());
        assertSame(guestPort.locker,guestPort.market.getSubmarket(Submarkets.SUBMARKET_STORAGE).getCargo());
    }

    @Test void coldHostResendsCurrentBuildToTheOriginalPortAcrossWorldAddresses() {
        var hostPort = new Port("port-main");
        var firstHost = host();
        Global.setSector(hostPort.sector);
        firstHost.rep.onEconomyTick(0);
        hostPort.transfer("hegemony",false);
        firstHost.rep.onEconomyTick(1);
        var reloadedPort = new Port("port-main");
        reloadedPort.saved.putAll(hostPort.saved);
        reloadedPort.transfer("hegemony",false);
        reloadedPort.building.setBuildProgress(47.5f);
        var coldHost = host();
        Global.setSector(reloadedPort.sector);
        coldHost.rep.rearmSessionBaselines();
        coldHost.rep.tickPlayerRepSync();
        var current = coldHost.events().get(0);
        var impostor = new Port("port-replacement");
        Global.setSector(impostor.sector);
        guest().rep.handle(current);
        assertEquals("player",impostor.market.getFactionId());
        var guestPort = new Port("port-guest");
        var wire = CoopWorldWire299.message(current,new CoopWorldWire299.Ids(
                id -> id.replace("main","guest"),id -> id,id -> id));
        Global.setSector(guestPort.sector);
        guest().rep.handle(wire);
        assertEquals("hegemony",guestPort.market.getFactionId());
        assertEquals(47.5f,guestPort.building.getBuildProgress());
        assertTrue(guestPort.saved.containsKey("coop.marketGovernment.v1"));
    }

    @Test void sameOwnerAfterTwoChangesStillRequiresTheLatestEventAndBeneficiary() {
        var a = new Port("port-main");
        var b = new Port("port-main");
        var h = host();
        var g = guest();
        Global.setSector(a.sector);
        h.rep.onEconomyTick(0);
        a.transfer("hegemony",false);
        h.rep.onEconomyTick(1);
        String original=CoopAppliedWorld.events(a.sector);
        Global.setSector(b.sector);
        g.rep.handle(h.events().get(0));
        assertEquals(original,CoopAppliedWorld.events(b.sector));
        Global.setSector(a.sector);
        a.transfer("tritachyon",false);
        h.rep.onEconomyTick(2);
        a.transfer("hegemony",false);
        h.rep.onEconomyTick(3);
        String latest=CoopAppliedWorld.events(a.sector);
        Global.setSector(b.sector);
        assertEquals(a.market.getFactionId(),b.market.getFactionId());
        org.junit.jupiter.api.Assertions.assertNotEquals(latest,CoopAppliedWorld.events(b.sector));
        g.rep.handle(h.events().get(2));
        g.rep.handle(h.events().get(0));
        assertEquals(latest,CoopAppliedWorld.events(b.sector));
        CoopColonyProvenance.record(b.market,"B");
        org.junit.jupiter.api.Assertions.assertNotEquals(latest,CoopAppliedWorld.events(b.sector));
    }

    @Test void v09BetweenTicksPublishesOnlyTheActualChangeAheadOfTheCut(){
        var a=new Port("derinkuyu_market");var b=new Port("derinkuyu_market");
        var h=host();var g=guest();
        a.transfer("pirates",false);b.transfer("pirates",false);
        Global.setSector(a.sector);h.rep.onEconomyTick(0);
        var previous=CoopAppliedWorld.events(a.sector);
        assertEquals(previous,CoopAppliedWorld.events(b.sector));
        a.transfer("independent",false);
        h.rep.publishRelationsBeforeCut();
        var current=CoopAppliedWorld.events(a.sector);
        assertEquals(1,h.events().size());
        Global.setSector(b.sector);
        assertEquals(previous,CoopAppliedWorld.events(b.sector));
        org.junit.jupiter.api.Assertions.assertNotEquals(current,previous);
        var event=h.events().get(0);
        g.rep.handle(event);g.rep.handle(event);
        assertEquals(current,CoopAppliedWorld.events(b.sector));
        assertEquals("independent",b.market.getFactionId());
        assertSame(b.locker,b.market.getSubmarket(Submarkets.SUBMARKET_STORAGE).getCargo());
        assertEquals(26.5f,b.locker.getFuel());
        Global.setSector(a.sector);h.rep.publishRelationsBeforeCut();h.rep.onEconomyTick(1);
        assertEquals(1,h.events().size());assertEquals(current,CoopAppliedWorld.events(a.sector));
        System.out.println("V09 derinkuyu_market before=pirates host=independent early=diverged applied=equal duplicates=0 changes=1");
    }

    private record End(CoopCampaignReplicator rep, RecordingNetService net) {
        List<CoopMessages.Message> events() {
            return net.sent.stream().filter(m -> m.type() == CoopMessages.Type.WORLD_DELTA)
                    .filter(m -> "MARKET_GOVERNMENT".equals(CoopMessages.requiredPayloadString(m,"kind")))
                    .map(m -> m.withSenderId("host-player")).toList();
        }
    }

    private static End host() {
        var net = new RecordingNetService(CoopConnectionRole.HOST);
        return new End(new CoopCampaignReplicator(net,activeHostSession(),() -> 60_000L),net);
    }

    private static End guest() {
        var net = new RecordingNetService(CoopConnectionRole.GUEST);
        return new End(new CoopCampaignReplicator(net,activeGuestSession(),() -> 60_000L),net);
    }

    private static final class Port {
        final Map<String,Object> saved = new LinkedHashMap<>();
        final Map<String,FactionAPI> factions = new LinkedHashMap<>();
        final Map<String,Object> memoryData = new LinkedHashMap<>();
        final Map<String,String> shopOwners = new LinkedHashMap<>();
        final ConstructionQueue queue = new ConstructionQueue();
        final ActiveBuild building = new ActiveBuild();
        final CargoAPI locker = proxy(CargoAPI.class,(m,a) -> "getFuel".equals(m) ? 26.5f : null);
        final SubmarketAPI open = shop(Submarkets.SUBMARKET_OPEN,null);
        final SubmarketAPI military = shop(Submarkets.GENERIC_MILITARY,null);
        final SubmarketAPI storage = shop(Submarkets.SUBMARKET_STORAGE,locker);
        final PersonAPI giver;
        final SectorAPI sector;
        final MarketAPI market;
        String owner = "player";
        String portOwner = "player";
        String giverOwner = "player";
        boolean owned = true;

        Port(String primaryId) {
            for (String id : List.of("player","hegemony","tritachyon","pirates","independent")) {
                factions.put(id,proxy(FactionAPI.class,(m,a) -> "getId".equals(m) ? id : null));
            }
            queue.addToEnd("grounddefenses",6800);
            var port = proxy(SectorEntityToken.class,(m,a) -> switch (m) {
                case "getId" -> primaryId;
                case "getFaction" -> factions.get(portOwner);
                case "setFaction" -> { portOwner = (String)a[0]; yield null; }
                default -> null;
            });
            giver = proxy(PersonAPI.class,(m,a) -> switch (m) {
                case "getId" -> "original-transport-contact";
                case "getFaction" -> factions.get(giverOwner);
                case "setFaction" -> { giverOwner = (String)a[0]; yield null; }
                default -> null;
            });
            var memory = memory(memoryData);
            var shops = Map.of(Submarkets.SUBMARKET_OPEN,open,Submarkets.GENERIC_MILITARY,military,Submarkets.SUBMARKET_STORAGE,storage);
            market = proxy(MarketAPI.class,(m,a) -> switch (m) {
                case "getId" -> "original-market";
                case "getPrimaryEntity" -> port;
                case "getConnectedEntities" -> Set.of(port);
                case "isInEconomy" -> true;
                case "isPlayerOwned" -> owned;
                case "setPlayerOwned" -> { owned = (boolean)a[0]; yield null; }
                case "getFaction" -> factions.get(owner);
                case "getFactionId" -> owner;
                case "setFactionId" -> { owner = (String)a[0]; yield null; }
                case "getSubmarket" -> shops.get(a[0]);
                case "hasSubmarket" -> shops.containsKey(a[0]);
                case "getSubmarketsCopy" -> List.copyOf(shops.values());
                case "getPeopleCopy" -> List.of(giver);
                case "getIndustries" -> List.of(building);
                case "hasIndustry" -> building.getId().equals(a[0]);
                case "getIndustry" -> building.getId().equals(a[0]) ? building : null;
                case "getConstructionQueue" -> queue;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class,(m,a) -> switch (m) {
                case "getMarketsCopy" -> List.of(market);
                case "getMarket" -> market.getId().equals(a[0]) ? market : null;
                default -> null;
            });
            sector = proxy(SectorAPI.class,(m,a) -> switch (m) {
                case "getEconomy" -> economy;
                case "getFaction" -> factions.get(a[0]);
                case "getAllFactions" -> List.of();
                case "getPersistentData" -> saved;
                default -> null;
            });
        }

        private SubmarketAPI shop(String id, CargoAPI cargo) {
            shopOwners.put(id,"player");
            return proxy(SubmarketAPI.class,(m,a) -> switch (m) {
                case "getSpecId" -> id;
                case "getCargo","getCargoNullOk" -> cargo;
                case "getFaction" -> factions.get(shopOwners.get(id));
                case "setFaction" -> { shopOwners.put(id,((FactionAPI)a[0]).getId()); yield null; }
                default -> null;
            });
        }

        void transfer(String next, boolean playerOwned) {
            owner = portOwner = giverOwner = next;
            owned = playerOwned;
            shopOwners.put(Submarkets.SUBMARKET_OPEN,next);
            shopOwners.put(Submarkets.GENERIC_MILITARY,next);
        }
    }

    private static final class ActiveBuild extends BaseIndustry {
        private final IndustrySpecAPI spec = proxy(IndustrySpecAPI.class,(m,a) -> null);
        ActiveBuild() { buildTime = 81.25f; setBuildProgress(7.5f); }
        @Override public String getId() { return "spaceport"; }
        @Override public IndustrySpecAPI getSpec() { return spec; }
        @Override public boolean isBuilding() { return true; }
        @Override public void apply() { }
    }
}
