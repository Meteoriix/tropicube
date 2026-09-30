package fr.tropicube.sheepwars.sheep.types;

import fr.tropicube.sheepwars.sheep.SheepType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;

/** Reveals enemies near the impact only to the thrower's team. */
public final class RevealSheep extends AbstractSheep {
    public RevealSheep() { super(SheepType.REVEAL); }

    @Override
    public boolean onImpact(Player thrower, Sheep sheep) {
        plugin.getGameManager().revealEnemies(thrower, sheep.getLocation());
        sheep.getWorld().spawnParticle(org.bukkit.Particle.END_ROD, sheep.getLocation(), 20, 1, 1, 1);
        sheep.getWorld().playSound(sheep.getLocation(), org.bukkit.Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.8F, 1.2F);
        return true;
    }
}
