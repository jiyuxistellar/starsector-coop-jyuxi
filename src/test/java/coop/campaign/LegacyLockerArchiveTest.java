package coop.campaign;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.util.MutableValue;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class LegacyLockerArchiveTest {
    final SettingsAPI settings=Global.getSettings();
    @BeforeEach void start(){Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    final FactoryAPI prior=Global.getFactory();
    @AfterEach void end(){Global.setFactory(prior);Global.setSettings(settings);}
    @Test void preservesOldCargoByIdentityAndNeverSealsCurrentSharedStockOnReplay(){
        var sectorSave=new HashMap<String,Object>();
        var fleet=proxy(FleetDataAPI.class,(n,a)->n.equals("getMembersListCopy")?List.of():null);
        var empty=proxy(CargoAPI.class,(n,a)->switch(n){case "isEmpty"->true;case "getCredits"->new MutableValue();case "getMothballedShips"->fleet;default->null;});
        Global.setFactory(proxy(FactoryAPI.class,(n,a)->n.equals("createCargo")?empty:null));
        var nativeStock=proxy(CargoAPI.class,(n,a)->{throw new AssertionError("Old stock must not be converted or cleared: "+n);});
        var plugin=new StoragePlugin();plugin.setCargo(nativeStock);
        var faction=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"player":null);
        var port=proxy(MarketAPI.class,(n,a)->n.equals("getId")?"market":null);
        var locker=proxy(SubmarketAPI.class,(n,a)->switch(n){case "getSpecId"->Submarkets.SUBMARKET_STORAGE;case "getFaction"->faction;
            case "getCargo"->plugin.getCargo();case "getMarket"->port;case "getPlugin"->plugin;default->null;});
        assertTrue(CoopLegacyLockerArchive.seal(sectorSave,locker,"receipt"));assertSame(empty,plugin.getCargo());
        assertTrue(CoopLegacyLockerArchive.seal(sectorSave,locker,"receipt"));
        var archived=(Map<?,?>)sectorSave.get("coop.colony.sealedLocalStock.v1");
        assertSame(nativeStock,((List<?>)archived.get("receipt")).get(1));
        var distinct=proxy(CargoAPI.class,(n,a)->null);plugin.setCargo(distinct);
        assertFalse(CoopLegacyLockerArchive.seal(sectorSave,locker,"receipt"));assertSame(distinct,plugin.getCargo());
    }

    @Test void aPaidStackWithdrawalResumesAfterTheSourceMovedWithoutUsingAnotherSeatsArchive() {
        var saved = new HashMap<String, Object>();
        String token = UUID.randomUUID().toString();
        var sourceCount = new float[]{20.5f};
        var destinationCount = new float[]{1.25f};
        var blocked = new boolean[]{true};
        var source = quantityCargo(sourceCount, new boolean[]{false});
        var destination = quantityCargo(destinationCount, blocked);
        saved.put("coop.colony.sealedLocalStock.v1", Map.of(token, List.of("colony", source, destination)));
        CoopLegacyLockerArchive.bind(saved, token, "campaign", "A");
        var fleet = proxy(CampaignFleetAPI.class, (name, args) -> "getCargo".equals(name) ? destination : null);
        var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPlayerFleet" -> fleet;
            case "getPersistentData" -> saved;
            default -> null;
        });
        var lot = new CoopLegacyLockerArchive.Lot(token, "colony", "COMMODITY", "supplies", 8.5f);
        assertEquals(lot, CoopLegacyLockerArchive.Lot.read(lot.wire()));
        var receipts = new HashMap<String, String>();
        for (var seat : List.of("H", "B", "C"))
            assertEquals("REFUSED", CoopLegacyLockerArchive.recover(sector, "campaign", seat, lot, "move", "proof", receipts));
        assertEquals("REFUSED", CoopLegacyLockerArchive.recover(sector, "different", "A", lot, "move", "proof", receipts));
        assertEquals("WAIT", CoopLegacyLockerArchive.recover(sector, "campaign", "A", lot, "move", "proof", receipts));
        assertEquals(12f, sourceCount[0]);
        assertEquals(1.25f, destinationCount[0]);
        blocked[0] = false;
        assertEquals("APPLIED", CoopLegacyLockerArchive.recover(sector, "campaign", "A", lot, "move", "proof", receipts));
        assertEquals("APPLIED", CoopLegacyLockerArchive.recover(sector, "campaign", "A", lot, "move", "proof", receipts));
        assertEquals(12f, sourceCount[0]);
        assertEquals(9.75f, destinationCount[0]);
    }

    @Test void theSameSpecialItemTypeRetainsItsExactDataAndQuantityAfterWithdrawal() {
        String token = UUID.randomUUID().toString();
        var source = new LinkedHashMap<>(Map.of("first", 3f, "second", 2f));
        var hold = new LinkedHashMap<>(Map.of("second", 1f));
        var sourceCargo = specialCargo(source);
        var holdCargo = specialCargo(hold);
        var saved = new HashMap<String, Object>();
        saved.put("coop.colony.sealedLocalStock.v1", Map.of(token, List.of("colony", sourceCargo)));
        CoopLegacyLockerArchive.bind(saved, token, "campaign", "A");
        var fleet = proxy(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? holdCargo : null);
        var sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPersistentData" -> saved;
            case "getPlayerFleet" -> fleet;
            default -> null;
        });
        var lots = CoopLegacyLockerArchive.lots(sector, "campaign", "A", "colony");
        assertEquals(2, lots.size());
        var first = lots.stream().filter(lot -> "first".equals(CoopMarketSync.specialData(lot.item()))).findFirst().orElseThrow();
        var receipts = new HashMap<String, String>();
        assertEquals("REFUSED", CoopLegacyLockerArchive.recover(sector, "campaign", "B", first, "order", "stamp", receipts));
        assertEquals("APPLIED", CoopLegacyLockerArchive.recover(sector, "campaign", "A", first, "order", "stamp", receipts));
        assertEquals("APPLIED", CoopLegacyLockerArchive.recover(sector, "campaign", "A", first, "order", "stamp", receipts));
        assertEquals(Map.of("first", 0f, "second", 2f), source);
        assertEquals(Map.of("first", 3f, "second", 1f), hold);
    }

    private static CargoAPI specialCargo(Map<String, Float> quantities) {
        return proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getStacksCopy" -> quantities.entrySet().stream().map(entry -> proxy(CargoStackAPI.class, (name, ignored) -> switch (name) {
                case "getSize" -> entry.getValue();
                case "isSpecialStack" -> true;
                case "getSpecialDataIfSpecial" -> new SpecialItemData("package", entry.getKey());
                default -> null;
            })).toList();
            case "getQuantity" -> quantities.getOrDefault(((SpecialItemData) args[1]).getData(), 0f);
            case "removeItems" -> { quantities.merge(((SpecialItemData) args[1]).getData(), -(Float) args[2], Float::sum); yield true; }
            case "addItems" -> { quantities.merge(((SpecialItemData) args[1]).getData(), (Float) args[2], Float::sum); yield null; }
            default -> null;
        });
    }

    private static CargoAPI quantityCargo(float[] quantity, boolean[] blocked) {
        return proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getQuantity" -> quantity[0];
            case "removeItems" -> { quantity[0] -= (Float) args[2]; yield true; }
            case "addItems" -> { if (!blocked[0]) quantity[0] += (Float) args[2]; yield null; }
            default -> null;
        });
    }
}
