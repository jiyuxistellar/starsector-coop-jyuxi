package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.RelationshipAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopGalatiaReportTest {
    @Test void aColdArchiveCanRestoreThePersonalReportBeforeTheLocalPlayerIdIsWritten() {
        var old=Global.getSector();
        try {
            var recovered=new World();
            Global.setSector(recovered.sector);
            var pending=Map.of("actor","A","contact","old-commander","stage","PENDING");
            CoopGalatiaReport.restore(recovered.sector,pending,"A",false);
            assertTrue(CoopGalatiaReport.capture(recovered.sector).isEmpty());
            recovered.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"A");
            recovered.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"room");
            assertEquals(pending,CoopGalatiaReport.capture(recovered.sector));
            assertThrows(IllegalArgumentException.class,()->CoopGalatiaReport.restore(recovered.sector,pending,"B",false));
            assertTrue(recovered.select(false));
            assertEquals(0f,recovered.factionRep);
            assertTrue(recovered.select(true));
            assertEquals(.05f,recovered.factionRep);
            assertEquals(.10f,recovered.personRep);
            assertEquals(List.of("tutReport1"),recovered.options);
            assertEquals(1,recovered.awards.size());
            assertFalse(recovered.select(true));
            CoopGalatiaReport.restore(recovered.sector,pending,"A",false);
            assertFalse(recovered.select(false));
            assertEquals("DONE",CoopGalatiaReport.capture(recovered.sector).get("stage"));
        } finally { Global.setSector(old); }
    }

    @Test void theHostAcceptsOnlyTheAuthenticatedSeatAndSameCampaignOnceAfterReload() {
        var before=Global.getSector();
        try {
            var a=new World();
            Global.setSector(a.sector);
            a.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"room");
            a.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"A");
            CoopGalatiaReport.restore(a.sector,Map.of("actor","A","contact","old-commander","stage","DONE"),"A",false);
            var packet=new HashMap<String,Object>();
            CoopGalatiaReport.write(a.sector,packet);
            var host=new World();
            Global.setSector(host.sector);
            host.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"another-room");
            CoopGalatiaReport.receive(host.sector,"A",packet,host.awards::add);
            host.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"room");
            for (String peer:List.of("B","C","H")) CoopGalatiaReport.receive(host.sector,peer,packet,host.awards::add);
            assertTrue(host.awards.isEmpty());
            CoopGalatiaReport.receive(host.sector,"A",packet,host.awards::add);
            CoopGalatiaReport.receive(host.sector,"A",packet,host.awards::add);
            assertEquals(List.of(host.market),host.awards);
        } finally { Global.setSector(before); }
    }

    private static final class World {
        final Map<String,Object> save=new HashMap<>();
        final List<MarketAPI> awards=new ArrayList<>();
        final List<String> options=new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI memory=memory(new HashMap<>());
        final com.fs.starfarer.api.campaign.rules.MemoryAPI contact=memory(new HashMap<>());
        float factionRep,personRep;
        final FactionAPI heg=proxy(FactionAPI.class,(m,p)->m.equals("getId")?Factions.HEGEMONY:null);
        final FactionAPI player=proxy(FactionAPI.class,(m,p)->m.equals("getRelationship")?factionRep:null);
        final PersonAPI commander=proxy(PersonAPI.class,(m,p)->switch(m) {
            case "getId" -> "native-jangala-commander";
            case "getFaction" -> heg;
            case "getPostId" -> Ranks.POST_STATION_COMMANDER;
            case "getMemoryWithoutUpdate" -> contact;
            case "getRelToPlayer" -> proxy(RelationshipAPI.class,(key,args)->key.equals("getRel")?personRep:null);
            default -> null;
        });
        final CommDirectoryEntryAPI entry=proxy(CommDirectoryEntryAPI.class,(m,p)->m.equals("getEntryData")?commander:null);
        final CommDirectoryAPI directory=proxy(CommDirectoryAPI.class,(m,p)->switch(m) {
            case "getEntriesCopy" -> List.of(entry);
            case "getEntryForPerson" -> p[0]==commander?entry:null;
            default -> null;
        });
        final MarketAPI market=proxy(MarketAPI.class,(m,p)->switch(m) {
            case "getId" -> "jangala";
            case "getFactionId" -> Factions.HEGEMONY;
            case "getFaction" -> heg;
            case "isInEconomy" -> true;
            case "getCommDirectory" -> directory;
            default -> null;
        });
        final SectorEntityToken token=proxy(SectorEntityToken.class,(m,p)->switch(m) {
            case "getMarket" -> market;
            case "getActivePerson" -> commander;
            default -> null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(m,p)->switch(m) {
            case "getPersistentData" -> save;
            case "getPlayerMemoryWithoutUpdate","getMemoryWithoutUpdate" -> memory;
            case "getPlayerFaction" -> player;
            case "getFaction" -> heg;
            case "getStarSystem" -> proxy(StarSystemAPI.class,(key,args)->key.equals("getEntityById")?token:null);
            case "getEconomy" -> proxy(EconomyAPI.class,(key,args)->key.equals("getMarket")?market:null);
            case "adjustPlayerReputation" -> {
                float amount=((CustomRepImpact)((RepActionEnvelope)p[0]).param).delta;
                if (p[1]==commander) personRep+=amount;
                else factionRep+=amount;
                yield new ReputationAdjustmentResult(amount);
            }
            default -> null;
        });
        final OptionPanelAPI optionPanel=proxy(OptionPanelAPI.class,(m,p)->{
            if (m.equals("addOption")) options.add((String)p[1]);
            if (m.equals("clearOptions")) options.clear();
            return null;
        });
        final InteractionDialogAPI dialog=proxy(InteractionDialogAPI.class,(m,p)->switch(m) {
            case "getInteractionTarget" -> token;
            case "getTextPanel" -> proxy(TextPanelAPI.class,(key,args)->null);
            case "getOptionPanel" -> optionPanel;
            default -> null;
        });
        boolean select(boolean complete) { return CoopGalatiaReport.rule(dialog,Map.of(MemKeys.LOCAL,contact),complete,awards::add); }
    }
}
