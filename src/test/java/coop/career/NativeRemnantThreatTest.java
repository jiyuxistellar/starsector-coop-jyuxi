package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.RemnantHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.RemnantNexusActivityCause;
import com.fs.starfarer.api.impl.campaign.intel.group.FGRaidAction;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import coop.fleet.CoopMirrorTags;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeRemnantThreatTest {
    @Test void theRolledColonyAndItsThreatClearWhileAnotherNexusRemainsActive() {
        try (var world = new World()) {
            var event = new StockIntel();
            var factor = new RemnantHostileActivityFactor(event);
            var cause = new RemnantNexusActivityCause(event);
            event.addActivity(factor,cause);
            var stage = event.getDataFor(HostileActivityEventIntel.Stage.HA_EVENT);
            assertEquals(0f,factor.getEventFrequency(event,stage));
            assertEquals(0,factor.getProgress(event));
            assertFalse(NativeCrisisStatus.inspect(event,null).detail().contains("Remnant"));

            world.a.add("intact-alpha-nexus",true,false,"");
            assertEquals(10f,factor.getEventFrequency(event,stage));
            factor.rollEvent(event,stage);
            var roll = (HostileActivityEventIntel.HAERandomEventData)stage.rollData;
            assertSame(world.a.colony,roll.custom);
            var warning = NativeCrisisStatus.inspect(event,null);
            assertEquals("alpha",warning.market());
            assertTrue(warning.detail().contains("目标市场 Alpha"));
            assertTrue(warning.detail().contains("Remnant +20"));

            world.b.add("damaged-beta-nexus",true,true,"");
            assertEquals(30,factor.getProgress(event));
            world.a.fleets.removeIf(CampaignFleetAPI::isStationMode);
            var beforeNativeTick = NativeCrisisStatus.inspect(event,null);
            assertEquals("",beforeNativeTick.market());
            assertFalse(beforeNativeTick.detail().contains("Alpha"));
            assertTrue(beforeNativeTick.detail().contains("Remnant +10"));
            factor.advance(0f);
            assertNull(stage.rollData);
            assertTrue(world.a.colony.isInEconomy());
            assertTrue(world.b.colony.isInEconomy());
            factor.rollEvent(event,stage);
            assertSame(world.b.colony,((HostileActivityEventIntel.HAERandomEventData)stage.rollData).custom);
            assertEquals("beta",NativeCrisisStatus.inspect(event,null).market());
            world.b.fleets.removeIf(CampaignFleetAPI::isStationMode);
            factor.advance(0f);
            assertNull(stage.rollData);
            assertFalse(NativeCrisisStatus.inspect(event,null).detail().contains("Remnant"));
        }
    }

    @Test void onlyTheNearbyOriginalFleetOpensAndTheOtherColonyKeepsItsOwnRaid() throws Exception {
        try (var world = new World()) {
            var original = world.a.add("alpha-raiders",false,false,"");
            var other = world.b.add("beta-raiders",false,false,"");
            var aRaid = raid(world.a,original);
            var bRaid = raid(world.b,other);
            Map<String,IntelInfoPlugin> active = Map.of("alpha-raid",aRaid,"beta-raid",bRaid);
            var aCard = CrisisInterceptions.cards(world.sector,world.a.pilot,"A",active).get(0);
            assertEquals("alpha-raiders",aCard.target());
            assertEquals(List.of("beta-raiders"),CrisisInterceptions.cards(world.sector,world.b.pilot,"B",active)
                    .stream().map(CareerBoard.Card::target).toList());

            world.a.fleets.remove(original);
            var mirror = world.a.add("local-mirror",false,false,"alpha-raiders");
            world.a.add("alpha-raiders",false,false,"");
            world.actor = world.a.pilot;
            assertTrue(CrisisInterceptions.open(world.sector,aCard,true).contains("已打开原生遭遇"));
            assertEquals(List.of(mirror),world.contacts);
            aRaid.getFleets().remove(original);
            assertTrue(CrisisInterceptions.cards(world.sector,world.a.pilot,"A",active).isEmpty());
            var beta = CrisisInterceptions.cards(world.sector,world.b.pilot,"B",active).get(0);
            assertEquals("beta-raiders",beta.target());
            assertEquals("beta",NativeCrisisStatus.inspect(bRaid,null).market());
        }
    }

    private static GenericRaidFGI raid(SystemSite site,CampaignFleetAPI fleet) throws Exception {
        var raid = new GenericRaidFGI(null);
        var params = new GenericRaidFGI.GenericRaidParams(new Random(1L),true);
        params.remnant = true;
        params.factionId = Factions.REMNANTS;
        params.raidParams.allowedTargets.add(site.colony);
        var action = new FGRaidAction(params.raidParams,15f);
        set(raid,"params",params);
        set(raid,"raidAction",action);
        raid.addAction(action,GenericRaidFGI.PAYLOAD_ACTION);
        raid.getFleets().add(fleet);
        return raid;
    }

    private static void set(GenericRaidFGI raid,String name,Object value) throws Exception {
        var field = GenericRaidFGI.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(raid,value);
    }

    private static final class StockIntel extends HostileActivityEventIntel {
        @Override protected void setup() {
            setMaxProgress(600);
            addStage(Stage.START,0);
            addStage(Stage.HA_EVENT,600,true);
        }

        @Override public void resetHA_EVENT() { resetRandomizedStage(getDataFor(Stage.HA_EVENT)); }
    }

    private static final class World implements AutoCloseable {
        private final SettingsAPI previousSettings = Global.getSettings();
        private final SectorAPI previousSector = Global.getSector();
        private final FactionAPI player = faction(Factions.PLAYER), remnant = faction(Factions.REMNANTS);
        final List<CampaignFleetAPI> contacts = new ArrayList<>();
        final SystemSite a = new SystemSite("alpha","Alpha",player,remnant);
        final SystemSite b = new SystemSite("beta","Beta",player,remnant);
        CampaignFleetAPI actor = a.pilot;
        final SectorAPI sector;

        World() {
            Global.setSettings(proxy(SettingsAPI.class,(name,args) -> switch (name) {
                case "getInt" -> switch ((String)args[0]) {
                    case "remnantNexusPointsNormal" -> 20;
                    case "remnantNexusPointsDamaged" -> 10;
                    default -> 0;
                };
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            var economy = proxy(EconomyAPI.class,(name,args) -> switch (name) {
                case "getMarketsCopy" -> List.of(a.colony,b.colony);
                case "getMarkets" -> args[0] == a.system ? List.of(a.colony) : List.of(b.colony);
                default -> null;
            });
            var intel = proxy(IntelManagerAPI.class,(name,args) -> name.equals("getIntel") ? List.of() : null);
            var listeners = ApiProxies.listenerManager(new ArrayList<>());
            var memory = ApiProxies.memory(new HashMap<>());
            var ui = proxy(CampaignUIAPI.class,(name,args) -> {
                if (!name.equals("showInteractionDialog")) return null;
                contacts.add((CampaignFleetAPI)args[0]);
                return true;
            });
            sector = proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getPlayerFleet" -> actor;
                case "getPlayerFaction" -> player;
                case "getFaction" -> Factions.PLAYER.equals(args[0]) ? player : remnant;
                case "getEconomy" -> economy;
                case "getIntelManager" -> intel;
                case "getListenerManager" -> listeners;
                case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> memory;
                case "getCampaignUI" -> ui;
                default -> null;
            });
            Global.setSector(sector);
        }

        @Override public void close() {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    private static final class SystemSite {
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final StarSystemAPI system;
        final MarketAPI colony;
        final CampaignFleetAPI pilot;
        final FactionAPI remnant;

        SystemSite(String id,String label,FactionAPI player,FactionAPI remnant) {
            this.remnant = remnant;
            system = proxy(StarSystemAPI.class,(name,args) -> switch (name) {
                case "getId" -> id+"-system";
                case "getName" -> label;
                case "getFleets" -> fleets;
                default -> null;
            });
            colony = proxy(MarketAPI.class,(name,args) -> switch (name) {
                case "getId" -> id;
                case "getName" -> label;
                case "getFaction" -> player;
                case "getFactionId" -> Factions.PLAYER;
                case "getStarSystem" -> system;
                case "getSize" -> 5;
                case "isInEconomy", "isPlayerOwned" -> true;
                default -> null;
            });
            pilot = fleet(id+"-pilot",false,false,"",player);
        }

        CampaignFleetAPI add(String id,boolean station,boolean damaged,String mirrorOf) {
            var fleet = fleet(id,station,damaged,mirrorOf,remnant);
            fleets.add(fleet);
            return fleet;
        }

        private CampaignFleetAPI fleet(String id,boolean station,boolean damaged,String mirrorOf,FactionAPI faction) {
            var memory = ApiProxies.memory(new HashMap<>(Map.of("$damagedStation",damaged,CoopMirrorTags.NPC_MIRROR_TAG,mirrorOf)));
            return proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getFaction" -> faction;
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                case "getRadius" -> 50f;
                case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_DETAILS;
                case "isVisibleToPlayerFleet", "isAlive" -> true;
                case "isStationMode" -> station;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
        }
    }

    private static FactionAPI faction(String id) {
        return proxy(FactionAPI.class,(name,args) -> name.equals("getId") ? id : null);
    }
}
