package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.SpySatDeployment;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static coop.compat.CoopNexCommandLedger.json;

final class NativeSpySatDeployment {
    static final String SPEC="ssat";
    static final String REFERENCE="$ssat_ref";
    static final String TARGET="$ssat_target";
    static final String COMPLETED="$ssat_completed";
    static final String CHOICE="MISSION_FIELD.ssat.DEPLOY.0";
    private static final String TABLE="spySatDeployments";
    private static final VarHandle MARKET=field("market",MarketAPI.class);
    private static final VarHandle NODE=field("target",SectorEntityToken.class);

    private NativeSpySatDeployment() {}

    private static VarHandle field(String name,Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(SpySatDeployment.class,MethodHandles.lookup())
                    .findVarHandle(SpySatDeployment.class,name,type);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    static boolean exact(Object mission) {
        return mission instanceof SpySatDeployment sat && sat.getClass()==SpySatDeployment.class && SPEC.equals(sat.getMissionId());
    }

    static String offerProof(BaseHubMission mission) {
        if (!exact(mission) || mission.getCurrentStage()!=null || mission.isMissionCreationAborted()
                || MARKET==null || NODE==null || NODE.get(mission)==null
                || !(MARKET.get(mission) instanceof MarketAPI market) || !market.isInEconomy()) return null;
        var issuer=mission.getPerson();
        var faction=issuer==null?null:issuer.getFaction();
        if (market.getId()==null || faction==null || faction.getId()==null || mission.getCreditsReward()<=0) return null;
        var worlds=CoopWorldIdentityRegistry.wireIndexOrNull();
        String marketId=worlds==null?market.getId():worlds.toWireMarket(market.getId());
        return CareerBoard.hash(json(List.of(marketId,faction.getId(),mission.getCreditsReward(),mission.getXPReward())));
    }

    static String offerDetail(BaseHubMission mission) {
        var market=(MarketAPI)MARKET.get(mission);
        return Objects.toString(market.getName(),market.getId())+" · "+mission.getCreditsReward()+" 信用点";
    }

    static SectorEntityToken target(SectorAPI sector,SpySatDeployment mission) {
        if (!exact(mission) || mission.getCurrentStage()!=SpySatDeployment.Stage.DEPLOY
                || mission.getResult()!=null || mission.isEnding() || mission.isEnded() || NODE==null || MARKET==null
                || !(MARKET.get(mission) instanceof MarketAPI market) || !market.isInEconomy()
                || !(NODE.get(mission) instanceof SectorEntityToken node) || !node.isAlive() || node.getId()==null
                || node.getContainingLocation()==null || node.getLocation()==null || sector.getEntityById(node.getId())!=node) return null;
        var flags=node.getMemoryWithoutUpdate();
        return flags!=null && flags.get(REFERENCE)==mission && flags.getBoolean(TARGET)?node:null;
    }

    static boolean ready(SectorAPI sector,SpySatDeployment mission,CampaignFleetAPI fleet,String visited) {
        var node=target(sector,mission);
        return node!=null && node.getId().equals(visited) && fleet!=null && fleet.isAlive() && !fleet.isDespawning()
                && fleet.getBattle()==null && !fleet.isInHyperspaceTransition() && NativeCareerMissions.near(fleet,node)
                && !CoopKallichoreAction.detected(fleet) && !node.getMemoryWithoutUpdate().getBoolean(COMPLETED);
    }

    private record Receipt(String actor,String target,int credits,int xp,String standing,boolean deploy) {
        String wire() { return json(List.of(actor,target,credits,xp,standing,deploy?1:0)); }
        Receipt authorize() { return new Receipt(actor,target,credits,xp,standing,true); }
        static Receipt read(String raw) {
            if (raw==null) return null;
            var value=(List<?>)CoopJson.parse(raw);
            return new Receipt((String)value.get(0),(String)value.get(1),Math.toIntExact((Long)value.get(2)),
                    Math.toIntExact((Long)value.get(3)),(String)value.get(4),Long.valueOf(1).equals(value.get(5)));
        }
    }

    static boolean pending(SectorAPI sector,String id) {
        if (!(sector.getPersistentData().get("coop.career."+TABLE+".v1") instanceof Map<?,?> records)
                || !(records.get(id) instanceof String saved)) return false;
        return Receipt.read(saved).deploy();
    }

    static boolean assign(SectorAPI sector,String id,SpySatDeployment mission,String actor) {
        var node=target(sector,mission);
        if (node==null) return false;
        var receipts=CareerBoard.table(sector.getPersistentData(),TABLE);
        var old=Receipt.read(receipts.get(id));
        if (old!=null) return old.actor().equals(actor) && old.target().equals(node.getId());
        int credits=mission.getCreditsReward(), xp=mission.getXPReward();
        String standing=CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        if (credits<=0 || credits>100_000_000 || xp<0 || xp>100_000_000 || standing==null) return false;
        receipts.put(id,new Receipt(actor,node.getId(),credits,xp,standing,false).wire());
        muteNativeRewards(mission);
        return true;
    }

    static boolean deploy(SectorAPI sector,CareerTransfers transfers,String id,SpySatDeployment mission,
                          String actor,CampaignFleetAPI fleet,String visited) {
        if (!actor.equals(CareerBoard.table(sector.getPersistentData(),"owners").get(id))
                || !ready(sector,mission,fleet,visited)) return false;
        if (!assign(sector,id,mission,actor)) return false;
        var receipts=CareerBoard.table(sector.getPersistentData(),TABLE);
        var receipt=Receipt.read(receipts.get(id));
        if (receipt.deploy()) return false;
        var authorized=receipt.authorize();
        receipts.put(id,authorized.wire());
        advance(sector,transfers,id,mission,authorized);
        return true;
    }

    static void reconcile(SectorAPI sector,CareerTransfers transfers,Map<String,IntelInfoPlugin> missions) {
        var receipts=CareerBoard.table(sector.getPersistentData(),TABLE);
        for (var id:List.copyOf(receipts.keySet())) {
            if (missions.get(id) instanceof SpySatDeployment mission && exact(mission))
                advance(sector,transfers,id,mission,Receipt.read(receipts.get(id)));
        }
    }

    private static void advance(SectorAPI sector,CareerTransfers transfers,String id,SpySatDeployment mission,Receipt receipt) {
        if (mission.getCurrentStage()==SpySatDeployment.Stage.DEPLOY) {
            muteNativeRewards(mission);
            if (definitivelyLost(mission,receipt.target())) {
                mission.setCurrentStage(SpySatDeployment.Stage.FAILED,null,null);
            } else if (receipt.deploy()) {
                var node=target(sector,mission);
                if (node==null || !receipt.target().equals(node.getId())) return;
                node.getMemoryWithoutUpdate().set(COMPLETED,true);
                mission.checkStageChangesAndTriggers(null,null);
            }
        }
        var result=mission.getResult();
        if (result==null) return;
        String base=id+".spySat";
        if (mission.getCurrentStage()==SpySatDeployment.Stage.FAILED && !result.success) {
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),CareerBoard.hash(base),receipt.actor(),receipt.standing(),false);
        } else if (receipt.deploy() && mission.getCurrentStage()==SpySatDeployment.Stage.COMPLETED && result.success) {
            transfers.queue(new CareerTransfers.Effect(base+".credits",receipt.actor(),"CREDITS","","",receipt.credits()));
            if (receipt.xp()>0) transfers.queue(new CareerTransfers.Effect(base+".xp",receipt.actor(),"XP","","",receipt.xp()));
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),CareerBoard.hash(base),receipt.actor(),receipt.standing(),true);
        }
    }

    private static boolean definitivelyLost(SpySatDeployment mission,String target) {
        return NODE!=null && NODE.get(mission) instanceof SectorEntityToken node && target.equals(node.getId())
                && (!node.isAlive() || MARKET!=null && MARKET.get(mission) instanceof MarketAPI market && !market.isInEconomy());
    }

    private static void muteNativeRewards(SpySatDeployment mission) {
        mission.setCreditReward(0);
        mission.setXPReward(0);
        mission.setRepPersonChangesNone();
        mission.setRepFactionChangesNone();
        mission.setDoNotAutoAddPotentialContactsOnSuccess();
    }
}
