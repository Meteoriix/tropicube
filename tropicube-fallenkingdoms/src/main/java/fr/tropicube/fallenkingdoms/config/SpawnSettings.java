package fr.tropicube.fallenkingdoms.config;

/** Spawn balancing values local to a Fallen Kingdoms session. */
public record SpawnSettings(double naturalHostileNightRetention, double chargedCreeperChance) {
    public SpawnSettings {
        if (!Double.isFinite(naturalHostileNightRetention)
                || naturalHostileNightRetention < 0 || naturalHostileNightRetention > 1)
            throw new IllegalArgumentException("spawns.natural-hostile-night-retention: probabilité attendue entre 0 et 1");
        if (!Double.isFinite(chargedCreeperChance) || chargedCreeperChance < 0 || chargedCreeperChance > 1)
            throw new IllegalArgumentException("spawns.charged-creeper-chance: probabilité attendue entre 0 et 1");
    }
}
