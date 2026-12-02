package coop.launcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoopWorldSetupCodeTest {
    @Test
    void codeIsStableAndNormalizesCaseAndWhitespace() {
        assertEquals(CoopWorldSetupCode.create("MN-42", "normal", "mixed"),
                CoopWorldSetupCode.create(" MN-42 ", "NORMAL", "MIXED"));
    }

    @Test
    void codeChangesWhenAnyWorldSettingChanges() {
        String base = CoopWorldSetupCode.create("MN-42", "normal", "mixed");
        assertFalse(base.equals(CoopWorldSetupCode.create("MN-43", "normal", "mixed")));
        assertFalse(base.equals(CoopWorldSetupCode.create("MN-42", "small", "mixed")));
        assertFalse(base.equals(CoopWorldSetupCode.create("MN-42", "normal", "old")));
    }

    @Test
    void invalidOrIncompleteWorldConfigurationHasNoCode() {
        assertEquals("", CoopWorldSetupCode.create("", "normal", "mixed"));
        assertEquals("", CoopWorldSetupCode.create("MN-42", "large", "mixed"));
        assertEquals("", CoopWorldSetupCode.create("MN-42", "normal", "age-of-universe"));
    }

    @Test
    void matchingConfigurationPassesAndMismatchExplainsWhy() {
        String code = CoopWorldSetupCode.create("MN-42", "normal", "mixed");
        assertNull(CoopWorldSetupCode.mismatch(code, "MN-42", "normal", "mixed"));
        assertTrue(CoopWorldSetupCode.mismatch(code, "MN-43", "normal", "mixed")
                .contains("does not match"));
    }
}
