package fr.tropicube.sheepwars.sheep;

import fr.tropicube.core.util.MessageStyle;
import fr.tropicube.sheepwars.TropicubeSheepwars;
import fr.tropicube.sheepwars.game.GameState;
import fr.tropicube.sheepwars.player.GamePlayer;
import fr.tropicube.sheepwars.player.PlayerKit;
import fr.tropicube.sheepwars.sheep.types.*;
import fr.tropicube.sheepwars.util.ItemBuilder;
import fr.tropicube.sheepwars.util.LangHelper;
import fr.tropicube.language.PlaceholderValues;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.DyeColor;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Register the sheep's behaviors, construct their objects and manage their
 * trajectory until impact. All its methods related to Bukkit entities
 * must be called on the main server thread.
 */
public class SheepManager {

    /** Cleans up temporary entities and bonuses at the start and end of a game. */
    public void reset() {
        strengthBuffCounts.clear();
        sheepSequencePicker.clear();
        sheepPass.reset();
        for (Map.Entry<UUID, MechaData> entry : mechaGolems.entrySet()) {
            org.bukkit.entity.Entity golem = org.bukkit.Bukkit.getEntity(entry.getKey());
            if (golem != null) golem.remove();
            org.bukkit.entity.Entity passenger = org.bukkit.Bukkit.getEntity(entry.getValue().passengerUUID());
            if (passenger != null) passenger.remove();
        }
        mechaGolems.clear();
        meteorFireballs.clear();
    }

    public record MechaData(UUID throwerUUID, UUID passengerUUID) {}

    private final TropicubeSheepwars plugin;
    private final SheepPass sheepPass;
    private final Map<SheepType, AbstractSheep> sheepHandlers = new EnumMap<>(SheepType.class);

    /** Match each mechanical golem to its launcher and passenger. */
    private final Map<UUID, MechaData> mechaGolems = new HashMap<>();

    /** Associates controlled meteor projectiles with their caster. */
    private final Map<UUID, UUID> meteorFireballs = new HashMap<>();

    /** Counts active strength bonuses per player. */
    private final Map<UUID, Integer> strengthBuffCounts = new HashMap<>();

    /** Main-thread re-entrancy guard used to suppress native player explosion damage. */
    private int customExplosionDepth;
    private int customSheepDamageDepth;

    /** Weights cached and recalculated by {@link #buildWeightCache()}. */
    private SheepWeightTable sheepWeightTable;

    /** Per-player weighted picker rebuilt whenever the effective configuration changes. */
    private SheepSequencePicker sheepSequencePicker;

    private final NamespacedKey sheepTypeKey;
    private final NamespacedKey sheepOwnerKey;

    public SheepManager(TropicubeSheepwars plugin) {
        this.plugin = plugin;
        this.sheepPass = new SheepPass(plugin.getConfig());
        this.sheepTypeKey = new NamespacedKey(plugin, "sheep_type");
        this.sheepOwnerKey = new NamespacedKey(plugin, "sheep_owner");

        register(new BoardingSheep());
        register(new TntSheep());
        register(new DistortSheep());
        register(new DarknessSheep());
        register(new FireSheep());
        register(new SwapSheep());
        register(new MeteorSheep());
        register(new SearchingSheep());
        register(new HealingSheep());
        register(new LightningSheep());
        register(new GravitySheep());
        register(new MechaSheep());
        register(new StrengthSheep());
        register(new PoisonSheep());
        register(new FragmentationSheep());
        register(new ShieldSheep());
        register(new RevealSheep());

        buildWeightCache();
    }

    private void register(AbstractSheep sheep) {
        sheep.injectPlugin(this.plugin);
        sheepHandlers.put(sheep.getType(), sheep);
    }

