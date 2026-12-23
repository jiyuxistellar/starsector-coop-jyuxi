package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopNexPrisonerDisposition;
import coop.campaign.CoopStoryChainGate;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import exerelin.campaign.StatsTracker;
import exerelin.utilities.NexConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexPrisonerDispositionTest {
    @Test void originalRansomAndRepatriationAffectOnlyTheCurrentSeatAtTheExactFaction() throws Exception {
        try (var engine = new NexFleetDispatchFixture()) {
            var a = new Pilot(engine, "A", engine.port("tri-port",Factions.TRITACHYON,true));
            var b = new Pilot(engine, "B", engine.port("heg-port",Factions.HEGEMONY,true));
            int ransom = (int)(NexConfig.prisonerBaseRansomValue + 2 * NexConfig.prisonerRansomValueIncrementPerLevel);
            assertTrue(a.choose("exerelinPrisonerRansom"));
            assertEquals(0f, a.prisoners);
            assertEquals(1000f + ransom, a.credits.get());
            assertEquals(1f, b.prisoners);
            assertEquals(1000f, b.credits.get());
            assertEquals(1, StatsTracker.getStatsTracker().getPrisonersRansomed());
            a.choose("exerelinPrisonerRansom");
            assertEquals(1, StatsTracker.getStatsTracker().getPrisonersRansomed());

            var hegemony = engine.factions.get(Factions.HEGEMONY);
            hegemony.getMemoryWithoutUpdate().set("$nex_recentlyInvaded",true);
            b.choose("exerelinPrisonerRepatriate");
            assertEquals(1f, b.prisoners);
            assertEquals(0, StatsTracker.getStatsTracker().getPrisonersRepatriated());
            hegemony.getMemoryWithoutUpdate().unset("$nex_recentlyInvaded");
            b.join();
            assertTrue(b.choose("exerelinPrisonerRepatriate"));
            assertEquals(0f, b.prisoners);
            assertEquals(1000f, b.credits.get());
            assertEquals(1, StatsTracker.getStatsTracker().getPrisonersRepatriated());
            assertEquals(0, StatsTracker.getStatsTracker().getPrisonersRansomed());
            assertEquals(NexConfig.prisonerRepatriateRepValue, b.standing.get(Factions.HEGEMONY));
            assertFalse(b.standing.containsKey(Factions.TRITACHYON));
            assertTrue(a.standing.isEmpty());
            assertTrue(b.save.containsKey("coop.personalReputation.v1.B"));
            assertFalse(b.save.containsKey("coop.personalReputation.v1.A"));
            assertFalse(CoopNexPrisonerDisposition.handles(b.sector,"exerelinPrisonerRecruit"));
        }
    }

    private static final class Pilot {
        final String id;
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, Float> standing = new LinkedHashMap<>();
        final MutableValue credits = new MutableValue(1000f);
        final List<Object> intel = new ArrayList<>();
        final MemoryAPI local = memory(new LinkedHashMap<>(Map.of("$menuState","prisoner")));
        final MemoryAPI flags = memory(new LinkedHashMap<>(Map.of(CoopStoryChainGate.GUEST_MEMORY_FLAG,true)));
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final Map<String, MemoryAPI> scopes;
        float prisoners = 1;

        Pilot(NexFleetDispatchFixture engine, String id, MarketAPI market) {
            this.id = id;
            var cargo = proxy(CargoAPI.class,(name,args)->switch (name) {
                case "getCredits" -> credits;
                case "getCommodityQuantity" -> "prisoner".equals(args[0]) ? prisoners : 0f;
                case "removeCommodity" -> { assertEquals("prisoner",args[0]); prisoners -= (Float)args[1]; yield null; }
                default -> null;
            });
            var fleet = proxy(CampaignFleetAPI.class,(name,args)->switch (name) {
                case "getCargo" -> cargo;
                case "isAlive" -> true;
                default -> null;
            });
            var stats = proxy(MutableCharacterStatsAPI.class,(name,args)->"getLevel".equals(name) ? 3 : null);
            var commander = proxy(PersonAPI.class,(name,args)->switch (name) {
                case "getId" -> id;
                case "getStats" -> stats;
                default -> null;
            });
            var player = proxy(FactionAPI.class,(name,args)->switch (name) {
                case "getId" -> Factions.PLAYER;
                case "isPlayerFaction" -> true;
                case "getRelationship" -> standing.getOrDefault(args[0],0f);
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            var options = proxy(OptionPanelAPI.class,(name,args)->"hasOption".equals(name));
            var text = proxy(TextPanelAPI.class,(name,args)->null);
            dialog = proxy(InteractionDialogAPI.class,(name,args)->switch (name) {
                case "getInteractionTarget" -> market.getPrimaryEntity();
                case "getOptionPanel" -> options;
                case "getTextPanel" -> text;
                default -> null;
            });
            scopes = Map.of(MemKeys.LOCAL,local,MemKeys.ENTITY,market.getPrimaryEntity().getMemoryWithoutUpdate());
            var controller = proxy(CampaignUIAPI.class,(name,args)->"getCurrentInteractionDialog".equals(name) ? dialog : null);
            var rules = proxy(RulesAPI.class,(name,args)->"getAllMatching".equals(name) ? List.of() : null);
            var intelManager = proxy(IntelManagerAPI.class,(name,args)->switch (name) {
                case "getIntel" -> args == null || args.length == 0 ? new ArrayList<>(intel) : intel.stream().filter(((Class<?>)args[0])::isInstance).toList();
                case "addIntel" -> { intel.add(args[0]); yield null; }
                default -> null;
            });
            sector = proxy(SectorAPI.class,(name,args)->switch (name) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate", "getPlayerMemoryWithoutUpdate" -> flags;
                case "getFaction" -> Factions.PLAYER.equals(args[0]) ? player : engine.factions.get(args[0]);
                case "getAllFactions" -> List.copyOf(engine.factions.values());
                case "getPlayerFaction" -> player;
                case "getPlayerFleet" -> fleet;
                case "getPlayerPerson" -> commander;
                case "getPlayerStats" -> stats;
                case "getCharacterData" -> engine.sector.getCharacterData();
                case "getCampaignUI" -> controller;
                case "getEconomy" -> engine.sector.getEconomy();
                case "getIntelManager" -> intelManager;
                case "getListenerManager" -> engine.sector.getListenerManager();
                case "getRules" -> rules;
                case "getClock" -> engine.sector.getClock();
                case "adjustPlayerReputation" -> {
                    float delta = ((CustomRepImpact)((RepActionEnvelope)args[0]).param).delta;
                    standing.merge((String)args[1],delta,Float::sum);
                    yield new ReputationAdjustmentResult(delta);
                }
                default -> null;
            });
            new NexCollectivePeaceTest.CampaignDiplomacy(save);
            join();
        }

        void join() {
            Global.setSector(sector);
            var session = new CoopSessionState();
            session.startGuest(id);
            session.adoptLocalPlayerId(id);
            session.guestAcceptLobby("lobby",new CoopPlayerInfo("host","Host"));
            session.guestAcceptHandshake("room","lease");
            session.recordSeedLock(1,"seed","world");
            session.releaseLobby();
            var channel = new CareerChannel(new CareerChannelRecoveryEdgeTest.RecordingTransport(),session,()->10000L,()->true,()->sector);
            channel.tick();
            CoopCareerIntel.attach(sector,channel);
            assertEquals(id,CoopCareerIntel.activeLocalPlayer(sector));
        }

        boolean choose(String option) {
            Global.setSector(sector);
            return CoopNexPrisonerDisposition.perform(sector,dialog,scopes,option);
        }
    }
}
