package fr.tropicube.fallenkingdoms.config;

import org.bukkit.configuration.ConfigurationSection;

/** Settings for the experimental, match-local supply convoy. */
public record ConvoySettings(boolean enabled, int durationSeconds, int rewardTnt) {
    public ConvoySettings {
        if (durationSeconds < 10 || durationSeconds > 180 || rewardTnt < 1 || rewardTnt > 8) {
            throw new IllegalArgumentException("Invalid experimental.convoy duration or TNT reward");
        }
    }

    public static ConvoySettings load(ConfigurationSection config) {
        String path = "experimental.convoy.";
        if ((config.contains(path + "enabled") && !config.isBoolean(path + "enabled"))
                || (config.contains(path + "duration-seconds") && !config.isInt(path + "duration-seconds"))
                || (config.contains(path + "reward-tnt") && !config.isInt(path + "reward-tnt"))) {
            throw new IllegalArgumentException("Invalid experimental.convoy settings");
        }
        return new ConvoySettings(config.getBoolean(path + "enabled", false),
                config.getInt(path + "duration-seconds", 60), config.getInt(path + "reward-tnt", 2));
    }
}
