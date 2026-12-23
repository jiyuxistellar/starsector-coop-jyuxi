package coop.combat;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PreBattlePublicationTest {
    @Test void refusedUnconfirmedOrLateDoesNotThrottleRetryAndHostPublicationIsSeparate() {
        var save=new CoopPreBattleAutosave();
        assertFalse(save.invoke(()->save.publication(false),"D2-03"));
        save.publication(true);
        assertFalse(save.invoke(()->{},"no hook"));
        assertThrows(IllegalStateException.class,()->save.invoke(()->{throw new IllegalStateException();},"io"));
        save.request("retry");
        assertTrue(save.isPending());
        save.cancel();
        assertTrue(save.invoke(()->save.publication(true),"host"));
        save.request("throttled");
        assertFalse(save.isPending());
    }
}
