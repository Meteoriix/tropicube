package fr.tropicube.fallenkingdoms.game;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConvoyRoundTest {
    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();

    @Test
    void onlyOnePlayerClaimsTheCrateAndOnlyTheCarrierCanDeliverOnce() {
        var round = new ConvoyRound(60, 1200);
        assertTrue(round.claim(first, 800));
        assertFalse(round.claim(second, 800));
        assertFalse(round.deliver(second, 801));
        assertTrue(round.deliver(first, 802));
        assertFalse(round.deliver(first, 802));
        assertFalse(round.claim(second, 802));
        assertFalse(round.active(802));
    }

    @Test
    void deathOrDisconnectAllowsInterceptionWithoutExtendingTheDeadline() {
        var round = new ConvoyRound(60, 1200);
        assertTrue(round.claim(first, 1000));
        assertFalse(round.drop(second, 1010));
        assertTrue(round.drop(first, 1010));
        assertFalse(round.drop(first, 1010));
        assertNull(round.carrier());
        assertTrue(round.claim(second, 1020));
        assertEquals(40, round.remaining(1020));
        assertFalse(round.deliver(second, 1060));
        assertFalse(round.drop(second, 1060));
        assertFalse(round.claim(first, 1060));
    }

    @Test
    void thePhaseDeadlineAppliesEvenIfTheFirstPickupWasLateOrNeverHappened() {
        var round = new ConvoyRound(60, 1200);
        assertTrue(round.claim(first, 1195));
        assertEquals(5, round.remaining(1195));
        assertFalse(round.deliver(first, 1200));
        var unclaimed = new ConvoyRound(60, 1200);
        assertFalse(unclaimed.claim(first, 1200));
    }
}
