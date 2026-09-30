package fr.tropicube.sheepwars.player;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HotbarLayoutTest {
    @Test
    void movingOntoOccupiedSlotSwapsTheTwoRoles() {
        HotbarLayout moved = HotbarLayout.DEFAULT.with(HotbarLayout.Role.SHEEP, 0);
        assertEquals(0, moved.sheepSlot());
        assertEquals(3, moved.swordSlot());
        assertEquals(2, moved.bowSlot());
        assertEquals(1, moved.arrowSlot());
    }

    @Test
    void rejectsDuplicateAndOutOfRangeSlots() {
        assertThrows(IllegalArgumentException.class, () -> new HotbarLayout(0, 0, 1, 3));
        assertThrows(IllegalArgumentException.class, () -> new HotbarLayout(0, 2, 1, 9));
        assertThrows(IllegalArgumentException.class, () -> HotbarLayout.DEFAULT.with(HotbarLayout.Role.BOW, -1));
    }
}
