package fr.tropicube.velocity.managers;

import fr.tropicube.docker.model.MatchmakingRequest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.ToIntFunction;

/** Selects an exact-capacity lot without assigning one player to two groups. */
final class RankedBatch {
    private RankedBatch() {}

    static List<MatchmakingRequest> select(List<MatchmakingRequest> candidates, int capacity,
                                            ToIntFunction<MatchmakingRequest> range) {
        if (candidates.isEmpty()) return List.of();
        MatchmakingRequest anchor = candidates.getFirst();
        List<MatchmakingRequest> batch = new ArrayList<>();
        HashSet<UUID> members = new HashSet<>();
        for (MatchmakingRequest candidate : candidates) {
            if (Math.abs(candidate.rating() - anchor.rating()) > Math.max(range.applyAsInt(anchor), range.applyAsInt(candidate))
                    || members.size() + candidate.members().size() > capacity
                    || candidate.members().stream().anyMatch(members::contains)) continue;
            batch.add(candidate);
            members.addAll(candidate.members());
            if (members.size() == capacity) return List.copyOf(batch);
        }
        return List.of();
    }
}
