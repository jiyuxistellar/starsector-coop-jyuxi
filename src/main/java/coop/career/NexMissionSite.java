package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.campaign.ai.FleetAIFlags;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.groundbattle.*;
import exerelin.campaign.intel.missions.*;
import exerelin.campaign.intel.missions.remnant.OmegaWeapons;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import java.util.function.BiPredicate;
import org.lwjgl.util.vector.Vector2f;

/** Native mission objects identify the work site. Names and map coordinates alone do not authorize a handoff. */
final class NexMissionSite {
    static final VarHandle BUILDER = field(BuildStation.class,"builderFleet",CampaignFleetAPI.class);
    static final VarHandle DELIVERY = field(SupplyRebellion.class,"deliveryContact",PersonAPI.class);
    static final VarHandle REBEL_MARKET = field(SupplyRebellion.class,"deliveryMarket",MarketAPI.class);
    static final VarHandle TUTOR = field(GroundBattleTutorial.class,"contact",PersonAPI.class);
    static final VarHandle PLANET = field(GroundBattleTutorial.class,"planet",PlanetAPI.class);
    static final VarHandle BATTLE = field(GroundBattleTutorial.class,"battle",GroundBattleIntel.class);
    static final VarHandle CONQUEST = field(ConquestMissionContact.class,"market",MarketAPI.class);
    static final VarHandle SPONSOR = field(ConquestMissionContact.class,"faction",FactionAPI.class);
    static final VarHandle WEAPONS = field(OmegaWeapons.class,"weapons",List.class);
    static final String TUTOR_OWNER = "coop.nex.tutorialDefender.v1";

    static VarHandle field(Class<?> type,String name,Class<?> value) {
        try { return MethodHandles.privateLookupIn(type,MethodHandles.lookup()).findVarHandle(type,name,value); }
        catch (ReflectiveOperationException ex) { throw new ExceptionInInitializerError(ex); }
    }
    static boolean initial(BaseHubMission m) {
        var s=m.getCurrentStage();
        return NexMilitaryContract.initial(m) || s==BuildStation.Stage.DELIVER || s==SupplyRebellion.Stage.TALK_TO_PERSON
                || s==GroundBattleTutorial.Stage.START || s==ConquestMissionContact.Stage.CAPTURE;
    }
    static boolean current(MarketAPI m,SectorAPI sector) {
        return m!=null && m.isInEconomy() && m.getPrimaryEntity()!=null && sector.getEconomy().getMarket(m.getId())==m;
    }
    static boolean correctPort(String actor,CampaignFleetAPI fleet,PersonAPI person,MarketAPI m,SectorAPI sector,BiPredicate<String,String> dock) {
        return current(m,sector) && person!=null && person.getMarket()==m && m.getPeopleCopy().contains(person)
                && dock.test(actor,m.getId()) && NativeCareerMissions.near(fleet,m.getPrimaryEntity());
    }
    static CampaignFleetAPI originalBuilder(BuildStation build) {
        var builder=(CampaignFleetAPI)BUILDER.get(build);
        if (builder==null || !builder.isAlive() || builder.isDespawning() || builder.getBattle()!=null) return null;
        var flags=builder.getMemoryWithoutUpdate();
        return flags!=null && flags.get("$nex_buildStation_ref")==build && flags.getBoolean("$nex_buildStation_builder")?builder:null;
    }
    static boolean atSite(BaseHubMission m,String actor,CampaignFleetAPI fleet,SectorAPI sector,BiPredicate<String,String> dock) {
        if (fleet==null || !fleet.isAlive() || fleet.getBattle()!=null || m.isEnding() || m.isEnded()) return false;
        var stage=m.getCurrentStage();
        if (m instanceof BuildStation build && stage==BuildStation.Stage.DELIVER) {
            return NativeCareerMissions.near(fleet,originalBuilder(build));
        }
        if (m instanceof SupplyRebellion rebellion && stage==SupplyRebellion.Stage.TALK_TO_PERSON) {
            var person=(PersonAPI)DELIVERY.get(rebellion);
            var market=(MarketAPI)REBEL_MARKET.get(rebellion);
            return !fleet.isTransponderOn() && correctPort(actor,fleet,person,market,sector,dock)
                    && person.getMemoryWithoutUpdate().getBoolean("$nex_supReb_needsCommodity")
                    && person.getMemoryWithoutUpdate().get("$nex_supReb_ref")==rebellion;
        }
        if (m instanceof GroundBattleTutorial tut && sector.getMemoryWithoutUpdate().get("$nex_gbTut_ref")==tut) {
            var planet=(PlanetAPI)PLANET.get(tut);
            var person=(PersonAPI)TUTOR.get(tut);
            if (planet==null || !correctPort(actor,fleet,person,planet.getMarket(),sector,dock)
                    || !person.getMemoryWithoutUpdate().getBoolean("$nex_gbTut_contact")) return false;
            if (stage==GroundBattleTutorial.Stage.START) return BATTLE.get(tut)==null && GroundBattleIntel.getOngoing(planet.getMarket())==null;
            return stage==GroundBattleTutorial.Stage.TALK_TO_CONTACT_AFTER && BATTLE.get(tut) instanceof GroundBattleIntel g
                    && g.getMarket()==planet.getMarket() && g.getOutcome()==GroundBattleIntel.BattleOutcome.DEFENDER_VICTORY;
        }
        return false;
    }
    static Map<String,Integer> materials(BaseHubMission m) {
        Map<String,Integer> out=new TreeMap<>();
        if (m instanceof BuildStation) for (var item:BuildStation.COMMODITIES_REQUIRED.keySet())
            out.put(item,BuildStation.getCommodityRequired(item));
        if (m instanceof SupplyRebellion supply) for (var item:SupplyRebellion.BASE_COMMODITIES_REQUIRED.keySet())
            out.put(item,supply.getCommodityRequired(item));
        return out;
    }
    private static final String DELIVERY_WITNESS = "coop.nex.privateDelivery.v1";

