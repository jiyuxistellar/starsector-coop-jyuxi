package coop.campaign;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import coop.interaction.CoopInteractionGate;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11BYRestockTest {
    @Test void elapsedGameTimeIsRepaidExactlyOnceAfterClosing() {
        var p=new BaseSubmarketPlugin(); p.setSinceLastCargoUpdate(3);p.setSinceSWUpdate(8);
        var d=new CoopMarketRestockDeferral(); d.hold("M",List.of(p));
        assertEquals(0,p.getSinceLastCargoUpdate());
        p.setSinceLastCargoUpdate(2);p.setSinceSWUpdate(2);d.hold("M",List.of(p));
        assertEquals(0,p.getSinceLastCargoUpdate());
        p.setSinceLastCargoUpdate(1);p.setSinceSWUpdate(1);
        assertEquals(Set.of("M"),d.releaseExcept(Set.of()));
        assertEquals(6,p.getSinceLastCargoUpdate());assertEquals(11,p.getSinceSWUpdate());
        assertTrue(d.releaseExcept(Set.of()).isEmpty());assertEquals(6,p.getSinceLastCargoUpdate());
    }
    @Test void fourPlayersDifferentMarketsDoNotReleaseEachOthersTimers() {
        var d=new CoopMarketRestockDeferral();var ps=new ArrayList<BaseSubmarketPlugin>();
        for(int i=0;i<4;i++){var p=new BaseSubmarketPlugin();p.setSinceLastCargoUpdate(0);p.setSinceSWUpdate(0);ps.add(p);d.hold("M"+i,List.of(p));p.setSinceLastCargoUpdate(i+1);}
        assertEquals(Set.of("M0"),d.releaseExcept(Set.of("M1","M2","M3")));
        assertEquals(1,ps.get(0).getSinceLastCargoUpdate());
        d.hold("M1",List.of(ps.get(1)));assertEquals(0,ps.get(1).getSinceLastCargoUpdate());
        d.releaseExcept(Set.of());assertEquals(2,ps.get(1).getSinceLastCargoUpdate());
    }
    @Test void realPauseDoesNotManufactureRestockTime() {
        var p=new BaseSubmarketPlugin();p.setSinceLastCargoUpdate(0);p.setSinceSWUpdate(0);var d=new CoopMarketRestockDeferral();d.hold("M",List.of(p));
        for(int i=0;i<100;i++)d.hold("M",List.of(p));
        d.releaseExcept(Set.of());assertEquals(0,p.getSinceLastCargoUpdate());
    }
    @Test void saveWritesRealTimersAndSuccessOrFailureResumesWithoutDuplicatingDebt() {
        var p=new BaseSubmarketPlugin();p.setSinceLastCargoUpdate(3);p.setSinceSWUpdate(4);
        var d=new CoopMarketRestockDeferral();d.hold("M",List.of(p));
        p.setSinceLastCargoUpdate(2);p.setSinceSWUpdate(2);
        d.beforeSave();assertEquals(5,p.getSinceLastCargoUpdate());assertEquals(6,p.getSinceSWUpdate());
        d.beforeSave();assertEquals(5,p.getSinceLastCargoUpdate());
        d.afterSave();assertEquals(0,p.getSinceLastCargoUpdate());
        d.beforeSave();assertEquals(5,p.getSinceLastCargoUpdate());
        d.afterSave();d.releaseExcept(Set.of());assertEquals(5,p.getSinceLastCargoUpdate());
    }
    @Test void marketLockIsPerEntityButSpecialInteractionStillLocksWorldInput() {
        var g=new CoopInteractionGate();g.arbitrate("market","A","市场");
        assertNull(g.blockingClaimFor("B",c->!c.entityId().equals("market")));
        assertFalse(g.arbitrate("market","B","市场").accepted());
        assertTrue(g.arbitrate("other-market","B","另一市场").accepted());
        g.arbitrate("story","C","事件");
        assertEquals("C",g.blockingClaimFor("B",c->!c.entityId().endsWith("market")).playerId());
    }
}
