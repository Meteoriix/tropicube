package fr.tropicube.velocity.managers;

import fr.tropicube.docker.model.MatchmakingRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RankedBatchTest {
    @Test
    void selectsDisjointExactCapacityBatchesFromTwoFullLots() {
        var requests = IntStream.range(0, 16).mapToObj(index -> request(UUID.randomUUID())).toList();
        assertEquals(requests.subList(0, 8), RankedBatch.select(requests, 8, ignored -> 100));
        assertEquals(requests.subList(8, 16), RankedBatch.select(requests.subList(8, 16), 8, ignored -> 100));
    }

    @Test
    void overlappingGroupsCannotFillCapacity() {
        UUID shared = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var requests = List.of(new MatchmakingRequest(first, "ranked", 1500, 1, List.of(first, shared)),
                new MatchmakingRequest(second, "ranked", 1500, 1, List.of(second, shared)));
        assertTrue(RankedBatch.select(requests, 4, ignored -> 100).isEmpty());
    }

    private MatchmakingRequest request(UUID player) {
        return new MatchmakingRequest(player, "ranked", 1500, 1, List.of(player));
    }
}