    /** Rebuilds the cached weight table from config (call after /reload or on game start). */
    public void buildWeightCache() {
        EnumMap<SheepType, Integer> configuredWeights = new EnumMap<>(SheepType.class);
        EnumSet<SheepType> enabledTypes = EnumSet.noneOf(SheepType.class);
        for (SheepType type : SheepType.values()) {
            configuredWeights.put(type, plugin.getConfig().getInt(
                    "default-settings.sheep-probabilities." + type.getConfigKey(), 0));
            if (plugin.getGameSettingsMenu() == null || plugin.getGameSettingsMenu().isSheepEnabled(type)) {
                enabledTypes.add(type);
            }
        }
        sheepWeightTable = SheepWeightTable.create(configuredWeights, enabledTypes);
        sheepSequencePicker = new SheepSequencePicker(sheepWeightTable.weights());
        if (sheepWeightTable.fallback() != null) {
            plugin.getLogger().warning(MessageStyle.log("sw", "SHEEP", "<yellow>Tous les poids de moutons actifs valent zéro : "
                    + sheepWeightTable.fallback().name() + " devient le type de secours à 100 %."));
        }
    }

    public int getEffectiveWeight(SheepType type) {
        return sheepWeightTable.weight(type);
    }

    public double getEffectivePercentage(SheepType type) {
        return sheepWeightTable.percentage(type);
    }

    public AbstractSheep getHandler(SheepType type) {
        return sheepHandlers.get(type);
    }

    // ── Mecha golems ───────────────────────────────────────────────────────

    public void registerGolem(UUID golemId, MechaData data) {
        mechaGolems.put(golemId, data);
    }

    public MechaData getGolem(UUID golemId) {
        return mechaGolems.get(golemId);
    }

    public MechaData removeGolem(UUID golemId) {
        return mechaGolems.remove(golemId);
    }

    public void registerMeteorFireball(UUID fireballId, UUID throwerId) {
        meteorFireballs.put(fireballId, throwerId);
    }

    public UUID consumeMeteorFireball(UUID fireballId) {
        return meteorFireballs.remove(fireballId);
    }

    public boolean isMeteorFireball(UUID fireballId) {
        return meteorFireballs.containsKey(fireballId);
    }

    // ── Strength buff ──────────────────────────────────────────────────────

    public void addStrengthBuff(UUID uuid) { strengthBuffCounts.merge(uuid, 1, Integer::sum); }
    public void removeStrengthBuff(UUID uuid) {
        strengthBuffCounts.computeIfPresent(uuid, (_, count) -> count > 1 ? count - 1 : null);
    }
    public boolean hasStrengthBuff(UUID uuid) { return strengthBuffCounts.containsKey(uuid); }

    public boolean isCreatingSheepExplosion() { return customExplosionDepth > 0; }
    public boolean isApplyingSheepDamage() { return customSheepDamageDepth > 0; }

    /** Applies attributed sheep damage without letting melee-only modifiers alter it again. */
    public void damageWithSheep(Player target, double damage, Player source) {
        GamePlayer sourcePlayer = plugin.getGameManager().getPlayer(source);
        if (sourcePlayer != null && sourcePlayer.getKit() == PlayerKit.DPS_SHEEP) {
            damage *= plugin.getGameManager().masteryEffect(sourcePlayer, "sheep-damage-multiplier",
                    plugin.getGameplayBalance().decimal("kits.dps-sheep-damage-multiplier"));
        }
        customSheepDamageDepth++;
        try {
            target.damage(damage, source);
        } finally {
            customSheepDamageDepth--;
        }
    }

    /** Runs a synchronous Minecraft explosion while listeners suppress its native player damage. */
    public void createSheepExplosion(Location center, float power, boolean setFire,
                                     boolean breakBlocks, Player source) {
        customExplosionDepth++;
        try {
            center.getWorld().createExplosion(center, power, setFire, breakBlocks, source);
        } finally {
            customExplosionDepth--;
        }
    }

    // ── Item creation ──────────────────────────────────────────────────────

