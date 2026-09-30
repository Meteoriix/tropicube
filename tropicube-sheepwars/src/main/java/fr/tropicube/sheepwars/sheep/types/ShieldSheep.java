package fr.tropicube.sheepwars.sheep.types;

import fr.tropicube.sheepwars.sheep.SheepType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;

/** Grants nearby living allies one temporary, non-stacking combat shield. */
public final class ShieldSheep extends AbstractSheep {
    public ShieldSheep() { super(SheepType.SHIELD); }

    @Override
    public boolean onImpact(Player thrower, Sheep sheep) {
        plugin.getGameManager().grantShield(thrower, sheep.getLocation());
        sheep.getWorld().spawnParticle(org.bukkit.Particle.END_ROD, sheep.getLocation(), 24, 1, 1, 1);
        sheep.getWorld().playSound(sheep.getLocation(), org.bukkit.Sound.BLOCK_BEACON_ACTIVATE, 0.8F, 1.4F);
        return true;
    }
}
