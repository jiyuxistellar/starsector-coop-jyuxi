package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.Script;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import coop.config.CoopNexWorldgenData;
import coop.net.CoopConnectionRole;
import coop.testing.NexWorldgen300;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopNexOpeningGrantsTest {
    @Test void theCreationScriptReadsTheRealFleetAfterTheCharacterIsInstalled() {
        var original=Global.getSector();
        try {
            var scripts=new ArrayList<Script>();
            var creation=proxy(CharacterCreationData.class,(method,args)->switch (method) {
                case "getScripts" -> scripts;
                case "addScript" -> {scripts.add((Script)args[0]);yield null;}
                default -> null;
            });
            Global.setSector(null);
            CoopNexOpeningGrants.addStartingScript(creation,CoopConnectionRole.GUEST);
            CoopNexOpeningGrants.addStartingScript(creation,CoopConnectionRole.GUEST);
            assertEquals(1,scripts.size());
            var player=new Fleet();
            Global.setSector(player.sector);
            player.ships.add(ship("starter","kite","kite_Standard",false));
            scripts.get(0).run();
            player.nativeSkip();
            CoopNexOpeningGrants.settle(player.sector,profile());
            assertEquals(1,player.ships.size());
            assertEquals(0f,player.count(Items.JANUS));
        } finally {Global.setSector(original);}
    }

    @Test void hostAndThreeGuestsRetainOnlyTheirNativeStartingAssetsAndSettleOnce() {
        var rooms=List.of(new Fleet(),new Fleet(),new Fleet(),new Fleet());
        for (int seat=0;seat<rooms.size();seat++) {
            var player=rooms.get(seat);
            var original=ship("starter","kite","kite_Standard",false);
            player.ships.add(original);
            player.flagship=original;
            if (seat==1) player.stock.put(Items.PLANETKILLER,1f);
            var personalExecutor=ship("personal","executor","executor_Hull",false);
            if (seat==2) player.ships.add(personalExecutor);
            CoopNexOpeningGrants.mark(player.sector,seat==0?CoopConnectionRole.HOST:CoopConnectionRole.GUEST);
            player.nativeSkip();
            CoopNexOpeningGrants.settle(player.sector,profile());
            assertEquals(seat==0?1f:0f,player.count(Items.JANUS));
            assertEquals(seat==0?2f:seat==1?1f:0f,player.count(Items.PLANETKILLER));
            assertEquals(seat==0?1f:0f,player.count("gigacannon"));
            assertEquals(seat==0?3f:0f,player.count("kineticblaster"));
            assertEquals(seat==0?4:seat==2?2:1,player.ships.size());
            assertTrue(player.ships.contains(original));
            assertEquals(seat==2,player.ships.contains(personalExecutor));
            assertEquals(seat==0,player.world.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES));
            assertEquals(seat==0,player.world.getBoolean(GateEntityPlugin.GATES_ACTIVE));
            player.stock.merge(Items.JANUS,1f,Float::sum);
            CoopNexOpeningGrants.settle(player.sector,profile());
            assertEquals(seat==0?2f:1f,player.count(Items.JANUS));
        }
    }

    @Test void existingSavesAndUnrelatedNativeShipVariantsKeepTheirAssets() {
        var player=new Fleet();
        player.ships.add(ship("legacy","executor","executor_Elite",false));
        player.nativeSkip();
        CoopNexOpeningGrants.settle(player.sector,profile());
        assertEquals(2f,player.count(Items.JANUS));
        assertEquals(4,player.ships.size());
        var unrelated=new Fleet();
        unrelated.ships.add(ship("starter","kite","kite_Standard",false));
        CoopNexOpeningGrants.mark(unrelated.sector,CoopConnectionRole.GUEST);
        var independentVariant=ship("independentPurchase","executor","executor_Elite",false);
        unrelated.ships.add(independentVariant);
        unrelated.ships.add(ship("unknownRemnantSource","nex_silverlight","nex_silverlight_Ascendant",false));
        unrelated.stock.put(Items.PLANETKILLER,3f);
        CoopNexOpeningGrants.settle(unrelated.sector,profile());
        assertTrue(unrelated.ships.contains(independentVariant));
        assertEquals(3,unrelated.ships.size());
        assertEquals(3f,unrelated.count(Items.PLANETKILLER));
    }

    @Test void aPartialNativeCargoRemovalIsRestoredAndCanBeRetried() {
        var player=new Fleet();
        player.ships.add(ship("starter","kite","kite_Standard",false));
        CoopNexOpeningGrants.mark(player.sector,CoopConnectionRole.GUEST);
        player.nativeSkip();
        player.reject=Items.PLANETKILLER;
        assertThrows(IllegalStateException.class,()->CoopNexOpeningGrants.settle(player.sector,profile()));
        assertEquals(2f,player.count(Items.JANUS));
        assertEquals(2f,player.count(Items.PLANETKILLER));
        assertEquals(4,player.ships.size());
        player.reject=null;
        CoopNexOpeningGrants.settle(player.sector,profile());
        assertEquals(0f,player.count(Items.JANUS));
        assertEquals(0f,player.count(Items.PLANETKILLER));
        assertEquals(1,player.ships.size());
    }

    @Test void seededFragmentsRewardsHaveOneRoomGrantAndKeepEachSeatsOriginalOmegaWeapons() {
        var rooms=List.of(new Fleet(),new Fleet(),new Fleet(),new Fleet());
        var profile=new CoopNexWorldgenData(NexWorldgen300.fields(),Map.of("nex_remnant",Map.of("nex_fragments",1L)),true);
        for (int seat=0;seat<rooms.size();seat++) {
            var player=rooms.get(seat);
            player.ships.add(ship("starter","kite","kite_Standard",false));
            player.stock.put("omega-small",(float)seat);
            player.stock.put("omega-personal",2f);
            CoopNexOpeningGrants.mark(player.sector,seat==0?CoopConnectionRole.HOST:CoopConnectionRole.GUEST);
            player.stock.merge("omega-small",seat==2?4f:3f,Float::sum);
            player.stock.put("omega-medium",1f);
            if (seat!=3) player.world.set("$nex_remFragments_missionCompleted",true);
            var exactNativeDrops=Map.of("omega-small",3f,"omega-medium",1f);
            CoopNexOpeningGrants.settle(player.sector,profile,()->exactNativeDrops);
            assertEquals(seat==1?1f:seat==2?6f:seat+3f,player.count("omega-small"));
            assertEquals(seat==0 || seat==3?1f:0f,player.count("omega-medium"));
            assertEquals(2f,player.count("omega-personal"));
            var small=player.count("omega-small");
            CoopNexOpeningGrants.settle(player.sector,profile,()->{throw new AssertionError("opening rewards reopened");});
            assertEquals(small,player.count("omega-small"));
        }
    }

    private static CoopNexWorldgenData profile() {
        var fields=NexWorldgen300.fields();
        fields.put("skipStory",1L);
        return new CoopNexWorldgenData(fields,Map.of(
                "galatiaAcademy",Map.of("atTheGates",1L,"abyssalSpaceOddity",1L),
                "sindrianDiktat",Map.of("usurpers",1L),
                "nex_remnant",Map.of("nex_salvation",1L),
                "misc",Map.of("scytheOfOrion",1L)),true);
    }

    private static FleetMemberAPI ship(String id,String hull,String variant,boolean unique) {
        var spec=proxy(ShipHullSpecAPI.class,(method,args)->method.equals("getHullId")?hull:null);
        var loadout=proxy(ShipVariantAPI.class,(method,args)->switch (method) {
            case "getHullVariantId" -> variant;
            case "hasTag" -> unique && Tags.SHIP_UNIQUE_SIGNATURE.equals(args[0]);
            default -> null;
        });
        return proxy(FleetMemberAPI.class,(method,args)->switch (method) {
            case "getId" -> id;
            case "getHullSpec" -> spec;
            case "getVariant" -> loadout;
            default -> null;
        });
    }

    private static final class Fleet {
        final Map<String,Object> save=new HashMap<>();
        final Map<String,Float> stock=new HashMap<>();
        final List<FleetMemberAPI> ships=new ArrayList<>();
        final com.fs.starfarer.api.campaign.rules.MemoryAPI world=memory(new HashMap<>());
        FleetMemberAPI flagship;
        String reject;
        final CargoAPI cargo=proxy(CargoAPI.class,(m,p)->switch(m) {
            case "getQuantity" -> count(id(p[1]));
            case "getStacksCopy" -> stock.entrySet().stream().filter(row->row.getKey().startsWith("omega-") && row.getValue()>0)
                    .map(row->omegaStack(row.getKey(),row.getValue())).toList();
            case "removeItems" -> {
                String id=id(p[1]);
                stock.put(id,count(id)-(float)p[2]);
                yield !id.equals(reject);
            }
            case "addItems" -> {stock.merge(id(p[1]),(float)p[2],Float::sum);yield null;}
            default -> null;
        });
        final FleetDataAPI data=proxy(FleetDataAPI.class,(m,p)->switch(m) {
            case "getMembersListCopy" -> List.copyOf(ships);
            case "addFleetMember" -> {ships.add((FleetMemberAPI)p[0]);yield null;}
            case "removeFleetMember" -> {ships.remove(p[0]);yield null;}
            case "setFlagship" -> {flagship=(FleetMemberAPI)p[0];yield null;}
            case "ensureHasFlagship" -> {if (!ships.contains(flagship)) flagship=ships.get(0);yield null;}
            default -> null;
        });
        final CampaignFleetAPI fleet=proxy(CampaignFleetAPI.class,(m,p)->switch(m) {
            case "getId" -> "local-fleet";
            case "getCargo" -> cargo;
            case "getFleetData" -> data;
            case "getFlagship" -> flagship;
            default -> null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(m,p)->switch(m) {
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> world;
            case "getPlayerFleet" -> fleet;
            default -> null;
        });
        float count(String id) {return stock.getOrDefault(id,0f);}
        static String id(Object data) {return data instanceof SpecialItemData special?special.getId():(String)data;}
        private static CargoStackAPI omegaStack(String id,float count) {
            var spec=proxy(WeaponSpecAPI.class,(key,args)->switch(key) {
                case "getWeaponId" -> id;
                case "hasTag" -> Tags.OMEGA.equals(args[0]);
                default -> null;
            });
            return proxy(CargoStackAPI.class,(key,args)->switch(key) {
                case "isWeaponStack" -> true;
                case "getSize" -> count;
                case "getWeaponSpecIfWeapon" -> spec;
                default -> null;
            });
        }
        void nativeSkip() {
            stock.merge(Items.PLANETKILLER,2f,Float::sum);
            stock.merge(Items.JANUS,2f,Float::sum);
            stock.put("gigacannon",1f);stock.put("kineticblaster",3f);
            ships.add(ship("usurpers","executor","executor_Hull",false));
            ships.add(ship("oddity","onslaught_mk1","onslaught_mk1_Ancient",true));
            ships.add(ship("salvation","nex_silverlight","nex_silverlight_Ascendant",true));
        }
    }
}
