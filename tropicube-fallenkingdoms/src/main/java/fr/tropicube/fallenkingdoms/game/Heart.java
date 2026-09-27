package fr.tropicube.fallenkingdoms.game;

/** Pure heart damage rule; adapters decide how a Paper entity is represented. */
public final class Heart {
    private final KingdomId owner;
    private final double maximumHealth;
    private double health;
    private HeartState state = HeartState.PROTECTED;
    private long nextDamageAllowedTick;
    public Heart(KingdomId owner, double maximumHealth) {
        if (maximumHealth <= 0) throw new IllegalArgumentException("La vie d'un cœur doit être strictement positive.");
        this.owner = owner; this.maximumHealth = maximumHealth; this.health = maximumHealth;
    }
    public KingdomId owner() { return owner; }
    public double maximumHealth() { return maximumHealth; }
    public double health() { return health; }
    public HeartState state() { return state; }
    public void makeVulnerable() { if (state == HeartState.PROTECTED) state = HeartState.VULNERABLE; }
    public void destroy() { health = 0; state = HeartState.DESTROYED; }
    /** Returns whether this heart is still protected by the cooldown following its last accepted hit. */
    public boolean damageCooldownActive(long currentTick) {
        return currentTick < nextDamageAllowedTick;
    }

    /** Returns actual damage, refusing allies, protected hearts, TNT direct damage and cooldown hits. */
    public double damage(KingdomId attacker, double requested, boolean tnt, long currentTick, int cooldownTicks) {
        if (cooldownTicks < 0) throw new IllegalArgumentException("Le cooldown du cœur ne peut pas être négatif.");
        if (state != HeartState.VULNERABLE || attacker == owner || tnt || requested <= 0
                || damageCooldownActive(currentTick)) return 0;
        double applied = Math.min(health, requested); health -= applied;
        nextDamageAllowedTick = currentTick + cooldownTicks;
        if (health == 0) state = HeartState.DESTROYED;
        return applied;
    }
}
