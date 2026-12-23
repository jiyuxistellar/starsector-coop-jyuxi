package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.util.MutableValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerDeficitReceiptsTest {
    private static final List<String> SEATS=List.of("H","A","B","C");

    @TestFactory Stream<DynamicTest> wreckLootCanBeClaimedOneStackAtATimeAfterReload() {
        return SEATS.stream().flatMap(owner -> SEATS.stream().map(reader -> DynamicTest.dynamicTest(owner+" -> "+reader, () -> {
            var save=new HashMap<String,Object>();
            var balances=new HashMap<String,Float>();
            var cargo=proxy(CargoAPI.class,(name,args)->switch(name) {
                case "getCommodityQuantity" -> balances.getOrDefault((String)args[0],0f);
                case "addCommodity" -> {balances.merge((String)args[0],((Number)args[1]).floatValue(),Float::sum);yield null;}
                default -> null;
            });
            var data=proxy(FleetDataAPI.class,(name,args)->null);
            var fleet=proxy(CampaignFleetAPI.class,(name,args)->switch(name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                default -> null;
            });
            var sector=proxy(SectorAPI.class,(name,args)->switch(name) {
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> fleet;
                default -> null;
            });
            var drop=proxy(CargoAPI.class,(name,args)->switch (name) {
                case "getCredits" -> new MutableValue();
                case "getStacksCopy" -> List.of(stack("supplies",5),stack("metals",3));
                default -> null;
            });
            var attempt=new SharedWreckSalvage.Attempt("wreck",UUID.randomUUID().toString(),"salPerform");
            assertTrue(WreckLootReceipts.capture(sector,owner,attempt,drop));
            var transfers=new CareerTransfers(save,owner);
            var initial=WreckLootReceipts.cards(sector,transfers,owner);
            assertEquals(2,initial.size());
            assertEquals("打捞物资已入舱",WreckLootReceipts.claim(sector,transfers,owner,initial.get(0),"CLAIM"));
            var reopened=new CareerTransfers(save,owner);
            var cards=WreckLootReceipts.cards(sector,reopened,reader);
            if (!reader.equals(owner)) {
                assertTrue(cards.isEmpty());
                WreckLootReceipts.claim(sector,reopened,reader,initial.get(1),"CLAIM");
                assertEquals(Map.of("supplies",5f),balances);
            } else {
                assertEquals(List.of(initial.get(1)),cards);
                assertEquals("打捞物资已入舱",WreckLootReceipts.claim(sector,reopened,owner,cards.get(0),"CLAIM"));
                WreckLootReceipts.claim(sector,reopened,owner,initial.get(0),"CLAIM");
                assertEquals(Map.of("supplies",5f,"metals",3f),balances);
            }
        })));
    }

    @TestFactory Stream<DynamicTest> recheckRestoresOnlyTheOriginalEffectAndKeepsAppliedStacksClosed() {
        return SEATS.stream().map(owner->DynamicTest.dynamicTest(owner,()->{
            var save=new HashMap<String,Object>();
            var original=new CareerTransfers.Effect("nex-fire.self.fuel",owner,"COMMODITY","fuel","",-5);
            var alreadyApplied=new CareerTransfers.Effect("nex-fire.self.refund",owner,"COMMODITY","fuel","",5);
            var book=new CareerTransfers(save,"H");
            book.queue(original);
            book.queue(alreadyApplied);
            book.acknowledge(owner,original.id(),"REFUSED");
            book.acknowledge(owner,alreadyApplied.id(),"APPLIED");
            var reopened=new CareerTransfers(save,"H");
            assertFalse(reopened.recheck(alreadyApplied));
            assertFalse(reopened.recheck(new CareerTransfers.Effect(original.id(),owner,"COMMODITY","fuel","",-6)));
            assertTrue(reopened.recheck(original));
            assertEquals(List.of(original),reopened.pending(owner));
            for (String other:SEATS) if (!owner.equals(other)) assertTrue(reopened.pending(other).isEmpty());
            reopened.acknowledge(owner,original.id(),"APPLIED");
            assertFalse(reopened.recheck(original));
            assertTrue(reopened.pending(owner).isEmpty());
        }));
    }

    @Test void largeRoundsAndLongProductionSavesStillAdmitNewExactReceipts() {
        var save=new HashMap<String,Object>();
        var transfers=new CareerTransfers(save,"H");
        var orders=new CareerOrders(save,transfers);
        var oldOrders=CareerBoard.table(save,"orders");
        for (int n=0;n<8192;n++) oldOrders.put("archived-"+n,"{}");
        orders.open("market","WEAPON","weapon","Weapon",1,100,"A",1);
        assertEquals(8193,oldOrders.size());
        var members=new java.util.LinkedHashSet<String>();
        for (int n=0;n<513;n++) members.add("native-member-"+n);
        CoopEncounterRounds.seal(save,"round","","B","B",java.util.Set.of("A","B","C"),List.of("target"));
        var proof=CoopEncounterRounds.confirmCasualties(save,"round","B","target",10,members);
        assertNotNull(proof);
        assertEquals(members,proof.memberIds());
        assertNull(CoopEncounterRounds.confirmCasualties(save,"round","C","target",10,members));
    }

    private static CargoStackAPI stack(String id, float size) {
        return proxy(CargoStackAPI.class,(name,args)->switch(name) {
            case "getType" -> CargoAPI.CargoItemType.RESOURCES;
            case "getSize" -> size;
            case "getData" -> id;
            default -> null;
        });
    }
}
