package coop.career;

import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.CovertOpsManager;
import exerelin.campaign.intel.rebellion.RebellionCreator;
import exerelin.utilities.NexConfig;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Offline native agent definitions and two separately owned wallets. */
final class NexAgentOfflineFixture implements AutoCloseable {
    final NexFleetDispatchFixture world;
    final Map<String,NexSpecialForcesCompositionTest.Inventory> owners=new LinkedHashMap<>();
    final Map<String,Map<String,Object>> localSaves=new LinkedHashMap<>();
    final int baseSalary, perLevel, maxAgents;
    final boolean specializations, invasions;
    NexAgentRoster roster;

    NexAgentOfflineFixture() throws Exception {
        world=new NexFleetDispatchFixture(new JSONObject(DEFINITIONS));
        world.createPerson=faction -> {
            var agent=NexSpecialForcesCompositionTest.person("Operative",null,faction);
            agent.setId(UUID.randomUUID().toString());
            return agent;
        };
        baseSalary=NexConfig.agentBaseSalary;
        perLevel=NexConfig.agentSalaryPerLevel;
        maxAgents=NexConfig.maxAgents;
        specializations=NexConfig.useAgentSpecializations;
        invasions=NexConfig.enableInvasions;
        NexConfig.agentBaseSalary=2_000;
        NexConfig.agentSalaryPerLevel=1_000;
        NexConfig.maxAgents=2;
        NexConfig.useAgentSpecializations=false;
        NexConfig.enableInvasions=true;
        CovertOpsManager.create();
        RebellionCreator.generate();
        reload();
    }

    void assign(String actor,MarketAPI port) {
        var owner=new NexSpecialForcesCompositionTest.Inventory(port.getPrimaryEntity());
        owners.put(actor,owner);
        localSaves.put(actor,new LinkedHashMap<>());
        present(actor);
    }

    void disconnect(String actor) { CoopGuestMirrorHandle.clearIfSame(actor,owners.get(actor).fleet); }
    void present(String actor) { CoopGuestMirrorHandle.publish(actor,owners.get(actor).fleet); }
    void reload() {
        world.reload();
        roster=new NexAgentRoster(world.sector,"H",world.book);
    }

    String apply(String actor,CareerTransfers.Effect transfer) {
        return new CareerTransfers(localSaves.get(actor),actor).apply(actor,transfer,owners.get(actor).fleet);
    }

    float credits(String actor) { return owners.get(actor).wallet.get(); }
    void credits(String actor,float amount) { owners.get(actor).wallet.set(amount); }

    @SuppressWarnings("unchecked")
    Map<String,NexAgentRoster.Personal> agents() {
        return (Map<String,NexAgentRoster.Personal>)world.save.get("coop.nex.personalAgents.v1");
    }

    void acknowledge(String actor,CareerTransfers.Effect transfer) {
        world.book.acknowledge(actor,transfer.id(),apply(actor,transfer));
    }

    @Override public void close() {
        NexConfig.agentBaseSalary=baseSalary;
        NexConfig.agentSalaryPerLevel=perLevel;
        NexConfig.maxAgents=maxAgents;
        NexConfig.useAgentSpecializations=specializations;
        NexConfig.enableInvasions=invasions;
        world.close();
    }

