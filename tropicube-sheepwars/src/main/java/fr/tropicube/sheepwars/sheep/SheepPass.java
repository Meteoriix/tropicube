package fr.tropicube.sheepwars.sheep;

import fr.tropicube.sheepwars.competitive.SheepWarsMode;
import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Match-local cooldown shared by sending and receiving a sheep. */
final class SheepPass {
    enum Result { TRANSFERRED, COOLDOWN, FULL }

    private final Map<UUID, Long> readyAt = new HashMap<>();
    private final boolean enabled;
    private final double range;
    private final long cooldownTicks;

    SheepPass(ConfigurationSection config) {
        String path = "experimental.sheep-pass.";
        enabled = config.getBoolean(path + "enabled", false);
        range = config.getDouble(path + "range-blocks", 4.0);
        int cooldownSeconds = config.getInt(path + "cooldown-seconds", 30);
        if ((config.contains(path + "enabled") && !config.isBoolean(path + "enabled"))
                || (config.contains(path + "range-blocks") && !(config.get(path + "range-blocks") instanceof Number))
                || !(range > 0 && range <= 6)
                || (config.contains(path + "cooldown-seconds") && !config.isInt(path + "cooldown-seconds"))
                || cooldownSeconds < 1 || cooldownSeconds > 120) {
            throw new IllegalArgumentException("Invalid experimental.sheep-pass settings");
        }
        cooldownTicks = cooldownSeconds * 20L;
    }

    boolean enabledIn(SheepWarsMode mode) {
        return enabled && mode == SheepWarsMode.CUSTOM;
    }

    double range() {
        return range;
    }

    long remainingTicks(UUID sender, UUID receiver, long now) {
        long later = Math.max(readyAt.getOrDefault(sender, now), readyAt.getOrDefault(receiver, now));
        return Math.max(0, later - now);
    }

    Result transfer(UUID sender, UUID receiver, long now, BooleanSupplier exchange) {
        if (remainingTicks(sender, receiver, now) > 0) return Result.COOLDOWN;
        if (!exchange.getAsBoolean()) return Result.FULL;
        readyAt.put(sender, now + cooldownTicks);
        readyAt.put(receiver, now + cooldownTicks);
        return Result.TRANSFERRED;
    }

    void reset() {
        readyAt.clear();
    }
}
