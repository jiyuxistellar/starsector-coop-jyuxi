package coop.compat;

import com.fs.starfarer.api.ui.ButtonAPI;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopReturnChoice24Test {
    private static ButtonAPI button(AtomicBoolean enabled) {
        return coop.testing.ApiProxies.proxy(ButtonAPI.class,(m,a)->"isEnabled".equals(m)?enabled.get():null);
    }
    @Test void onlyOurOwnHoldMayBeReleasedOnTheSameNativeRow(){
        var held=new CoopStoryConfirmation.HeldChoice();
        var enabled=new AtomicBoolean(true);
        var row=button(enabled);
        held.update(row,false,false,enabled::set);
        assertFalse(enabled.get());
        held.update(row,false,false,enabled::set);
        held.update(row,true,false,enabled::set);
        assertTrue(enabled.get());
        held.update(row,false,true,enabled::set);
        held.update(row,true,false,enabled::set);
        assertFalse(enabled.get(),"paid row cannot be rearmed");
        held.update(row,false,false,enabled::set);held.update(row,true,false,enabled::set);
        assertFalse(enabled.get(),"native disabled");
        enabled.set(true);
        held.update(row,false,false,enabled::set);
        held.update(button(enabled),true,false,enabled::set);
        assertFalse(enabled.get(),"different native row");
    }
}
