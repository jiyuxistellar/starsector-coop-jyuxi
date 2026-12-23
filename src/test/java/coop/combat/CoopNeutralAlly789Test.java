package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.combat.listeners.CombatListenerManagerAPI;
import coop.testing.ApiProxies;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopNeutralAlly789Test {
    @ParameterizedTest
    @ValueSource(strings={"native","station","stationMirror","missingBase","badAttachment","slotAlias","localChild","badModuleOwner","offsideRoot","noStationIndex","hulk","roster","snapshot","conflictingSnapshot","foreignSnapshot","snapshotAlias","sameId","alias","mirrorRoster","conflict","local","peer","unknown","wrongSide","actual","lost","missing","retired","enemy","late"})
    void d3NoInputCannotTreatEveryFriendlyAsAPlayerOrEveryAllyAsAnNpc(String path){
        var old=Global.getSector();var oldSettings=Global.getSettings();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            boolean station=List.of("station","stationMirror","missingBase","badAttachment","slotAlias","localChild","badModuleOwner","offsideRoot","noStationIndex","hulk").contains(path);
            var data=new HashMap<String,Object>();
            if(path.equals("stationMirror")||path.equals("peer")||path.equals("mirrorRoster"))data.put(coop.fleet.CoopMirrorTags.PLAYER_MIRROR_TAG,true);
            var members=new ArrayList<FleetMemberAPI>();
            var alias=api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"n0":null);
            var foreign=api(FleetDataAPI.class,(m,a)->m.equals("getSnapshot")?
                    switch(path){case "snapshot","snapshotAlias"->new ArrayList<>(members);case "conflictingSnapshot","foreignSnapshot"->new ArrayList<>(List.of(alias));default->null;}:
                    m.equals("getMembersListCopy")?
                    switch(path){case "roster","mirrorRoster","alias","conflict","conflictingSnapshot"->members;case "sameId"->List.of(alias);default->List.of();}:null);
            var home=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?((path.equals("alias")||path.equals("snapshotAlias"))?List.of(alias):List.of()):null);
            var npc=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getMemoryWithoutUpdate"->ApiProxies.memory(data);
                case "getId"->"civilian";case "getFleetData"->foreign;default->null;});
            var battle=new BattleAPI[1];
            var local=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getBattle"->battle[0];case "getId"->"local";case "getFleetData"->home;case "isPlayerFleet"->true;default->null;});
            battle[0]=api(BattleAPI.class,(m,a)->switch(m){
                case "getSourceFleet"->station?(a[0]==members.get(0)?(path.equals("noStationIndex")?null:path.equals("offsideRoot")?local:npc):(path.equals("badModuleOwner")?local:null)):List.of("unknown","roster","snapshot","conflictingSnapshot","foreignSnapshot","snapshotAlias","sameId","alias","mirrorRoster").contains(path)?null:List.of("local","conflict").contains(path)?local:npc;
                case "getPlayerSideSnapshot"->path.equals("wrongSide")?List.of(local):List.of(local,npc);
                default->null;});
            Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?local:null));
            var ui=api(CombatUIAPI.class,(m,a)->m.equals("isShowingDeploymentDialog")?true:null);
            var ships=new ArrayList<ShipAPI>();
            var fm=api(CombatFleetManagerAPI.class,(m,a)->switch(m){
                case "getDeployedCopy"->members;
                case "getRetreatedCopy"->path.equals("retired")?members:List.of();
                case "getDestroyedCopy"->path.equals("lost")?members:List.of();
                case "getDisabledCopy"->List.of();
                case "getShipFor"->ships.get(members.indexOf(a[0]));
                default->null;});
            var engine=api(CombatEngineAPI.class,(m,a)->switch(m){
                case "getCombatUI"->ui;case "getFleetManager"->fm;
                case "getListenerManager"->api(CombatListenerManagerAPI.class,(k,b)->null);
                case "getShips"->ships;case "getCustomData"->new HashMap<>();
                case "getTotalElapsedTime"->path.equals("late")?.002f:0f;
                default->null;});
            var entry=new CoopCombatDeploymentEntry(engine,()->true,x->path.equals("localChild") && x==members.get(8),x->false,true,new ArrayList<>());
            for(int i=0;i<16;i++){
                String id="n"+i;
                boolean root=station && i==0,child=station && i>0;
                String mount=path.equals("slotAlias")?"same":id;
                var slot=api(com.fs.starfarer.api.loading.WeaponSlotAPI.class,(m,a)->m.equals("getId")?mount:null);
                var member=api(FleetMemberAPI.class,(m,a)->switch(m){
                    case "getId"->id;case "isStation"->root;case "isAlly"->true;default->null;});
                members.add(member);
                ships.add(api(ShipAPI.class,(m,a)->switch(m){
                    case "getFleetMember"->member;case "getFleetMemberId"->id;
                    case "isStation"->root;case "isStationModule"->child;
                    case "isHulk"->child && path.equals("hulk");
                    case "getParentStation"->child&&!path.equals("missingBase")?ships.get(0):null;
                    case "getStationSlot"->child?slot:null;
                    case "getChildModulesCopy"->root?ships.subList(path.equals("badAttachment")?2:1,ships.size()):List.of();
                    case "getOwner","getOriginalOwner"->path.equals("enemy")?1:0;
                    case "isAlly"->!path.equals("actual");default->null;}));
            }
            if(path.equals("missing"))members.remove(0);
            assertEquals(List.of("native","station","roster","snapshot").contains(path),entry.pristineDeployment(engine));
        } finally {Global.setSector(old);Global.setSettings(oldSettings);}
    }
}
