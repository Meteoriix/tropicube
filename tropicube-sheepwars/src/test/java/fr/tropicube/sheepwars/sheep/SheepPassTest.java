package fr.tropicube.sheepwars.sheep;

import fr.tropicube.sheepwars.competitive.SheepWarsMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class SheepPassTest {
    private final UUID sender = UUID.randomUUID();
    private final UUID recipient = UUID.randomUUID();
    private final UUID teammate = UUID.randomUUID();

    @Test
    void enablesThePilotOnlyInCustomMatchesAndRejectsInvalidSettings() {
        var config = new YamlConfiguration();
        assertFalse(new SheepPass(config).enabledIn(SheepWarsMode.CUSTOM));
        config.set("experimental.sheep-pass.enabled", true);
        var pass = new SheepPass(config);
        assertTrue(pass.enabledIn(SheepWarsMode.CUSTOM));
        assertFalse(pass.enabledIn(SheepWarsMode.QUICK_PLAY));
        assertFalse(pass.enabledIn(SheepWarsMode.RANKED_4V4));
        assertFalse(pass.enabledIn(SheepWarsMode.RANKED_8V8));
        config.set("experimental.sheep-pass.range-blocks", Double.NaN);
        assertThrows(IllegalArgumentException.class, () -> new SheepPass(config));
    }

    @Test
    void aFullInventoryLeavesBothPlayersReadyToTryAgain() {
        var pass = new SheepPass(new YamlConfiguration());
        assertEquals(SheepPass.Result.FULL, pass.transfer(sender, recipient, 100, () -> false));
        assertEquals(0, pass.remainingTicks(sender, recipient, 100));
        assertEquals(SheepPass.Result.TRANSFERRED, pass.transfer(sender, recipient, 100, () -> true));
    }

    @Test
    void aSuccessfulPassBlocksBothDirectionsAndDuplicateEventsUntilTheDeadline() {
        var pass = new SheepPass(new YamlConfiguration());
        assertEquals(SheepPass.Result.TRANSFERRED, pass.transfer(sender, recipient, 100, () -> true));
        assertEquals(SheepPass.Result.COOLDOWN,
                pass.transfer(sender, recipient, 100, () -> fail("A duplicate must not exchange a second sheep")));
        assertEquals(600, pass.remainingTicks(recipient, teammate, 100));
        assertEquals(600, pass.remainingTicks(teammate, sender, 100));
        assertEquals(1, pass.remainingTicks(sender, recipient, 699));
        assertEquals(SheepPass.Result.TRANSFERRED, pass.transfer(recipient, teammate, 700, () -> true));
        pass.reset();
        assertEquals(0, pass.remainingTicks(recipient, teammate, 701));
    }
}
