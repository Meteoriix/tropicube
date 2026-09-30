package fr.tropicube.sheepwars.game;

/** Pure rules for shield eligibility and direct hostile damage reduction. */
public final class CombatShieldRules {
    private CombatShieldRules() { }

    public static double reduce(double damage, double reduction, boolean active, boolean hostileDirectHit) {
        if (!active || !hostileDirectHit) return damage;
        return damage * (1.0 - reduction);
    }
}
