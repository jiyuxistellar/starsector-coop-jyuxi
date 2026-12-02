package coop.career;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NativeStoryOptionLabelsTest {
    @Test
    void shippedLabelsHaveEveryKnownKey() {
        assertEquals(6, NativeStoryOptionLabels.knightDefaults().size());
    }

    @Test
    void invalidKeysDefaultsAndDuplicatesAreRejected() {
        String known = NativeKnightOptions.CONTACT;
        assertThrows(IllegalArgumentException.class, () -> read("unknown\t默认文字\n"));
        assertThrows(IllegalArgumentException.class, () -> read(known + "\t\n"));
        assertThrows(IllegalArgumentException.class, () -> read(known + "\t默认文字\n"));
        assertThrows(IllegalArgumentException.class, () -> read(known + "\t默认文字\n" + known + "\t重复\n"));
    }

    private static void read(String body) throws Exception {
        NativeStoryOptionLabels.readKnightDefaults(new BufferedReader(new StringReader(body)));
    }
}
