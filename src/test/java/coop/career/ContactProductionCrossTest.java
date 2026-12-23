package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.FactionProductionAPI.ProductionItemType;
import com.fs.starfarer.api.impl.campaign.intel.misc.ProductionReportIntel.ProductionData;
import com.fs.starfarer.api.loading.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;
import static coop.compat.CoopNexCommandLedger.json;

class ContactProductionCrossTest {
    static final String[] ROOM={"H","A","B","C"};
    static final ContactProduction.Selection MIX=new ContactProduction.Selection(false,400,List.of(
            new ContactProduction.Product(ProductionItemType.WEAPON,"lightmg",3),new ContactProduction.Product(ProductionItemType.FIGHTER,"talon_wing",2)));
    static Stream<Arguments> seats(){
        return Arrays.stream(ROOM).flatMap(a->Arrays.stream(ROOM).map(b->Arguments.of(a,b)));
    }
    static ProductionData output(int weapons,int wings) {
        var w=proxy(WeaponSpecAPI.class,(n,a)->n.equals("getWeaponId")?"lightmg":null);
        var f=proxy(FighterWingSpecAPI.class,(n,a)->n.equals("getId")?"talon_wing":null);
        var ammo=proxy(CargoStackAPI.class,(n,a)->switch(n){case "isWeaponStack"->true;case "getSize"->(float)weapons;case "getWeaponSpecIfWeapon"->w;default->null;});
        var wing=proxy(CargoStackAPI.class,(n,a)->switch(n){case "isFighterWingStack"->true;case "getSize"->(float)wings;case "getFighterWingSpecIfWing"->f;default->null;});
        var out=new ProductionData();
        out.data.put("Order manifest",proxy(CargoAPI.class,(n,a)->n.equals("getStacksCopy")?List.of(ammo,wing):null));return out;
    }
    @Test void authorityRejectsUnmatchedTotalAndUnknownScripts() {
        assertEquals(MIX,ContactProduction.Selection.parse(MIX.wire()));
        assertNull(ContactProduction.Selection.parse("{wrong"));
        assertNull(CareerMissionAdapters.replacement("cpc","external.OtherSupplier"));
        assertEquals(CoopProductionContract.class.getName(),CareerMissionAdapters.replacement("cpc","com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract"));
        assertEquals("coop.career.CoopRemnantProductionContract",CareerMissionAdapters.replacement("nex_cpcRem",ContactProduction.NEX));
        assertThrows(IllegalArgumentException.class,()->ContactProduction.contents(UUID.randomUUID().toString(),"B","place",output(2,2),MIX));
    }
    @ParameterizedTest @MethodSource("seats")
    void partialNativeBasketSurvivesReceiverReconnect(String actor,String receiver) {
        Map<String,Object> save=new HashMap<>();var tx=new CareerTransfers(save,"H");var shop=new CareerOrders(save,tx);
        var order=shop.open("place",ContactProduction.BATCH,"cpc","原生生产",1,400,actor,Map.of(receiver,1),1L);
        var effects=ContactProduction.contents(order.id(),receiver,"place",output(3,2),MIX);var boxed=json(Map.of("lines",effects.stream().map(CareerTransfers.Effect::wire).toList()));
        boolean[] landed={false};
        var yard=new CareerOrders.Yard(){public CareerOrders.Manifest produce(CareerOrders.Order o){return new CareerOrders.Manifest("",boxed);}
            public boolean ready(long t){return landed[0];}};
        for(var player:ROOM)assertTrue(shop.pledge(shop.get(order.id()),player,100));
        shop.advance(10,yard);
        for(var player:ROOM)for(var debit:tx.pending(player))tx.acknowledge(player,debit.id(),"APPLIED");
        shop.advance(11,yard);shop.advance(12,yard);assertEquals("生产中",shop.get(order.id()).state());
        landed[0]=true;shop.advance(13,yard);
        for(var player:ROOM)if(!player.equals(receiver))shop.collect(shop.get(order.id()),player);
        assertTrue(shop.get(order.id()).claims().isEmpty());
        shop.collect(shop.get(order.id()),receiver);shop.advance(14,yard);
        assertEquals(3,tx.pending(receiver).size());
        var first=effects.get(0);assertEquals("WEAPON",first.kind());assertEquals(3,first.quantity());
        tx.acknowledge(receiver,first.id(),"APPLIED");shop=new CareerOrders(save,tx);shop.advance(15,yard);
        assertEquals(2,tx.pending(receiver).size());assertEquals("FIGHTER",effects.get(1).kind());assertEquals(2,effects.get(1).quantity());
        for(var line:effects)tx.acknowledge(receiver,line.id(),"APPLIED");
        shop.advance(16,yard); assertEquals("已交付",shop.get(order.id()).state());
        for(var player:ROOM)assertTrue(tx.pending(player).isEmpty());
    }
}
