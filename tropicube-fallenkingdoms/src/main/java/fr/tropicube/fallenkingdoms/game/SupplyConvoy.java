package fr.tropicube.fallenkingdoms.game;

import fr.tropicube.core.managers.LanguageManager;
import fr.tropicube.fallenkingdoms.config.ConvoySettings;
import fr.tropicube.fallenkingdoms.map.MapDefinition;
import fr.tropicube.language.PlaceholderValues;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.UUID;

/** Projects the convoy onto the map and grants its one reward on the server thread. */
final class SupplyConvoy {
    private final ConvoySettings settings;
    private final LanguageManager language;
    private final Map<UUID, PlayerSession> players;
    private ConvoyRound round;
    private MapDefinition map;
    private Location origin;
    private Location ground;
    private ArmorStand crate;
    private boolean inventoryFull;

    SupplyConvoy(ConvoySettings settings, LanguageManager language, Map<UUID, PlayerSession> players) {
        this.settings = settings;
        this.language = language;
        this.players = players;
    }

    void enterPhase(GameState phase, MapDefinition map, World world, int now, int phaseEnd) {
        if (round != null) broadcast("fk.convoy-expired", PlaceholderValues.empty());
        clear();
        if (!settings.enabled()) return;
        var site = map.convoySite(phase);
        if (site == null || phaseEnd <= now) return;

        this.map = map;
        Location chest = site.position().in(world);
        origin = new Location(world, chest.getBlockX() + 0.5, chest.getBlockY() + 1.0, chest.getBlockZ() + 0.5);
        ground = origin;
        round = new ConvoyRound(settings.durationSeconds(), phaseEnd);
        showCrate();
        broadcast("fk.convoy-open", coordinates(origin));
    }

    void tick(int now) {
        if (round == null) return;
        if (!round.active(now)) {
            broadcast("fk.convoy-expired", PlaceholderValues.empty());
            clear();
            return;
        }
        UUID carrierId = round.carrier();
        if (carrierId == null) {
            showCrate();
            return;
        }
        Player carrier = Bukkit.getPlayer(carrierId);
        if (!eligible(carrier) || carrier.getWorld() != origin.getWorld()) {
            release(carrierId, origin, now);
            return;
        }

        Location location = carrier.getLocation();
        if (map.bases().get(players.get(carrierId).kingdom()).region().contains(location)) {
            ItemStack reward = new ItemStack(Material.TNT, settings.rewardTnt());
            inventoryFull = !hasRoom(carrier, reward);
            if (!inventoryFull && round.deliver(carrierId, now)) {
                carrier.getInventory().addItem(reward);
                carrier.sendMessage(language.getComponent(carrierId, "fk.convoy-delivered",
                        PlaceholderValues.of("amount", settings.rewardTnt())));
                carrier.playSound(location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1, 1);
                clear();
                return;
            }
        } else {
            inventoryFull = false;
        }
        Location signal = location.add(0, 2.2, 0);
        for (Player viewer : signal.getWorld().getNearbyPlayers(signal, 24)) {
            viewer.spawnParticle(Particle.END_ROD, signal, 10, 0.3, 0.2, 0.3, 0.015);
        }
    }

    boolean isCrate(Entity entity) {
        return crate != null && crate.equals(entity);
    }

    void claim(Player player, Entity entity, int now) {
        if (!isCrate(entity) || !entity.isValid() || !eligible(player) || player.getWorld() != ground.getWorld()
                || player.getLocation().distanceSquared(ground) > 16 || !player.hasLineOfSight(entity)
                || !round.claim(player.getUniqueId(), now)) return;
        removeCrate();
        player.sendMessage(language.getComponent(player.getUniqueId(), "fk.convoy-picked-up",
                PlaceholderValues.of("seconds", round.remaining(now))));
        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1, 0.9f);
    }

    void release(Player player, int now) {
        if (round != null && player.getUniqueId().equals(round.carrier())) {
            release(player.getUniqueId(), player.getLocation(), now);
        }
    }

    private void release(UUID player, Location at, int now) {
        if (!round.drop(player, now)) return;
        ground = dropSite(at);
        inventoryFull = false;
        showCrate();
        broadcast("fk.convoy-dropped", coordinates(ground));
    }

    int remainingFor(UUID player, int now) {
        return round != null && player.equals(round.carrier()) ? round.remaining(now) : 0;
    }

    boolean inventoryFull() {
        return inventoryFull;
    }

    private boolean eligible(Player player) {
        if (player == null || player.isDead() || player.getGameMode() == GameMode.SPECTATOR) return false;
        PlayerSession state = players.get(player.getUniqueId());
        return state != null && (state.state() == PlayerLifeState.ACTIVE || state.state() == PlayerLifeState.LAST_LIFE);
    }

    private Location dropSite(Location at) {
        if (at.getWorld() != origin.getWorld() || !map.playableRegion().contains(at) || !at.isChunkLoaded()) return origin;
        Location candidate = new Location(at.getWorld(), at.getBlockX() + 0.5, at.getBlockY(), at.getBlockZ() + 0.5);
        for (int step = 0; step < 4 && map.playableRegion().contains(candidate); step++, candidate.subtract(0, 1, 0)) {
            var space = candidate.getBlock();
            if (space.isLiquid() || !space.isPassable()) break;
            if (space.getRelative(0, -1, 0).getType().isSolid()) return candidate;
        }
        return origin;
    }

    private void showCrate() {
        if (!ground.isChunkLoaded() || (crate != null && crate.isValid())) return;
        removeCrate();
        crate = ground.getWorld().spawn(ground, ArmorStand.class, stand -> {
            stand.setGravity(false);
            stand.setSmall(true);
            stand.setBasePlate(false);
            stand.setCollidable(false);
            stand.setInvulnerable(true);
            stand.setPersistent(false);
            stand.addEquipmentLock(EquipmentSlot.HEAD, ArmorStand.LockType.ADDING_OR_CHANGING);
            stand.addEquipmentLock(EquipmentSlot.HEAD, ArmorStand.LockType.REMOVING_OR_CHANGING);
            stand.getEquipment().setHelmet(new ItemStack(Material.BARREL));
        });
    }

    private static boolean hasRoom(Player player, ItemStack reward) {
        int remaining = reward.getAmount();
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item == null || item.getType().isAir()) return true;
            if (item.isSimilar(reward)) remaining -= item.getMaxStackSize() - item.getAmount();
            if (remaining <= 0) return true;
        }
        return false;
    }

    private static PlaceholderValues coordinates(Location at) {
        return PlaceholderValues.builder().put("x", at.getBlockX()).put("y", at.getBlockY())
                .put("z", at.getBlockZ()).build();
    }

    private void broadcast(String key, PlaceholderValues values) {
        for (UUID id : players.keySet()) {
            Player player = Bukkit.getPlayer(id);
            if (eligible(player)) player.sendMessage(language.getComponent(id, key, values));
        }
    }

    private void removeCrate() {
        if (crate != null) crate.remove();
        crate = null;
    }

    void clear() {
        removeCrate();
        round = null;
        origin = null;
        ground = null;
        map = null;
        inventoryFull = false;
    }
}