    static boolean prepareDelivery(SectorAPI sector, BaseHubMission m, String transaction, Map<String,Integer> costs) {
        if (m instanceof BuildStation build) return NexStationDelivery.prepare(sector, build, transaction, costs);
        return m instanceof SupplyRebellion supply && NexRebellionDelivery.prepare(sector, supply, transaction, costs);
    }

    static boolean confirmDelivery(SectorAPI sector, BaseHubMission m, String transaction) {
        var memory=sector.getMemoryWithoutUpdate();
        String key = DELIVERY_WITNESS + "." + transaction;
        if (m.getResult()==null) {
            if (memory.get(key)!=m) {
                boolean applied = m instanceof BuildStation build && NexStationDelivery.resume(sector, build, transaction)
                        || m instanceof SupplyRebellion supply && NexRebellionDelivery.resume(sector, supply, transaction);
                if (!applied) return false;
                memory.set(key, m);
            }
            if (m instanceof BuildStation build) build.setCurrentStage(BuildStation.Stage.COMPLETED,null,null);
            else if (m instanceof SupplyRebellion supply) supply.setCurrentStage(SupplyRebellion.Stage.COMPLETED,null,null);
        }
        boolean confirmed=m.getResult()!=null && m.getResult().success;
        if (confirmed) {
            memory.unset(key);
            if (m instanceof BuildStation) NexStationDelivery.clear(sector, transaction);
            else if (m instanceof SupplyRebellion) NexRebellionDelivery.clear(sector, transaction);
        }
        return confirmed;
    }

    static boolean tutorialStarted(SectorAPI sector,GroundBattleTutorial tutorial,String owner) {
        var battle = tutorialBattle(tutorial, owner);
        if (battle == null) return false;
        return registeredBattle(sector, battle) || tutorial.getCurrentStage()==GroundBattleTutorial.Stage.TALK_TO_CONTACT_AFTER
                || tutorial.getCurrentStage()==GroundBattleTutorial.Stage.COMPLETED || battle.getOutcome() != null;
    }

    static boolean registeredBattle(SectorAPI sector, GroundBattleIntel battle) {
        if (battle == null || sector.getIntelManager() == null) return false;
        var titled = sector.getIntelManager().getIntel(GroundBattleIntel.class);
        return titled != null && titled.stream().anyMatch(intel -> intel == battle);
    }

    static void restoreGroundRegistration(SectorAPI sector, GroundBattleIntel battle) {
        if (battle.getOutcome() != null || !registeredBattle(sector, battle)) return;
        // The native start can stop after adding intel and before attaching its campaign updates.
        var scripts = sector.getScripts();
        if (scripts != null && scripts.stream().noneMatch(script -> script == battle)) sector.addScript(battle);
        var listeners = sector.getListenerManager();
        if (listeners != null && !listeners.hasListener(battle)) listeners.addListener(battle);
    }

