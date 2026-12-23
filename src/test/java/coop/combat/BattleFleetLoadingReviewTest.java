package coop.combat;

import com.fs.starfarer.api.campaign.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class BattleFleetLoadingReviewTest {
    private static SectorAPI sector(List<LocationAPI> places){
        return proxy(SectorAPI.class,(name,args)->name.equals("getAllLocations")?places:null);
    }
    @Test void distinguishesAnUnloadedLocationFromAConfirmedMissingFleet(){
        var missing=proxy(LocationAPI.class,(name,args)->null);
        var empty=proxy(LocationAPI.class,(name,args)->name.equals("getFleets")?List.of():null);
        assertTrue(CoopBattleBridge.lookUpBattleFleet(sector(null),"npc").unreadable());
        assertTrue(CoopBattleBridge.lookUpBattleFleet(sector(List.of(missing,empty)),"npc").unreadable());
        assertFalse(CoopBattleBridge.lookUpBattleFleet(sector(List.of(empty)),"npc").unreadable());
        var target=proxy(CampaignFleetAPI.class,(name,args)->name.equals("getId")?"npc":null);
        var ready=proxy(LocationAPI.class,(name,args)->name.equals("getFleets")?List.of(target):null);
        var found=CoopBattleBridge.lookUpBattleFleet(sector(List.of(missing,ready)),"npc");
        assertSame(target,found.fleet());assertFalse(found.unreadable());
    }
}
