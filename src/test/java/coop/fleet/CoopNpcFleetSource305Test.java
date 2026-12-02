package coop.fleet;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static coop.fleet.CoopPlayerObservers305Test.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopNpcFleetSource305Test {
    static CoopNpcFleetSource source(java.util.function.Predicate<CampaignFleetAPI> mirror) {
        return new CoopNpcFleetSource(new CoopNpcFleetSource.Discovery() {
            public List<LocationAPI> allLocations(SectorAPI sector) { return sector.getAllLocations(); }
            public void forEachSpecial(SectorAPI sector, java.util.function.Consumer<CampaignFleetAPI> output) { }
            public boolean isMirror(CampaignFleetAPI fleet) { return mirror.test(fleet); }
        });
    }
    static final class Bounty extends com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel {
        CampaignFleetAPI target;
        @Override public CampaignFleetAPI getFleet(){return target;}
        @Override public boolean isEnded(){return false;}
        @Override public boolean isEnding(){return false;}
        @Override public boolean isHidden(){return false;}
        @Override public BountyResult getResult(){return null;}
    }
    @Test void activePassDoesNotEnumerateUnobservedLocationsAndFullPassStillDoes() {
        var coldReads=new AtomicInteger();
        var player=fleet("H",null); var near=fleet("near",null); var far=fleet("far",null);
        var active=api(LocationAPI.class,(m,a)->m.equals("getFleets")?new ArrayList<>(List.of(player,near,near)):null);
        var cold=api(LocationAPI.class,(m,a)->{
            if(m.equals("getFleets")){coldReads.incrementAndGet();return new ArrayList<>(List.of(far));}
            return null;
        });
        var sector=api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->player;
            case "getAllLocations"->new ArrayList<>(List.of(active,cold));
            default->null;
        });
        var source=source(f->false);
        var result=new ArrayList<CampaignFleetAPI>();
        source.forEachActive(sector,List.of(active),result::add);
        assertEquals(List.of(near),result); assertEquals(0,coldReads.get());
        result.clear(); source.forEachAll(sector,result::add);
        assertEquals(List.of(near,far),result); assertEquals(1,coldReads.get());
    }

    @Test void stationAndMirrorFilteringAreSharedByBothPasses() {
        var normal=fleet("normal",null); var mirror=fleet("mirror",null);
        var station=api(CampaignFleetAPI.class,(m,a)->m.equals("isStationMode")?true:null);
        var active=api(LocationAPI.class,(m,a)->m.equals("getFleets")?new ArrayList<>(List.of(mirror,station,normal)):null);
        var sector=sector(null); var result=new ArrayList<CampaignFleetAPI>();
        source(f->f==mirror).forEachActive(sector,List.of(active,active),result::add);
        assertEquals(List.of(normal),result);
    }

    @Test void hiddenDefendersAndBountyTargetsRemainVisibleOutsideTheFleetRoster() throws Exception {
        var defenderData=new HashMap<String,Object>();
        var memory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->switch(m){
            case "get","getFleet"->defenderData.get(a[0]);
            case "set"->{defenderData.put((String)a[0],a[1]);yield null;}
            default->null;
        });
        final LocationAPI[] place={null};
        var defender=api(CampaignFleetAPI.class,(m,a)->switch(m){
            case "getId"->"hidden";
            case "getMemoryWithoutUpdate"->memory;
            case "getBattle"->api(BattleAPI.class,(n,b)->null);
            case "getContainingLocation"->place[0];
            default->null;
        });
        var planetMemory=api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(m,a)->
                m.equals("getFleet")&&a[0].equals("$defenderFleet")?defender:null);
        var planet=api(SectorEntityToken.class,(m,a)->switch(m){
            case "getId"->"planet";case "getMemoryWithoutUpdate"->planetMemory;default->null;
        });
        place[0]=api(LocationAPI.class,(m,a)->switch(m){
            case "getFleets"->new ArrayList<CampaignFleetAPI>();
            case "getAllEntities"->new ArrayList<>(List.of(planet));default->null;
        });
        var bountyOnly=fleet("bounty-only",place[0]);
        var unsafeField=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");unsafeField.setAccessible(true);
        var unsafe=(sun.misc.Unsafe)unsafeField.get(null);
        Bounty first,second;
        var settings=com.fs.starfarer.api.Global.getSettings();var factory=com.fs.starfarer.api.Global.getFactory();
        try {
            com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            com.fs.starfarer.api.Global.setFactory(api(com.fs.starfarer.api.FactoryAPI.class,(m,a)->null));
            first=(Bounty)unsafe.allocateInstance(Bounty.class);first.target=defender;
            second=(Bounty)unsafe.allocateInstance(Bounty.class);second.target=bountyOnly;
        } finally {
            com.fs.starfarer.api.Global.setSettings(settings);com.fs.starfarer.api.Global.setFactory(factory);
        }
        var intel=api(IntelManagerAPI.class,(m,a)->m.equals("getIntel")?new ArrayList<>(List.of(first,second)):null);
        var sector=api(SectorAPI.class,(m,a)->switch(m){
            case "getAllLocations"->new ArrayList<>(List.of(place[0]));
            case "getIntelManager"->intel;default->null;
        });
        try {
            var out=new ArrayList<CampaignFleetAPI>();
            CoopNpcFleetReplicator.createFleetSource().forEachActive(sector,List.of(place[0]),out::add);
            assertEquals(List.of(defender,bountyOnly),out,"hidden and bounty side sources are preserved and deduplicated");
        } finally { coop.campaign.CoopExplorationDefenders.refresh(null); }
    }
}