    static void resumeTutorial(SectorAPI sector, GroundBattleTutorial tutorial, String owner) {
        var battle = tutorialBattle(tutorial, owner);
        if (battle == null || tutorial.getCurrentStage() != GroundBattleTutorial.Stage.BATTLE) return;
        if (battle.getOutcome() != null) {
            tutorial.reportBattleEnded(battle);
        } else {
            restoreGroundRegistration(sector, battle);
            if (sector.getListenerManager() != null && !sector.getListenerManager().hasListener(tutorial))
                sector.getListenerManager().addListener(tutorial);
            bindTutorialPatrol(sector, (PlanetAPI) PLANET.get(tutorial), CoopGuestMirrorHandle.current(owner), owner, false);
        }
    }

    private static GroundBattleIntel tutorialBattle(GroundBattleTutorial tutorial, String owner) {
        return BATTLE.get(tutorial) instanceof GroundBattleIntel battle && owner.equals(battle.getCustomData().get(TUTOR_OWNER))
                && PLANET.get(tutorial) instanceof PlanetAPI planet && battle.getMarket() == planet.getMarket() ? battle : null;
    }

    static void startTutorial(SectorAPI sector,GroundBattleTutorial tut,CampaignFleetAPI actor,String owner) {
        var planet=(PlanetAPI)PLANET.get(tut);
        var market=planet.getMarket();
        var enemy=sector.getFaction(GroundBattleTutorial.ENEMY_FACTION);
        var battle=new GroundBattleIntel(market,enemy,planet.getFaction());
        BATTLE.set(tut,battle);
        battle.getCustomData().put(TUTOR_OWNER,owner);
        GBUtils.setGarrisonDamageMemory(market,Math.min(0.5f,GBUtils.getGarrisonDamageMemory(market)+0.2f));
        battle.setEndIfPeace(false);
        battle.init();
        float strength=GBUtils.estimateTotalDefenderStrength(battle,true);
        int heavy=Math.round(strength*0.4f/GroundUnit.HEAVY_COUNT_DIVISOR);
        int marines=Math.round(strength*0.65f);
        marines+=heavy*GroundUnitDef.getUnitDef(GroundUnitDef.HEAVY).personnel.mult;
        battle.autoGenerateUnits(marines,heavy,enemy,true,false);
        if (!sector.getListenerManager().hasListener(tut)) sector.getListenerManager().addListener(tut);
        battle.start();
        battle.runAI(true,false);
        battle.setImportant(true);
        bindTutorialPatrol(sector, planet, actor, owner, true);
        tut.setCurrentStage(GroundBattleTutorial.Stage.BATTLE,null,null);
    }

    private static void bindTutorialPatrol(SectorAPI sector, PlanetAPI planet, CampaignFleetAPI captain, String owner, boolean starting) {
        var location = planet.getContainingLocation();
        var pirates = sector.getFaction(GroundBattleTutorial.ENEMY_FACTION);
        if (location == null || pirates == null) return;
        for (var fleet : location.getFleets()) {
            var memory = fleet.getMemoryWithoutUpdate();
            if (fleet.getFaction() != pirates || !fleet.isAlive() || fleet.isDespawning() || memory == null
                    || !memory.contains(GroundBattleTutorial.MEM_KEY_ENEMY_FLEET)) continue;
            Object assigned = memory.get(CoopMissionPursuit.OWNER);
            if (assigned != null && (!owner.equals(assigned) || fleet.hasScriptOfClass(CoopMissionPursuit.class))) continue;
            if (!starting && !memory.getBoolean(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE)) continue;
            float expires = memory.getExpire(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE);
            float duration = starting || expires <= 0 ? Math.max(1000f, expires) : expires;
            if (starting) {
                memory.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, true, duration);
                memory.set(MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE_ONE_BATTLE_ONLY, true, duration);
                memory.unset(MemFlags.MEMORY_KEY_MAKE_ALLOW_DISENGAGE);
                memory.set(MemFlags.MEMORY_KEY_MAKE_HOSTILE, true, duration);
            }
            memory.unset(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
            memory.unset(MemFlags.FLEET_DO_NOT_IGNORE_PLAYER);
            if (captain != null) memory.set(FleetAIFlags.PLACE_TO_LOOK_FOR_TARGET, new Vector2f(captain.getLocation()), duration);
            if (fleet.getAI() == null) fleet.setAI(Global.getFactory().createFleetAI(fleet));
            var order = fleet.getCurrentAssignment();
            if (order != null && order.getAssignment() == FleetAssignment.INTERCEPT) fleet.removeFirstAssignment();
            CoopMissionPursuit.bindTutorial(fleet, owner, duration);
        }
    }
}