    private static final String DEFINITIONS="""
            {
              "eventFrequency":45,
              "baseInjuryChance":0.4,
              "industrySuccessMods":{"lionsguard":-0.25,"brdy_defhq":-0.25,"6emebureau":-0.4,"SCY_incom":-0.4},
              "industryDetectionMods":{"lionsguard":0.5,"brdy_defhq":0.5,"6emebureau":1,"SCY_incom":1},
              "actions":{
                "travel":{"name":"转移阵地","className":"exerelin.campaign.intel.agents.Travel","costScaling":false,"useAlertLevel":false,"listInIntel":false,"sortOrder":1},
                "injury":{"name":"入院治疗","className":"exerelin.campaign.intel.agents.Injury","time":40,"costScaling":false,"useAlertLevel":false,"listInIntel":false,"sortOrder":2},
                "raiseRelations":{"name":"提高关系","className":"exerelin.campaign.intel.agents.RaiseRelations","time":90,"successChance":0.6,"detectionChance":0,"detectionChanceFail":0.25,"useAlertLevel":false,"useIndustrySecurity":false,"effectMin":0.1,"effectMax":0.15,"repLossOnDetectionMin":0.1,"repLossOnDetectionMax":0.15,"baseCost":60000,"costScaling":false,"injuryChanceMult":0,"xp":500,"specializations":["negotiator","hybrid"],"sortOrder":3},
                "lowerRelations":{"name":"降低关系","className":"exerelin.campaign.intel.agents.LowerRelations","time":90,"successChance":0.65,"detectionChance":0,"detectionChanceFail":0.35,"useAlertLevel":false,"useIndustrySecurity":false,"effectMin":0.15,"effectMax":0.2,"repLossOnDetectionMin":0.1,"repLossOnDetectionMax":0.15,"baseCost":60000,"costScaling":false,"injuryChanceMult":0,"xp":500,"specializations":["negotiator","hybrid"],"sortOrder":4},
                "destabilizeMarket":{"name":"扰乱秩序","className":"exerelin.campaign.intel.agents.DestabilizeMarket","time":20,"successChance":0.65,"detectionChance":0.3,"detectionChanceFail":0.4,"effectMin":2,"effectMax":2,"repLossOnDetectionMin":0.15,"repLossOnDetectionMax":0.2,"alertLevelIncrease":0.2,"baseCost":20000,"xp":750,"specializations":["saboteur","hybrid"],"sortOrder":5},
                "sabotageIndustry":{"name":"瘫痪设施","className":"exerelin.campaign.intel.agents.SabotageIndustry","time":45,"successChance":0.5,"detectionChance":0.5,"detectionChanceFail":0.75,"effectMin":40,"effectMax":50,"repLossOnDetectionMin":0.2,"repLossOnDetectionMax":0.25,"alertLevelIncrease":0.4,"baseCost":30000,"injuryChanceMult":2,"xp":1500,"specializations":["saboteur"],"sortOrder":6},
                "destroyCommodities":{"name":"破坏仓库","className":"exerelin.campaign.intel.agents.DestroyCommodityStocks","time":25,"successChance":0.65,"detectionChance":0.25,"detectionChanceFail":0.4,"effectMin":2,"effectMax":3,"repLossOnDetectionMin":0.15,"repLossOnDetectionMax":0.2,"alertLevelIncrease":0.2,"baseCost":25000,"costScaling":false,"xp":1000,"specializations":["saboteur","hybrid"],"sortOrder":7},
                "infiltrateCell":{"time":30,"name":"遏制左径","className":"exerelin.campaign.intel.agents.InfiltrateCell","successChance":0.75,"useAlertLevel":false,"repLossOnDetectionMin":0.2,"repLossOnDetectionMax":0.25,"alertLevelIncrease":0,"baseCost":20000,"injuryChanceMult":1.5,"xp":600,"sortOrder":8},
                "instigateRebellion":{"time":75,"name":"煽动叛乱","className":"exerelin.campaign.intel.agents.InstigateRebellion","successChance":0.5,"detectionChance":0.3,"detectionChanceFail":0.6,"repLossOnDetectionMin":0.25,"repLossOnDetectionMax":0.3,"alertLevelIncrease":0.5,"baseCost":50000,"injuryChanceMult":1.5,"xp":2000,"specializations":["negotiator"],"sortOrder":9},
                "procureShip":{"time":40,"name":"采购舰船","className":"exerelin.campaign.intel.agents.ProcureShip","successChance":0.75,"detectionChance":0.4,"detectionChanceFail":0.5,"repLossOnDetectionMin":0.03,"repLossOnDetectionMax":0.06,"alertLevelIncrease":0.2,"baseCost":2,"costScaling":false,"injuryChanceMult":0,"xp":750,"sortOrder":10},
                "procureEquipment":{"time":30,"name":"采购设备","className":"exerelin.campaign.intel.agents.ProcureEquipment","detectionChance":0,"detectionChanceFail":0,"effectMin":50000,"effectMax":50000,"alertLevelIncrease":0.15,"baseCost":1.2,"costScaling":false,"injuryChanceMult":0,"xp":300,"sortOrder":10.5},
                "findPirateBase":{"name":"搜捕海盗","className":"exerelin.campaign.intel.agents.FindPirateBase","time":2,"costScaling":false,"useAlertLevel":false,"sortOrder":11},
                "recruitAgent":{"time":120,"name":"招募特工","className":"exerelin.campaign.intel.agents.RecruitAgent","successChance":1,"useAlertLevel":false,"alertLevelIncrease":0,"costScaling":false,"injuryChanceMult":0,"xp":1000,"sortOrder":12},
                "counterInsurgency":{"time":30,"name":"镇压叛乱","className":"exerelin.campaign.intel.agents.CounterInsurgency","successChance":0.75,"useAlertLevel":false,"effectMin":100,"effectMax":120,"repLossOnDetectionMin":0.1,"repLossOnDetectionMax":0.15,"alertLevelIncrease":0,"baseCost":30000,"injuryChanceMult":1.5,"xp":900,"sortOrder":9.5}
              }
            }
            """;
}
