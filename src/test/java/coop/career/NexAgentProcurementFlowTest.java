package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FactionProductionAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.ListMap;
import exerelin.campaign.CovertOpsManager.CovertActionResult;
import exerelin.utilities.NexConfig;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicReference;

import static coop.career.NexAgentCovertActionsTest.resolve;
import static coop.career.NexAgentCovertActionsTest.start;
import static coop.career.NexAgentLifecycleTest.*;
import static coop.career.NexSpecialForcesCompositionTest.ship;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexAgentProcurementFlowTest {
    @Test void stockShipAndMixedEquipmentShipmentsWaitForTheirOriginalOwnerAndNeverDeliverTwice() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var shop=f.world.port("shipyard",Factions.HEGEMONY,true);
            try (var catalog=new Catalog(f,shop)) {
                f.assign("A",shop);
                f.assign("B",shop);
                var a=hire(f,"A");
                var b=hire(f,"B");
                assertEquals("已打开个人采购目录",f.roster.execute("A",card(f,"A","SHIP_CATALOG"),"SHIP_CATALOG"));
                int aPrice=start(f,"A",label -> label.equals("Offline frigate"));
                assertEquals(15_600,aPrice);
                var ship=assertInstanceOf(NexAgentProcurement.Ship.class,a.active());
                assertSame(shop,ship.getDestination());

                assertEquals("已打开个人采购目录",f.roster.execute("B",card(f,"B","EQUIP_CATALOG"),"EQUIP_CATALOG"));
                add(f,"B","Laser");
                add(f,"B","Laser");
                add(f,"B","Wing");
                int bPrice=start(f,"B",label -> label.startsWith("结算 2 种、共 3 件"));
                assertEquals(8_400,bPrice);
                var goods=assertInstanceOf(NexAgentProcurement.Equipment.class,b.active());
                assertSame(shop,goods.getDestination());
                var obsolete=card(f,"B","CANCEL");
                assertEquals(CovertActionResult.SUCCESS,resolve(ship,true));
                assertEquals(CovertActionResult.SUCCESS,goods.execute());
                f.roster.advance();
                assertTrue(f.roster.cards("A").stream().anyMatch(c -> "运输或等待本人签收".equals(c.state())));
                assertTrue(f.roster.cards("B").stream().anyMatch(c -> "运输或等待本人签收".equals(c.state())));
                assertEquals("订单已变化",f.roster.execute("B",obsolete,"CANCEL"));
                assertTrue(f.world.book.pending("A").isEmpty());
                assertTrue(f.world.book.pending("B").isEmpty());
                f.disconnect("A");
                f.reload();
                ship.advanceImpl(2);
                goods.advanceImpl(8);
                assertTrue(ship.ready());
                assertTrue(goods.ready());
                f.roster.advance();
                var aShip=pending(f,"A","agent.delivery.");
                var bGoods=List.copyOf(f.world.book.pending("B"));
                assertEquals("SHIP",aShip.kind());
                assertEquals(2,bGoods.size());
                assertEquals("REFUSED",f.apply("B",aShip));
                f.world.book.acknowledge("B",aShip.id(),"APPLIED");
                assertEquals("PENDING",f.world.book.status(aShip.id()));
                assertTrue(f.owners.get("A").ships.isEmpty());
                f.acknowledge("B",bGoods.get(0));
                f.reload();
                f.roster.advance();
                assertEquals(1,f.world.book.pending("B").size());
                f.acknowledge("B",bGoods.get(1));
                for (var line:bGoods) assertEquals("APPLIED",f.apply("B",line));
                f.present("A");
                f.acknowledge("A",aShip);
                assertEquals("APPLIED",f.apply("A",aShip));
                f.reload();
                f.roster.advance();
                assertEquals(1,f.owners.get("A").ships.size());
                assertEquals(aShip.item(),f.owners.get("A").ships.get(0).getId());
                assertEquals("Purchased hull",f.owners.get("A").ships.get(0).getShipName());
                assertEquals(Map.of("laser",2),f.owners.get("B").weapons);
                assertEquals(Map.of("wing",1),f.owners.get("B").fighters);
                assertTrue(f.owners.get("B").ships.isEmpty());
                assertTrue(f.owners.get("A").weapons.isEmpty());
                assertEquals(92_000-aPrice,f.credits("A"));
                assertEquals(92_000-bPrice,f.credits("B"));
                assertTrue(f.world.book.pending("A").isEmpty());
                assertTrue(f.world.book.pending("B").isEmpty());
            }
        }
    }

    @Test void equipmentDoesNotStartShippingWhenTheOriginalSellerChangesBeforeTheNativeResult() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var shop=f.world.port("shipyard",Factions.HEGEMONY,true);
            try (var catalog=new Catalog(f,shop)) {
                f.assign("A",shop);
                var a=hire(f,"A");
                assertEquals("已打开个人采购目录",f.roster.execute("A",card(f,"A","EQUIP_CATALOG"),"EQUIP_CATALOG"));
                add(f,"A","Laser");
                int fee=start(f,"A",label -> label.startsWith("结算 1 种、共 1 件"));
                var goods=assertInstanceOf(NexAgentProcurement.Equipment.class,a.active());
                f.world.marketOwners.put(shop,Factions.DIKTAT);
                assertEquals(CovertActionResult.FAILURE,goods.execute());
                f.reload();
                f.roster.advance();
                var refund=pending(f,"A","agent.refund.");
                assertEquals(fee,refund.quantity());
                f.acknowledge("A",refund);
                f.roster.advance();
                assertFalse(goods.ready());
                assertEquals(92_000,f.credits("A"));
                assertTrue(f.world.book.pending("B").isEmpty());
                assertTrue(f.owners.get("A").weapons.isEmpty());
            }
        }
    }

    private static void add(NexAgentOfflineFixture f,String actor,String item) {
        var staff=f.roster.cards(actor).stream().filter(c -> c.id().startsWith(NexAgentOrders.PREFIX+"staff.")).findFirst().orElseThrow();
        var choice=staff.choices().stream().filter(ch -> ch.label().startsWith("加入 "+item+"（")).findFirst().orElseThrow();
        assertEquals("已更新本人采购清单",f.roster.execute(actor,staff,choice.id()));
    }

    private static final class Catalog implements AutoCloseable {
        private final SettingsAPI settings=Global.getSettings();
        private final FactoryAPI factory=Global.getFactory();
        private final boolean allShips=NexConfig.agentStealAllShips;
        Catalog(NexAgentOfflineFixture f,MarketAPI shop) {
            NexConfig.agentStealAllShips=true;
            var original=shop.getFaction();
            var specSample=ship("sample","Sample",false,null);
            f.world.factions.put(original.getId(),overlay(FactionAPI.class,original,Map.of(
                    "getKnownShips",unused -> Set.of("frigate"),
                    "getKnownWeapons",unused -> Set.of("laser"),
                    "getKnownFighters",unused -> Set.of("wing"),
                    "pickRandomShipName",unused -> "Purchased hull",
                    "getProduction",unused -> production())));
            var laser=proxy(WeaponSpecAPI.class,(key,args) -> switch (key) {
                case "getWeaponName" -> "Laser";
                case "getWeaponId" -> "laser";
                default -> null;
            });
            var wing=proxy(FighterWingSpecAPI.class,(key,args) -> switch (key) {
                case "getWingName" -> "Wing";
                case "getId" -> "wing";
                default -> null;
            });
            var variants=new ListMap<String>();
            variants.add("frigate","frigate_refit");
            Global.setSettings(overlay(SettingsAPI.class,settings,Map.of(
                    "getHullSpec",args -> specSample.getHullSpec(),
                    "getHullIdToVariantListMap",args -> variants,
                    "createEmptyVariant",args -> specSample.getVariant(),
                    "getWeaponSpec",args -> "laser".equals(args[0]) ? laser : null,
                    "getFighterWingSpec",args -> "wing".equals(args[0]) ? wing : null)));
            Global.setFactory(overlay(FactoryAPI.class,factory,Map.of(
                    "createFleetMember",args -> ship(UUID.randomUUID().toString(),"Stock hull",false,null),
                    "createEmptyFleet",args -> new NexSpecialForcesCompositionTest.Inventory(shop.getPrimaryEntity()).fleet,
                    "createCargo",args -> new NexSpecialForcesCompositionTest.Inventory(shop.getPrimaryEntity()).fleet.getCargo())));
        }

        @Override public void close() {
            Global.setFactory(factory);
            Global.setSettings(settings);
            NexConfig.agentStealAllShips=allShips;
        }
    }

    private static FactionProductionAPI production() {
        var line=new LinkedHashMap<String,Integer>();
        var priceFactor=new AtomicReference<>(1f);
        return proxy(FactionProductionAPI.class,(key,args) -> switch (key) {
            case "clone" -> production();
            case "clear" -> { line.clear();yield null; }
            case "setCostMult" -> { priceFactor.set((float)args[0]);yield null; }
            case "addItem" -> { line.put((String)args[1],(int)args[2]);yield true; }
            case "getCount" -> line.getOrDefault(args[1],0);
            case "getTotalCurrentCost" -> Math.round(priceFactor.get()*line.entrySet().stream()
                    .mapToInt(entry -> ("wing".equals(entry.getKey()) ? 3000 : 2000)*entry.getValue()).sum());
            default -> null;
        });
    }

    static <T> T overlay(Class<T> type,T base,Map<String,Function<Object[],Object>> features) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args) -> {
            var feature=features.get(method.getName());
            if (feature!=null) return feature.apply(args);
            try { return method.invoke(base,args); }
            catch (InvocationTargetException error) { throw error.getCause(); }
        }));
    }
}
