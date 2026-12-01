package fr.tropicube.sheepwars.game;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.DyeColor;

import java.util.concurrent.ThreadLocalRandom;

/** Playable teams and associated visual metadata. */
public enum GameTeam {
    RED("sw.team-name-red", NamedTextColor.RED, DyeColor.RED),
    BLUE("sw.team-name-blue", NamedTextColor.BLUE, DyeColor.BLUE);

    private final String languageKey;
    private final NamedTextColor color;
    private final DyeColor dyeColor;

    GameTeam(String languageKey, NamedTextColor color, DyeColor dyeColor) {
        this.languageKey = languageKey;
        this.color = color;
        this.dyeColor = dyeColor;
    }

    public String languageKey() {
        return languageKey;
    }

    public NamedTextColor getColor() {
        return color;
    }

    public DyeColor getDyeColor() {
        return dyeColor;
    }

    public static GameTeam random() {
        GameTeam[] teams = values();
        return teams[ThreadLocalRandom.current().nextInt(teams.length)];
    }
}
