package coop.career;

import coop.career.fixtures.CareerEngineFixture;
import coop.compat.CoopNexCommandLedger;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class NexDeficitRegressionTest {
    @Test void theLastOrbitalChoiceSurvivesTheUnitCardPageBoundary() {
        var options=IntStream.range(0,70).mapToObj(i->new CareerBoard.Choice("ORBITAL."+i,"Support "+i)).toList();
        var pages=NexGroundDeployment.unitPages("unit","Unit","","B","industry","DEPLOYED","revision",options);
        assertEquals(List.of(32,32,6),pages.stream().map(page->page.choices().size()).toList());
        assertEquals(options,pages.stream().flatMap(page->page.choices().stream()).toList());
        assertTrue(pages.get(2).id().endsWith(".page.2"));
        assertTrue(pages.stream().allMatch(page->page.owner().equals("B")));
    }

    @Test void aNewGroundBattleStillDistributesSpoilsAfter4096EarlierSettlements() {
        var save=new HashMap<String,Object>();
        var rows=CareerBoard.table(save,"nexGroundLoot");
        for (int n=0;n<4096;n++) rows.put("old-"+n,"{}");
        var book=new CareerTransfers(save,"H");
        var mechanisms=new NexGroundLoot(save,book);
        var seats=List.of("H","A","B","C");
        mechanisms.settle("new","market",seats.stream().map(owner->new NexGroundLoot.Contribution(owner+"-unit",owner,1)).toList(),
                List.of(new NexGroundLoot.Spoil("supplies",12)));
        assertEquals(4097,rows.size());
        for (String owner:seats) {
            var deliver=book.pending(owner);
            assertEquals(1,deliver.size());
            assertEquals(3,deliver.get(0).quantity());
        }
    }

    @Test void interruptedOmegaOrdersKeepTheExactRemainingItemAndCanBeResumedAcrossSave() {
        for (String buyer:List.of("A","B","C")) {
            var save=new HashMap<String,Object>();
            var sector=CareerEngineFixture.sector(save,new ArrayList<>());
            var book=new CareerTransfers(save,"H");
            String id=UUID.randomUUID().toString();
            String prefix=id+".omega.";
            var fee=new CareerTransfers.Effect(prefix+"cost",buyer,"OMEGA_CREDITS","","",-100);
            var first=new CareerTransfers.Effect(prefix+"omega_a",buyer,"WEAPON","omega_a","",1);
            var second=new CareerTransfers.Effect(prefix+"omega_b",buyer,"WEAPON","omega_b","",2);
            var history=CareerBoard.table(save,"nexOmegaOrders");
            history.put(id,CoopNexCommandLedger.json(Map.of("actor",buyer,"state","REVIEW","cost",100,
                    "goods",Map.of("omega_a",1,"omega_b",2))));
            List.of(fee,first,second).forEach(book::queue);
            book.acknowledge(buyer,fee.id(),"APPLIED");
            book.acknowledge(buyer,first.id(),"APPLIED");
            book.acknowledge(buyer,second.id(),"REFUSED");
            var offers=new NexPrivateOffers(sector,"H",book,(a,b)->false,(actor,mission,hub)->fail("must not accept again"));
            var receipt=offers.cards(buyer).get(0);
            assertEquals(List.of("RECHECK"),receipt.choices().stream().map(CareerBoard.Choice::id).toList());
            for (String other:List.of("H","A","B","C")) if (!buyer.equals(other)) {
                offers.execute(other,receipt,"RECHECK");
                assertTrue(book.pending(other).isEmpty());
            }
            offers.execute(buyer,receipt,"RECHECK");
            assertEquals(List.of(second),book.pending(buyer));
            var restored=new NexPrivateOffers(sector,"H",new CareerTransfers(save,"H"),(a,b)->false,(actor,mission,hub)->fail("must not accept again"));
            restored.advance();
            book.acknowledge(buyer,second.id(),"APPLIED");
            restored.advance();
            assertEquals("本人已收货",restored.cards(buyer).get(0).state());
            assertTrue(book.pending(buyer).isEmpty());
        }
    }
}
