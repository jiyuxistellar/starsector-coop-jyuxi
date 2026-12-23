package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import coop.career.PersonalCommissions;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import coop.testing.ApiProxies;
import coop.time.CoopSharedPauseCoordinator;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopCommissionThreatDecisionTest {
    @Test void oneOriginalNpcMakesSeparateNativeDecisionsForTwoPrivateCommissions() {
        var world = new Diplomacy();
        var npc = world.npc();
        var a = world.mirror();
        var b = world.mirror();
        world.set("alpha","patrol-faction",-.65f);
        world.set("beta","patrol-faction",.45f);
        world.set("player","patrol-faction",-.65f);
        var first = CoopNpcThreatWatcher.decisionForGuest(npc,a,world.factions.get("alpha"));
        var second = CoopNpcThreatWatcher.decisionForGuest(npc,b,world.factions.get("beta"));
        assertTrue(first.hostile());
        assertTrue(first.engage());
        assertEquals("alpha",first.commissionWar());
        assertFalse(second.hostile());
        assertFalse(second.engage());
        assertEquals("",second.commissionWar());
        assertSame(world.factions.get("player"),a.getFaction());
        assertSame(world.factions.get("player"),b.getFaction());
        assertTrue(CoopNpcThreatWatcher.decisionForGuest(npc,a,null).hostile());

        world.set("alpha","patrol-faction",-.25f);
        var after = CoopNpcThreatWatcher.decisionForGuest(npc,a,world.factions.get("alpha"));
        assertFalse(after.hostile());
        assertFalse(after.engage());
        assertSame(world.factions.get("player"),a.getFaction());
        assertEquals(-.65f,world.relation("player","patrol-faction"));

        world.set("alpha","patrol-faction",-.7f);
        world.declineCombat.set(true);
        var withdrew = CoopNpcThreatWatcher.decisionForGuest(npc,a,world.factions.get("alpha"));
        assertTrue(withdrew.hostile());
        assertFalse(withdrew.engage());
        assertSame(world.factions.get("player"),a.getFaction());
    }

    @Test void queuedInterceptionIsDiscardedAfterPeaceOrAChangedPrivateContract() {
        var world = new Diplomacy();
        var flags = ApiProxies.memory(new HashMap<>());
        var character = proxy(CharacterDataAPI.class,(method,args) -> "getMemoryWithoutUpdate".equals(method) ? flags : null);
        var sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
            case "getCharacterData" -> character;
            case "getFaction" -> world.factions.get(args[0]);
            default -> null;
        });
        flags.set(PersonalCommissions.LOCAL,"alpha");
        world.set("alpha","patrol-faction",-.65f);
        var npc = world.npc();
        var onWire = CoopMessages.payload(CoopMessages.engageGuest("room",1,12,"original-patrol","Patrol",
                "patrol-faction",true,"alpha"));
        String employer = onWire.requiredString("commissionWar"), faction = onWire.requiredString("factionId");
        assertTrue(CoopBattleBridge.commissionHandoffLive(sector,npc,employer,faction));
        world.set("alpha","patrol-faction",0f);
        assertFalse(CoopBattleBridge.commissionHandoffLive(sector,npc,employer,faction));
        world.set("alpha","patrol-faction",-.65f);
        flags.set(PersonalCommissions.LOCAL,"beta");
        assertFalse(CoopBattleBridge.commissionHandoffLive(sector,npc,employer,faction));
        assertTrue(CoopBattleBridge.commissionHandoffLive(sector,npc,"",faction));
    }

    @Test void peaceReleasesOnlyTheOriginalInterceptionHoldWithoutWaitingForAnEncounter() {
        var world = new Diplomacy();
        world.set("alpha","patrol-faction",-.65f);
        var state = new HashMap<String,Object>();
        state.put("coop.career.commissions.v1",new HashMap<>(Map.of("guest-player","{\"faction\":\"alpha\"}")));
        var sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
            case "getPersistentData" -> state;
            case "getFaction" -> world.factions.get(args[0]);
            default -> null;
        });
        var pause = new CoopSharedPauseCoordinator();
        var transport = new RecordingNetService(CoopConnectionRole.HOST);
        var watcher = new CoopNpcThreatWatcher(transport,TestSessions.activeHostSession(),() -> 10,at -> {
            pause.beginEncounterHandoffHold("guest-player",false,at);
            return true;
        });
        watcher.scopePlayer("guest-player");
        var view = new CoopNpcThreatWatcher.FleetView("original-patrol","Patrol","patrol-faction",true,true,false,true,true,
                false,true,0f,3f,20f,400f,false,0f,0,0f);
        watcher.fireEngageGuest(view,100,"alpha");
        assertTrue(pause.encounterHandoffHold());
        assertEquals(Long.MIN_VALUE,watcher.expiredCommissionHandoff(sector));
        world.set("alpha","patrol-faction",0f);
        long expired = watcher.expiredCommissionHandoff(sector);
        assertEquals(100L,expired);
        pause.cancelEncounterHandoff("guest-b",expired);
        pause.cancelEncounterHandoff("guest-player",expired - 1);
        assertTrue(pause.encounterHandoffHold());
        pause.cancelEncounterHandoff("guest-player",expired);
        assertFalse(pause.encounterHandoffHold());
        assertEquals(Long.MIN_VALUE,watcher.expiredCommissionHandoff(sector));
    }

    private static final class Diplomacy {
        final Map<String,FactionAPI> factions = new HashMap<>();
        final Map<String,Float> relations = new HashMap<>();
        final AtomicBoolean declineCombat = new AtomicBoolean();

        Diplomacy() {
            for (String id : List.of("player","alpha","beta","patrol-faction")) {
                factions.put(id,proxy(FactionAPI.class,(method,args) -> switch (method) {
                    case "getId" -> id;
                    case "isHostileTo" -> relation(id,args[0] instanceof FactionAPI other ? other.getId() : (String)args[0]) <= -.5f;
                    default -> null;
                }));
            }
        }

        void set(String a,String b,float value) {
            relations.put(a+"/"+b,value);
            relations.put(b+"/"+a,value);
        }

        float relation(String a,String b) { return relations.getOrDefault(a+"/"+b,0f); }

        CampaignFleetAPI mirror() {
            var faction = new AtomicReference<>(factions.get("player"));
            return proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
                case "getFaction" -> faction.get();
                case "setFaction" -> { faction.set(factions.get(args[0])); yield null; }
                default -> null;
            });
        }

        CampaignFleetAPI npc() {
            var faction = factions.get("patrol-faction");
            var ai = proxy(CampaignFleetAIAPI.class,(method,args) -> switch (method) {
                case "isHostileTo" -> faction.isHostileTo(((CampaignFleetAPI)args[0]).getFaction());
                case "pickEncounterOption" -> {
                    assertEquals(true,args[2]);
                    var other = ((CampaignFleetAPI)args[1]).getFaction();
                    yield faction.isHostileTo(other) && !declineCombat.get() ? CampaignFleetAIAPI.EncounterOption.ENGAGE : null;
                }
                default -> null;
            });
            return proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
                case "getFaction" -> faction;
                case "getAI" -> ai;
                default -> null;
            });
        }
    }
}
