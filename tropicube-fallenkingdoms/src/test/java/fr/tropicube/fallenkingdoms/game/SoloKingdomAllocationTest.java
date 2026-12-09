package fr.tropicube.fallenkingdoms.game;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SoloKingdomAllocationTest {
    @Test
    void choosesAnExistingBaseAndKeepsTheNormalRosterGuard() {
        UUID player = UUID.randomUUID();
        var layout = List.of(KingdomId.BLUE, KingdomId.RED);
        assertEquals(Map.of(player, KingdomId.RED),
                KingdomAllocator.allocateSolo(new KingdomAllocator.PlayerPreference(player, KingdomId.RED), layout));
        assertEquals(Map.of(player, KingdomId.BLUE),
                KingdomAllocator.allocateSolo(new KingdomAllocator.PlayerPreference(player, null), layout));
        assertEquals(Map.of(player, KingdomId.BLUE),
                KingdomAllocator.allocateSolo(new KingdomAllocator.PlayerPreference(player, KingdomId.GREEN), layout));
        assertThrows(IllegalArgumentException.class, () -> KingdomAllocator.kingdomCount(1, 1, 6, 2));
    }
}