    public ItemStack createSheepItem(SheepType type, Player player) {
        Material wool = getWoolMaterial(type);

        Component name = LangHelper.component(player, "sw.catalog-sheep-" + type.getConfigKey() + "-name")
                .color(type.getTextColor())
                .decoration(TextDecoration.ITALIC, false);

        Component lore = LangHelper.component(player, "sw.catalog-sheep-" + type.getConfigKey() + "-description")
                .color(NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false);

        return new ItemBuilder(wool)
                .name(name)
                .lore(lore)
                .persistentData(sheepTypeKey, PersistentDataType.STRING, type.name())
                .build();
    }

    private Material getWoolMaterial(SheepType type) {
        // DyeColor name maps directly to <color>_WOOL material name
        return Material.valueOf(type.getWool().name() + "_WOOL");
    }

    // ── Random sheep selection ─────────────────────────────────────────────

    public SheepType randomSheepType(UUID playerId) {
        return sheepSequencePicker.next(playerId, ThreadLocalRandom.current());
    }

    /** Drops the draw history of a player that left the match. */
    public void forgetSheepHistory(UUID playerId) {
        sheepSequencePicker.remove(playerId);
    }

    /** Re-renders carried sheep after a language change without changing their identity. */
    public void refreshPlayerItems(Player player) {
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            ItemStack item = player.getInventory().getItem(slot);
            SheepType type = getSheepType(item);
            if (type == null) continue;
            ItemStack translated = createSheepItem(type, player);
            translated.setAmount(item.getAmount());
            player.getInventory().setItem(slot, translated);
        }
    }

    /** Whether the crouch-and-use gesture is reserved for passing in this match. */
    public boolean sheepPassEnabled() {
        return sheepPass.enabledIn(plugin.getGameManager().getMode());
    }

    /** Handles a pass from the selected slot on the server thread. */
    public void passSheep(Player sender, Player target) {
        var game = plugin.getGameManager();
        if (!sheepPassEnabled() || game.getState() != GameState.PLAYING) return;
        GamePlayer from = game.getPlayer(sender);
        if (from == null || !from.isAlive() || from.getTeam() == null || sender.isDead()) return;
        ItemStack held = sender.getInventory().getItemInMainHand();
        SheepType type = getSheepType(held);
        if (type == null || held.getAmount() < 1) return;

        double range = sheepPass.range();
        if (target == null) {
            Location eye = sender.getEyeLocation();
            var hit = sender.getWorld().rayTrace(eye, eye.getDirection(), range, FluidCollisionMode.NEVER, true,
                    0, entity -> entity instanceof Player && !entity.equals(sender));
            if (hit != null && hit.getHitEntity() instanceof Player aimedAt) target = aimedAt;
        }
        Player receiver = target;
        GamePlayer to = receiver == null ? null : game.getPlayer(receiver);
        if (to == null || !to.isAlive() || from.getTeam() != to.getTeam() || sender.equals(receiver)
                || !receiver.isOnline() || receiver.isDead() || sender.getWorld() != receiver.getWorld()
                || sender.getLocation().distanceSquared(receiver.getLocation()) > range * range
                || !sender.hasLineOfSight(receiver)) {
            sender.sendActionBar(LangHelper.component(sender, "sw.sheep-pass-guide"));
            return;
        }
        long now = Integer.toUnsignedLong(Bukkit.getCurrentTick());
        var result = sheepPass.transfer(sender.getUniqueId(), receiver.getUniqueId(), now, () -> {
            if (countStoredSheep(receiver) >= plugin.getGameplayBalance().integer("global.max-stored-sheep")
                    || !game.giveCombatSheep(receiver, type)) return false;
            held.setAmount(held.getAmount() - 1);
            sender.getInventory().setItemInMainHand(held);
            return true;
        });
        switch (result) {
            case COOLDOWN -> {
                long remaining = sheepPass.remainingTicks(sender.getUniqueId(), receiver.getUniqueId(), now);
                sender.sendActionBar(LangHelper.component(sender, "sw.sheep-pass-cooldown",
                        PlaceholderValues.of("seconds", (remaining + 19) / 20)));
            }
            case FULL -> sender.sendActionBar(LangHelper.component(sender, "sw.sheep-pass-full"));
            case TRANSFERRED -> {
                sender.sendActionBar(LangHelper.component(sender, "sw.sheep-pass-sent"));
                receiver.sendActionBar(LangHelper.component(receiver, "sw.sheep-pass-received"));
            }
        }
    }

    // ── Sheep lifecycle ────────────────────────────────────────────────────

    public void launchSheep(Player thrower, SheepType type) {
        Location spawnLoc = thrower.getEyeLocation().add(thrower.getLocation().getDirection());
        Vector velocity;
        switch (type) {
            case HEALING, STRENGTH -> velocity = thrower.getLocation().getDirection().multiply(0.1);
            default -> {
                Vector dir = thrower.getLocation().getDirection();
                // Adds an upward arc unless the player is aiming hard downward.
                double arcBoost = Math.max(0, 0.3 + dir.getY() * 0.5);
                velocity = dir.multiply(3.6).add(new Vector(0, arcBoost, 0));
            }
        }
        final DyeColor originalColor = type.getWool();

        Sheep sheep = thrower.getWorld().spawn(spawnLoc, Sheep.class, s -> {
            s.setColor(originalColor);
            s.setSilent(true);
            s.setAware(false);
            s.setInvulnerable(true);
            s.setVelocity(velocity);
            tagGameSheep(s, type, thrower.getUniqueId());
        });

        AbstractSheep handler = getHandler(type);
        handler.onLaunch(thrower, sheep);

        new BukkitRunnable() {
            int ticks = 0;
            int countdownTicks = 0;
            boolean inCountdown = false;

            @Override
            public void run() {
                if (sheep.isDead() || !sheep.isValid()) {
                    cancel();
                    return;
                }

                if (inCountdown) {
                    countdownTicks++;
                    sheep.setColor(countdownTicks % 8 < 4 ? DyeColor.WHITE : originalColor);

                    if (countdownTicks >= plugin.getGameplayBalance().ticks("global.countdown-seconds")) {
                        sheep.setColor(originalColor);
                        explode(thrower, sheep, handler);
                        cancel();
                    }
                    return;
                }

                if (ticks > 200) {
                    explode(thrower, sheep, handler);
                    cancel();
                    return;
                }

                if (handler.onTick()) {
                    sheep.remove();
                    cancel();
                    return;
                }

                // Waits two ticks before collisions to exit the caster's hitbox.
                boolean impacted = false;
                if (ticks > 2) {
                    Location loc = sheep.getLocation();

                    // Bounding boxes distinguish partial blocks from full blocks.
                    BoundingBox sheepBB = sheep.getBoundingBox().expand(0.05);
                    int bx = (int) Math.floor(loc.getX());
                    int by = (int) Math.floor(loc.getY());
                    int bz = (int) Math.floor(loc.getZ());
                    outer:
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dy = -1; dy <= 2; dy++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                Block b = loc.getWorld().getBlockAt(bx + dx, by + dy, bz + dz);
                                if (!b.isPassable() && b.getBoundingBox().overlaps(sheepBB)) {
                                    impacted = true;
                                    break outer;
                                }
                            }
                        }
                    }

                    // Anticipate the trajectory of the tick to avoid crossing a thin block.
                    if (!impacted) {
                        Vector vel = sheep.getVelocity();
                        if (vel.lengthSquared() > 0.0001) {
                            double speed = vel.length();
                            Vector norm = vel.clone().normalize();
                            for (double d = 0.15; d <= Math.min(speed + 0.5, 6.0); d += 0.2) {
                                int x = (int) Math.floor(loc.getX() + norm.getX() * d);
                                int y = (int) Math.floor(loc.getY() + norm.getY() * d);
                                int z = (int) Math.floor(loc.getZ() + norm.getZ() * d);
                                if (!loc.getWorld().getBlockAt(x, y, z).isPassable()) {
                                    impacted = true;
                                    break;
                                }
                            }
                        }
                    }

                    // Player collision (expanded hitbox)
                    if (!impacted) {
                        for (var entity : sheep.getNearbyEntities(0.9, 0.9, 0.9)) {
                            if (entity instanceof Player p && !p.equals(thrower)) {
                                impacted = true;
                                break;
                            }
                        }
                    }
                }

                if (impacted) {
                    if (handler.hasCountdown()) {
                        inCountdown = true;
                        sheep.setInvulnerable(false);
                        sheep.setGravity(false);
                        sheep.setVelocity(new Vector(0, 0, 0));

                        // Balanced destructible sheep: 20 HP, or 30 HP for the breeder kit.
                        double mineHp = plugin.getGameplayBalance().decimal("global.countdown-sheep-health");
                        GamePlayer gp = plugin.getGameManager().getPlayer(thrower);
                        if (gp != null && gp.getKit() == PlayerKit.SUPPORT_SHEEP) {
                            mineHp = plugin.getGameManager().masteryEffect(gp, "sheep-health",
                                    plugin.getGameplayBalance().decimal("global.breeder-sheep-health"));
                        } else if (gp != null && gp.getKit() == PlayerKit.DPS_SHEEP) {
                            mineHp *= plugin.getGameManager().masteryEffect(gp,
                                    "sheep-health-multiplier", 1.0);
                        }
                        var maxHp = sheep.getAttribute(Attribute.MAX_HEALTH);
                        if (maxHp != null) {
                            maxHp.setBaseValue(mineHp);
                            sheep.setHealth(mineHp);
                        }
                    } else {
                        explode(thrower, sheep, handler);
                        cancel();
                    }
                    return;
                }

                ticks++;
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    private void explode(Player thrower, Sheep sheep, AbstractSheep handler) {
        if (!sheep.isValid()) return;
        try {
            boolean shouldRemove = handler.onImpact(thrower, sheep);

            if (shouldRemove) sheep.remove();
        } catch (Exception e) {
            plugin.getLogger().warning(MessageStyle.log("sw", "SHEEP", "<yellow>Erreur dans onImpact pour " + handler.getType() + ": " + e.getMessage()));
            sheep.remove();
        }
    }

    // ── Utilities ──────────────────────────────────────────────────────────

    public boolean isNotGameSheep(Sheep sheep) {
        return !sheep.getPersistentDataContainer().has(sheepTypeKey, PersistentDataType.STRING);
    }

    /** Tags a spawned ability sheep with its logical type and original thrower. */
    public void tagGameSheep(Sheep sheep, SheepType type, UUID ownerId) {
        sheep.getPersistentDataContainer().set(sheepTypeKey, PersistentDataType.STRING, type.name());
        sheep.getPersistentDataContainer().set(sheepOwnerKey, PersistentDataType.STRING, ownerId.toString());
    }

    /** Returns the original thrower, or {@code null} for an invalid or legacy tag. */
    public UUID getSheepOwner(Sheep sheep) {
        String value = sheep.getPersistentDataContainer().get(sheepOwnerKey, PersistentDataType.STRING);
        if (value == null) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    /** Returns the logical type carried by a game sheep. */
    public SheepType getSheepType(Sheep sheep) {
        return parseSheepType(sheep.getPersistentDataContainer().get(sheepTypeKey, PersistentDataType.STRING));
    }

    public SheepType getSheepType(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return parseSheepType(item.getItemMeta().getPersistentDataContainer()
                .get(sheepTypeKey, PersistentDataType.STRING));
    }

    private static SheepType parseSheepType(String value) {
        if (value == null) return null;
        try {
            return SheepType.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Counts stored sheep items, including stacked items, to enforce the match stock limit. */
    public int countStoredSheep(Player player) {
        int count = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (getSheepType(item) != null) count += item.getAmount();
        }
        return count;
    }
}
