package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.campaign.CoopD11ASBountyTest.api;

class CoopD11AUBountyTest {
    @Test void missingClueAndTargetStillReturnTheKnownStarSystemAnchor() {
        var anchor=api(SectorEntityToken.class,(m,a)->null);
        var system=api(StarSystemAPI.class,(m,a)->switch(m){
            case "getId"->"sys";case "getName"->"测试星系";case "getCenter"->anchor;
            case "getFleets"->List.of();default->null;
        });
        var sector=api(SectorAPI.class,(m,a)->switch(m){
            case "getAllLocations"->List.of(system);case "getStarSystems"->List.of(system);
            default->null;
        });
        var previous=Global.getSector();
        try {
            Global.setSector(sector);
            var intel=new CoopHostBountySync.Mirror(new CoopHostBountySync.Row(
                    "bounty:target","悬赏","target","sys","missing-planet",100,3));
            assertSame(anchor,intel.getMapLocation(null));
        } finally { Global.setSector(previous); }
    }

    @Test void bountyDescriptionIncludesFleetAndLocationSectionsRatherThanOnlyMoney() {
        List<String> paragraphs=new ArrayList<>();
        var tooltip=api(TooltipMakerAPI.class,(m,a)-> {
            if(m.equals("addPara"))paragraphs.add((String)a[0]);return null;
        });
        var intel=new CoopHostBountySync.Mirror(new CoopHostBountySync.Row(
                "bounty:target","悬赏","target","sys","planet",100,3));
        intel.createSmallDescription(tooltip,500,600);
        String text=String.join("\n",paragraphs);
        assertTrue(text.contains("舰队规模"));
        assertTrue(text.contains("星系"));
        assertTrue(text.contains("线索"));
    }

    static CoopHostBountySync.Row rich() {
        return new CoopHostBountySync.Row("bounty:t","通缉目标","t","sys","planet",120000,12,
                "冰蓝星系","废弃空间站","海盗","夜航","征服者",5,4,60,
                List.of(new CoopHostBountySync.Ship("conquest","征服者","CAPITAL_SHIP",1),
                        new CoopHostBountySync.Ship("wolf","野狼","FRIGATE",4)));
    }
    @Test void richDetailsRoundTripAndRenderSpecificCountsAndNames() {
        var row=rich();assertEquals(List.of(row),CoopHostBountySync.decode(CoopHostBountySync.encode(List.of(row))));
        List<String> lines=new ArrayList<>();
        new CoopHostBountySync.Mirror(row).createSmallDescription(api(TooltipMakerAPI.class,(m,a)->{
            if(m.equals("addPara"))lines.add((String)a[0]);return null;
        }),500,600);
        String text=String.join("\n",lines);
        for(String expected:List.of("5 艘","4 艘","60","冰蓝星系","废弃空间站","征服者","野狼","× 4"))assertTrue(text.contains(expected),expected);
    }
    @Test void legacyPayloadKeepsUnknownStrengthInsteadOfInventingEmptyFleet() {
        String old="[{\"id\":\"bounty:t\",\"title\":\"旧悬赏\",\"fleet\":\"t\",\"location\":\"sys\",\"clue\":\"p\",\"credits\":10,\"days\":3}]";
        var row=CoopHostBountySync.decode(old).get(0);assertEquals(-1,row.totalShips());assertTrue(row.composition().isEmpty());
    }
    @Test void invalidCompositionCannotEnterTheMirror() {
        String body=CoopHostBountySync.encode(List.of(rich()));
        assertThrows(IllegalArgumentException.class,()->CoopHostBountySync.decode(body.replace("\"count\":4","\"count\":999")));
        assertThrows(IllegalArgumentException.class,()->CoopHostBountySync.decode(body.replace("\"hull\":\"wolf\"","\"hull\":\"conquest\"")));
    }
    @Test void detailsSurviveTheGamesOldXStreamWithoutSerializingRecords() {
        var x=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        String xml=x.toXML(new CoopHostBountySync.Mirror(rich()));
        assertFalse(xml.contains("<cached>"));assertFalse(xml.contains("CoopHostBountySync_-Row"));
        var restored=(CoopHostBountySync.Mirror)x.fromXML(xml);
        assertEquals("通缉目标（共享悬赏）",restored.getName());
        assertEquals(xml,x.toXML(restored));
        // 0.1.79 saves contain the original scalar fields and no details field.
        String legacy=xml.replaceAll("(?s)\\s*<details>.*?</details>","");
        var old=(CoopHostBountySync.Mirror)x.fromXML(legacy);
        assertEquals(restored.getName(),old.getName());
    }

    @Test void captureCountsActualShipsAndKeepsThePublishedClueLocation() throws Exception {
        var clueSystem=api(StarSystemAPI.class,(m,a)->switch(m){case "getId"->"known";case "getName"->"已知星系";default->null;});
        var actualSystem=api(StarSystemAPI.class,(m,a)->switch(m){case "getId"->"hidden";case "getName"->"追击后位置";default->null;});
        var clue=api(SectorEntityToken.class,(m,a)->switch(m){case "getId"->"station";case "getName"->"废弃空间站";case "getContainingLocation"->clueSystem;default->null;});
        var hull=api(com.fs.starfarer.api.combat.ShipHullSpecAPI.class,(m,a)->switch(m){
            case "getHullId"->"wolf";case "getHullName"->"野狼";case "getHullSize"->com.fs.starfarer.api.combat.ShipAPI.HullSize.FRIGATE;default->null;
        });
        var combat=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->switch(m){case "getHullSpec"->hull;case "getFleetPointCost"->5;case "getShipName"->"夜航";default->null;});
        var civilian=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->switch(m){case "getHullSpec"->hull;case "getFleetPointCost"->5;case "isCivilian"->true;default->null;});
        var wing=api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->m.equals("isFighterWing")?true:null);
        var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(combat,combat,civilian,wing):null);
        var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"target";case "getFleetData"->data;case "getFlagship"->combat;case "getContainingLocation"->actualSystem;default->null;});
        // Native bounty construction creates a real world event. Bypass that constructor only
        // in the fixture, then exercise production capture against its normal API.
        var unsafeField=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");unsafeField.setAccessible(true);
        var unsafe=(sun.misc.Unsafe)unsafeField.get(null);
        var bounty=(BountyFixture)unsafe.allocateInstance(BountyFixture.class);bounty.fleet=fleet;bounty.clue=clue;
        bounty.setPlayerVisibleTimestamp(1L);
        var manager=api(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class,(m,a)->m.equals("getIntel")?List.of(bounty):null);
        var sector=api(SectorAPI.class,(m,a)->m.equals("getIntelManager")?manager:null);
        var row=CoopHostBountySync.capture(sector).get(0);
        assertEquals(3,row.totalShips());assertEquals(2,row.combatShips());assertEquals(15,row.fleetPoints());
        assertEquals(3,row.composition().get(0).count());assertEquals("已知星系",row.systemName());
        assertEquals("known",row.location());assertEquals("废弃空间站",row.clueName());
    }

    static final class BountyFixture extends com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel {
        CampaignFleetAPI fleet;SectorEntityToken clue;
        @Override public boolean isHidden(){return false;}
        @Override public boolean isEnded(){return false;}
        @Override public boolean isEnding(){return false;}
        @Override public CampaignFleetAPI getFleet(){return fleet;}
        @Override public SectorEntityToken getHideoutLocation(){return clue;}
        @Override public String getName(){return "目标";}
        @Override public float getBountyCredits(){return 2000;}
    }
}
