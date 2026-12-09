package fr.tropicube.velocity.managers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;
import java.util.UUID;

/** Queue state owned by QueueManager's lock. */
final class InstanceQueue {
    enum Completion { IGNORED, REMOVED, REQUEUED }

    private final PriorityQueue<Entry> waiting = new PriorityQueue<>();
    private Entry transferring;
    private boolean retryAllowed;

    int add(UUID playerId, boolean priority, long sequence) {
        if ((transferring != null && transferring.playerId().equals(playerId) && retryAllowed)
                || waiting.stream().anyMatch(entry -> entry.playerId().equals(playerId))) return 0;
        var entry = new Entry(playerId, priority, sequence);
        waiting.add(entry);
        return waitingInOrder().indexOf(entry) + 1;
    }

    void remove(UUID playerId) {
        waiting.removeIf(entry -> entry.playerId().equals(playerId));
        if (transferring != null && transferring.playerId().equals(playerId)) retryAllowed = false;
    }

    Entry beginTransfer() {
        if (transferring != null) return null;
        transferring = waiting.poll();
        retryAllowed = transferring != null;
        return transferring;
    }

    Completion completeTransfer(Entry entry, boolean retry) {
        if (transferring != entry) return Completion.IGNORED;
        transferring = null;
        boolean requeued = retry && retryAllowed;
        if (requeued) waiting.add(entry);
        return requeued ? Completion.REQUEUED : Completion.REMOVED;
    }

    boolean isEmpty() {
        return transferring == null && waiting.isEmpty();
    }

    List<Entry> waitingInOrder() {
        var ordered = new ArrayList<>(waiting);
        Collections.sort(ordered);
        return ordered;
    }

    record Entry(UUID playerId, boolean priority, long sequence) implements Comparable<Entry> {
        @Override
        public int compareTo(Entry other) {
            int byPriority = Boolean.compare(other.priority, priority);
            return byPriority == 0 ? Long.compare(sequence, other.sequence) : byPriority;
        }
    }
}
