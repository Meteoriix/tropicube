package fr.tropicube.velocity.managers;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstanceQueueTest {
    @Test
    void failingLastTransferKeepsTheQueueAndItsPriority() {
        var queue = new InstanceQueue();
        UUID vip = UUID.randomUUID();
        UUID regular = UUID.randomUUID();
        assertEquals(1, queue.add(vip, true, 0));
        var attempt = queue.beginTransfer();

        assertFalse(queue.isEmpty());
        assertEquals(0, queue.add(vip, true, 1));
        assertEquals(1, queue.add(regular, false, 2));
        assertNull(queue.beginTransfer());
        assertEquals(InstanceQueue.Completion.REQUEUED, queue.completeTransfer(attempt, true));
        assertSame(attempt, queue.beginTransfer());
        assertEquals(InstanceQueue.Completion.REMOVED, queue.completeTransfer(attempt, false));
        assertEquals(regular, queue.beginTransfer().playerId());
    }

    @Test
    void disconnectDiscardsRetryWithoutRemovingAReconnectedPlayersNewEntry() {
        var queue = new InstanceQueue();
        UUID player = UUID.randomUUID();
        queue.add(player, false, 0);
        var first = queue.beginTransfer();
        queue.remove(player);
        queue.add(player, false, 1);

        assertEquals(InstanceQueue.Completion.REMOVED, queue.completeTransfer(first, true));
        var next = queue.beginTransfer();
        assertEquals(1L, next.sequence());
        assertEquals(InstanceQueue.Completion.IGNORED, queue.completeTransfer(first, true));
        assertEquals(InstanceQueue.Completion.REMOVED, queue.completeTransfer(next, false));
        assertTrue(queue.isEmpty());
    }
}
