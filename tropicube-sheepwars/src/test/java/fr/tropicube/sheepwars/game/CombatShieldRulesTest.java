package fr.tropicube.sheepwars.game;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CombatShieldRulesTest {
    @Test
    void reducesOnlyActiveHostileDirectHits() {
        assertEquals(6.0, CombatShieldRules.reduce(8, 0.25, true, true));
        assertEquals(8.0, CombatShieldRules.reduce(8, 0.25, false, true));
        assertEquals(8.0, CombatShieldRules.reduce(8, 0.25, true, false));
        assertEquals(0.0, CombatShieldRules.reduce(0, 0.25, true, true));
    }
}
