package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.colony.CoopColonyProvenance;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexGovernorshipHandoffTest {
    @Test void aProvenMarketCanBeTransferredAcrossAllFourSeatsAndAnOldOfferCannotChangeItAgain() {
        var save=new HashMap<String,Object>();
        var names=Map.of("H","Host","A","A","B","B","C","C");
        var loc=proxy(LocationAPI.class,(name,args)->null);
        var point=new Vector2f(30,0);
        var values=new HashMap<String,Object>();
        var flags=proxy(MemoryAPI.class,(name,args)->switch(name){
            case "getString", "get" -> values.get(args[0]);
            case "set" -> { values.put((String)args[0],args[1]);yield null; }
            default -> null;
        });
        var token=proxy(SectorEntityToken.class,(name,args)->switch(name){
            case "getContainingLocation" -> loc;case "getLocation" -> point;default -> null;});
        var market=proxy(MarketAPI.class,(name,args)->switch(name){
            case "getId" -> "settlement";case "getFactionId" -> Factions.PLAYER;case "getName" -> "Settlement";
            case "isInEconomy","isPlayerOwned" -> true;case "getPrimaryEntity" -> token;
            case "getMemoryWithoutUpdate" -> flags;default -> null;});
        var economy=proxy(EconomyAPI.class,(name,args)->switch(name){
            case "getMarketsCopy" -> List.of(market);case "getMarket" -> "settlement".equals(args[0])?market:null;default -> null;});
        var fleet=proxy(CampaignFleetAPI.class,(name,args)->switch(name){
            case "isAlive" -> true;case "getContainingLocation" -> loc;case "getLocation" -> point;default -> null;});
        var sector=proxy(SectorAPI.class,(name,args)->switch(name){
            case "getEconomy" -> economy;case "getPlayerFleet" -> fleet;case "getPersistentData" -> save;default -> null;});
        try {
            for (String actor:List.of("A","B","C")) CoopGuestMirrorHandle.publish(actor,fleet);
            CoopColonyProvenance.record(market,"H");
            var seats=List.of("H","A","B","C","H");
            for (int i=0;i<seats.size()-1;i++) {
                String owner=seats.get(i),recipient=seats.get(i+1);
                var desk=new NexGovernorshipHandoff(sector,"H",(actor,id)->true,()->names);
                var offer=desk.cards(owner).get(0);
                desk.choose(owner,offer,"offer."+CareerBoard.hash(recipient));
                assertEquals(owner,CoopColonyProvenance.owner(market));
                var afterLoad=new NexGovernorshipHandoff(sector,"H",(actor,id)->true,()->names);
                var acceptance=afterLoad.cards(recipient).get(0);
                afterLoad.choose(owner,acceptance,"accept");
                assertEquals(owner,CoopColonyProvenance.owner(market));
                afterLoad.choose(recipient,acceptance,"accept");
                assertEquals(recipient,CoopColonyProvenance.owner(market));
                afterLoad.choose(owner,offer,"offer."+CareerBoard.hash(recipient));
                assertEquals(recipient,CoopColonyProvenance.owner(market));
            }
        } finally {CoopGuestMirrorHandle.clear();}
    }
}
