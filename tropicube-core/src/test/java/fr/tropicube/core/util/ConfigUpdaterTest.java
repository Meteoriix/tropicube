package fr.tropicube.core.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigUpdaterTest {
    @Test
    void refusesBrokenInputAndTypeCollisions() {
        assertThrows(IOException.class, () -> ConfigUpdater.merge("root: [", "root: 2", "config.yml"));
        assertThrows(IOException.class, () -> ConfigUpdater.merge("root: 2", "root: [", "config.yml"));
        IOException error = assertThrows(IOException.class,
                () -> ConfigUpdater.merge("root:\n  child: 2\n", "root: custom\n", "config.yml"));
        assertTrue(error.getMessage().contains("root"));
    }

    @Test
    void expandsAnEmptyRootWithoutLosingItsCommentAndIsIdempotent() throws IOException {
        String defaults = "root:\n  child: 2\n";
        String first = ConfigUpdater.merge(defaults, "root: {} # retain\n", "config.yml");
        assertTrue(first.contains("root: # retain\n  child: 2"));
        assertEquals(first, ConfigUpdater.merge(defaults, first, "config.yml"));
    }
}
