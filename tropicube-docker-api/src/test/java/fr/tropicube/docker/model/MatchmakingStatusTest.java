package fr.tropicube.docker.model;

import org.junit.jupiter.api.Test;

import static fr.tropicube.docker.model.MatchmakingStatus.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

class MatchmakingStatusTest {
    @Test
    void queueReservationSurvivesOlderOrInvalidPhaseData() {
        var queued = new MatchmakingStatus("sheepwars", QUEUED);
        assertEquals(queued, MatchmakingStatus.read("sheepwars", null));
        assertEquals(queued, MatchmakingStatus.read("sheepwars", "fallenkingdoms:PREPARING:-"));
        assertEquals(queued, MatchmakingStatus.read("sheepwars", "fallenkingdoms:TRANSFERRING:old"));
        assertEquals(queued, MatchmakingStatus.read("sheepwars", "sheepwars:invalid"));
    }

    @Test
    void onlyTransferCanOutliveReservation() {
        assertEquals(new MatchmakingStatus("sheepwars", PREPARING),
                MatchmakingStatus.read("sheepwars", "sheepwars:PREPARING:-"));
        assertNull(MatchmakingStatus.read(null, "sheepwars:PREPARING:-"));
        assertEquals(new MatchmakingStatus("sheepwars", TRANSFERRING),
                MatchmakingStatus.read(null, "sheepwars:TRANSFERRING:token"));
    }
}
