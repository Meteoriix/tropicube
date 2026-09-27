package fr.tropicube.fallenkingdoms.game;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MovementPathTest {
    @Test void detectsAProtectedCellAcrossNormalAndFastMovement() {
        Set<String> protectedCells = Set.of("1:64:0");
        assertTrue(crosses(0.2, 64, 0.5, 1.8, 64, 0.5, protectedCells));
        assertTrue(crosses(-3.0, 64, 0.5, 4.0, 64, 0.5, protectedCells));
        assertTrue(crosses(1.8, 64, 0.5, 0.2, 64, 0.5, protectedCells));
    }

    @Test void checksTheBlockBelowAJumpingPlayerWithoutBlockingAdjacentMovement() {
        Set<String> protectedCells = Set.of("1:64:0");
        assertTrue(crosses(0.2, 65.2, 0.5, 1.8, 65.2, 0.5, protectedCells));
        assertFalse(crosses(0.2, 64, 1.5, 1.8, 64, 1.5, protectedCells));
    }

    @Test void visitsEveryCellOfADiagonalPath() {
        assertTrue(crosses(0.1, 64, 0.1, 3.9, 64, 3.9, Set.of("2:64:2")));
    }

    @Test void failsClosedForAnAbnormallyLongMovementSegment() {
        assertTrue(crosses(0, 64, 0, 100, 64, 0, Set.of()));
    }

    private static boolean crosses(double fromX, double fromY, double fromZ,
                                   double toX, double toY, double toZ, Set<String> protectedCells) {
        return MovementPath.crosses(fromX, fromY, fromZ, toX, toY, toZ,
                (x, y, z) -> protectedCells.contains(x + ":" + y + ":" + z));
    }
}
