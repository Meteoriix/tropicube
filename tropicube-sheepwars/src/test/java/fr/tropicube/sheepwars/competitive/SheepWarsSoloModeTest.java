package fr.tropicube.sheepwars.competitive;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SheepWarsSoloModeTest {
    @Test
    void requiresAnExplicitTestHostAndDoesNotEnableCompetitiveProgress() {
        SheepWarsMode mode = SheepWarsMode.fromEnvironment("TEST", true);
        assertEquals(SheepWarsMode.TEST, mode);
        assertEquals(1, mode.minimumPlayers());
        assertEquals(1, mode.maximumPlayers());
        assertFalse(mode.ranked());
        assertFalse(mode.kitMasteryEnabled());
        assertEquals(SheepWarsMode.QUICK_PLAY, SheepWarsMode.fromEnvironment("TEST", false));
        assertEquals(2, SheepWarsMode.fromEnvironment("QUICK_PLAY", true).minimumPlayers());
    }
}
