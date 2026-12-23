package coop;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class CoopRuleLoadingTest {
    @Test void resolveWithoutOptionalDependencies() throws Exception {
        var command=Class.forName("com.fs.starfarer.api.impl.campaign.rulecmd.CoopMercenaryCommand");
        assertNotNull(command.getConstructor().newInstance());
        assertTrue(command.getDeclaredMethods().length>=2);
    }
}
