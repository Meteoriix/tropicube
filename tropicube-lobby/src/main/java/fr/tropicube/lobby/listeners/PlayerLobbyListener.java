package fr.tropicube.lobby.listeners;

import fr.tropicube.core.TropicubeCore;
import fr.tropicube.core.events.PlayerAccessChangedEvent;
import fr.tropicube.docker.model.PlayerSessionKeys;
import fr.tropicube.lobby.TropicubeLobby;
import fr.tropicube.lobby.utils.ItemBuilder;
import fr.tropicube.lobby.utils.LangHelper;
import me.arcaniax.hdb.api.HeadDatabaseAPI;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.scheduler.BukkitRunnable;
import net.kyori.adventure.title.Title;

import java.time.Duration;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Manages the arrival of players in the lobby, their hotbar, and the double jump.
 */
public class PlayerLobbyListener implements Listener {

    private final TropicubeLobby plugin;

    /** Remaining aerial jumps; {@link Integer#MAX_VALUE} represents unlimited access. */
    private final Map<UUID, Integer> remainingJumps = new HashMap<>();

    /** Players using the permanent staff-only flight. */
    private final Set<UUID> staffFlyMode = new HashSet<>();

    /** Revenge targets transmitted by mini-games in {@code server|type} format. */
    private final Map<UUID, String> postGameTargets = new HashMap<>();

    /** Active SheepWars instance that the player can join after a voluntary exit. */
    private final Map<UUID, String> rejoinTargets = new HashMap<>();

    // Lobby hotbar items
    private static final int SLOT_SERVERS     = 0;
    private static final int SLOT_SOCIAL      = 2;
    private static final int SLOT_PROFILE     = 4;
    private static final int SLOT_VIP         = 8;

    public PlayerLobbyListener(TropicubeLobby plugin) {
        this.plugin = plugin;
    }

    private int maxJumps(Player player) {
        if (player.hasPermission("tropicube.lobby.infinitejump")) return Integer.MAX_VALUE;
        if (player.hasPermission("tropicube.lobby.jump.double"))  return 2;
        if (player.hasPermission("tropicube.lobby.jump"))         return 1;
        return 0;
    }

    @EventHandler
    public void onAccessChanged(PlayerAccessChangedEvent event) {
        Player player = event.player();
        int maximum = maxJumps(player);
        if (maximum == 0) remainingJumps.remove(player.getUniqueId());
        else remainingJumps.put(player.getUniqueId(), maximum);
        player.setAllowFlight(player.hasPermission("tropicube.lobby.fly") || maximum > 0);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent e) {
        Player player = e.getPlayer();
        UUID uuid = player.getUniqueId();

        // Captures the marker before Core's asynchronous loading deletes it.
        boolean isTransfer = plugin.getRedisManager().exists("transfer:" + uuid);
        boolean initialLobbyArrival = consumeInitialLobbyWelcome(uuid);

        loadRejoinTarget(player);

        // Collect the revenge proposal published by the previous mini-game.
        String postGameValue = plugin.getRedisManager().get("post-game:" + uuid);
        if (postGameValue != null) {
            plugin.getRedisManager().delete("post-game:" + uuid);
            postGameTargets.put(uuid, postGameValue);
        }

        // Teleport to spawn lobby
        teleportToSpawn(player);

        // Give the hotbar and configure the scoreboard after a tick
        new BukkitRunnable() {
            @Override public void run() {
                if (!player.isOnline()) return;
                setupHotbar(player);
                player.setGameMode(GameMode.ADVENTURE);
                int max = maxJumps(player);
                if (max > 0) remainingJumps.put(uuid, max);
                player.setAllowFlight(player.hasPermission("tropicube.lobby.fly") || max > 0);
                plugin.getScoreboardManager().setup(player);
                plugin.getScoreboardManager().updateAll();
                plugin.getVisibilityManager().refreshAll();
                playAdaptiveWelcome(player, initialLobbyArrival);

                if (postGameTargets.containsKey(uuid)) handlePostGameReplay(player);
            }
        }.runTaskLater(plugin, 5L);

        // The delay lets Core's asynchronous loading apply the grade.
        // An internal transfer is not announced as a new connection.
        if (!isTransfer) {
            new BukkitRunnable() {
                @Override public void run() {
                    if (!player.isOnline()) return;
                    if (!player.hasPermission("tropicube.announce.join")) return;
                    String formattedName = LangHelper.getDisplayFormattedName(
                            player.getUniqueId(), LangHelper.getVisibleName(player));
                    for (Player online : Bukkit.getOnlinePlayers()) {
                        online.sendMessage(LangHelper.component(online, "join.message", formattedName));
                    }
                }
            }.runTaskLater(plugin, 20L);
        }

        e.joinMessage(null);
    }

    private void loadRejoinTarget(Player player) {
        UUID playerId = player.getUniqueId();
        var target = new java.util.concurrent.atomic.AtomicReference<String>();
        plugin.getLobbyServerManager().submitIo(() -> target.set(plugin.getRedisManager().get("sw:left-game:" + playerId)))
                .thenRun(() -> {
                    if (target.get() == null) return;
                    try {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (Bukkit.getPlayer(playerId) != player) return;
                            rejoinTargets.put(playerId, target.get());
                            player.sendMessage(LangHelper.component(player, "lobby.sw-rejoin-message"));
                        });
                    } catch (org.bukkit.plugin.IllegalPluginAccessException stopped) {
                        // Paper disabled the lobby before the lookup finished.
                    }
                });
    }

    /**
     * Switches between permanent staff flight and unlimited aerial jumps.
     * @return {@code true} if the flight has just been activated, otherwise {@code false}
     */
    public boolean toggleFlyMode(Player player) {
        UUID uuid = player.getUniqueId();
        if (staffFlyMode.contains(uuid)) {
            staffFlyMode.remove(uuid);
            player.setAllowFlight(false);
            remainingJumps.put(uuid, Integer.MAX_VALUE);
            player.setAllowFlight(true);
            return false;
        } else {
            staffFlyMode.add(uuid);
            remainingJumps.remove(uuid);
            player.setAllowFlight(true);
            return true;
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID uuid = e.getPlayer().getUniqueId();
        remainingJumps.remove(uuid);
        staffFlyMode.remove(uuid);
        postGameTargets.remove(uuid);
        rejoinTargets.remove(uuid);
        plugin.getGuiManager().onPlayerQuit(uuid);
        plugin.getScoreboardManager().clear(e.getPlayer());
        plugin.getVisibilityManager().forget(uuid);
        plugin.getVisibilityManager().refreshAll();
        Bukkit.getScheduler().runTask(plugin, () -> plugin.getScoreboardManager().updateAll());
    }

    @SuppressWarnings("UnstableApiUsage")
    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        Player player = e.getPlayer();
        if (e.getAction() != Action.RIGHT_CLICK_AIR
                && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        ItemStack item = player.getInventory().getItemInMainHand();
        if (item.getType() == Material.AIR) return;

        if (!item.hasItemMeta()) return;
        var meta = item.getItemMeta();
        if (!meta.hasCustomModelDataComponent()) return;
        CustomModelDataComponent customModelDataComponent = meta.getCustomModelDataComponent();
        if (customModelDataComponent.getFloats().isEmpty()) return;
        switch (customModelDataComponent.getFloats().getFirst().intValue()) {
            case 1001 -> { e.setCancelled(true); plugin.getGuiManager().openServerTypeSelector(player); }
            case 1003 -> { e.setCancelled(true); plugin.getGuiManager().openVipShop(player); }
            case 1005 -> { e.setCancelled(true); plugin.getGuiManager().openSocial(player); }
        }
    }

    // ── Double saut ──────────────────────────────────────────────────────────

    @EventHandler
    public void onToggleFlight(PlayerToggleFlightEvent e) {
        Player player = e.getPlayer();
        if (!e.isFlying()) return;
        if (player.getGameMode() == GameMode.CREATIVE
                || player.getGameMode() == GameMode.SPECTATOR) return;
        if (staffFlyMode.contains(player.getUniqueId())) return;  // staff fly mode: fly freely
        // Fly-perm players bypass double-jump UNLESS they switched to jump mode via /flymode
        if (player.hasPermission("tropicube.lobby.fly") && !remainingJumps.containsKey(player.getUniqueId())) return;
        if (!plugin.getConfig().getBoolean("lobby.double-jump", true)) return;

        Integer remaining = remainingJumps.get(player.getUniqueId());
        if (remaining == null || remaining == 0) return;

        e.setCancelled(true);
        player.setAllowFlight(false);

        player.setVelocity(player.getEyeLocation().getDirection().multiply(2));
        player.getWorld().playSound(player.getLocation(), Sound.ENTITY_ENDER_DRAGON_FLAP, 0.6f, 1.5f);
        player.getWorld().playSound(player.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.4f, 1.8f);

        var loc = player.getLocation();
        player.getWorld().spawnParticle(Particle.CLOUD, loc, 18, 0.35, 0.1, 0.35, 0.06);
        player.getWorld().spawnParticle(Particle.SWEEP_ATTACK, loc, 6, 0.4, 0.1, 0.4, 0.0);
        player.getWorld().spawnParticle(Particle.CRIT, loc, 14, 0.3, 0.2, 0.3, 0.3);
        player.getWorld().spawnParticle(Particle.END_ROD, loc, 10, 0.4, 0.15, 0.4, 0.04);

        // Decrement counter (infinite stays at MAX_VALUE)
        if (remaining != Integer.MAX_VALUE) {
            remaining--;
            remainingJumps.put(player.getUniqueId(), remaining);
        }

        // Reactivates the flight on the next tick so that the client processes its deactivation first.
        // With no jump remaining, wait for landing to reset the counter.
        if (remaining > 0) {
            new BukkitRunnable() {
                @Override public void run() {
                    if (player.isOnline()) player.setAllowFlight(true);
                }
            }.runTaskLater(plugin, 1L);
        }
    }

    @EventHandler
    public void onLand(PlayerMoveEvent e) {
        Player player = e.getPlayer();
        if (player.getAllowFlight()) return;       // nothing to restore
        if (e.getTo().clone().subtract(0, 0.1, 0).getBlock().isPassable()) return;
        // In jump mode, even a staff member resets their jumps on the ground.
        if (player.hasPermission("tropicube.lobby.fly") && !remainingJumps.containsKey(player.getUniqueId())) return;

        UUID uuid = player.getUniqueId();
        if (!remainingJumps.containsKey(uuid)) return;

        int max = maxJumps(player);
        if (max == 0) return;

        remainingJumps.put(uuid, max);
        player.setAllowFlight(true);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** Consumes the revenge target stored for this player. */
    public String removePostGameTarget(UUID uuid) {
        return postGameTargets.remove(uuid);
    }

    private void handlePostGameReplay(Player player) {
        UUID playerId = player.getUniqueId();
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            int remaining = plugin.getRedisManager().consumeAutoReplay(playerId);
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player online = Bukkit.getPlayer(playerId);
                if (online == null || !postGameTargets.containsKey(playerId)) return;
                if (remaining == -1) {
                    online.sendMessage(LangHelper.component(online, "lobby.post-game-message"));
                } else if (remaining == -2) {
                    online.sendMessage(LangHelper.component(online, "lobby.auto-replay-confirm-message"));
                } else {
                    online.sendMessage(LangHelper.component(online, "lobby.auto-replay-message", remaining));
                    Bukkit.getScheduler().runTaskLater(plugin, () -> {
                        if (online.isOnline() && postGameTargets.containsKey(playerId)) online.performCommand("replay");
                    }, 40L);
                }
            });
        });
    }

    /** Consumes the SheepWars instance offered for voluntary reconnection. */
    public String getRejoinTarget(UUID uuid) {
        return rejoinTargets.get(uuid);
    }

    public void clearRejoinTarget(UUID uuid, String target) {
        rejoinTargets.remove(uuid, target);
    }

    /** Reports whether the lobby has a return action for this session. */
    public boolean hasRejoinTarget(UUID uuid) {
        return rejoinTargets.containsKey(uuid);
    }

    public void setupHotbar(Player player) {
        player.getInventory().clear();

        ItemStack serversIcon = new ItemStack(Material.COMPASS);
        ItemStack socialIcon = new ItemStack(Material.PLAYER_HEAD);
        ItemStack vipIcon = new ItemStack(Material.GOLD_INGOT);
        try {
            if (Bukkit.getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore core) {
                HeadDatabaseAPI hdbapi = core.getHeadDatabaseManager().getHeadDatabaseAPI();
                if (hdbapi != null) {
                    ItemStack loadedServersIcon = hdbapi.getItemHead("52706");
                    ItemStack loadedSocialIcon = hdbapi.getItemHead("78804");
                    ItemStack loadedVipIcon = hdbapi.getItemHead("66671");
                    if (loadedServersIcon != null) serversIcon = loadedServersIcon;
                    if (loadedSocialIcon != null) socialIcon = loadedSocialIcon;
                    if (loadedVipIcon != null) vipIcon = loadedVipIcon;
                }
            }
        } catch (Exception e) {
            plugin.getLogger().fine("HeadDatabase indisponible, utilisation des icônes de secours.");
        }

        player.getInventory().setItem(SLOT_SERVERS,
                new ItemBuilder(serversIcon)
                        .name(LangHelper.get(player, "lobby.hotbar-servers-name"))
                        .lore(LangHelper.get(player, "lobby.hotbar-servers-lore"))
                        .customModelData(1001)
                        .glow(player).build());

        player.getInventory().setItem(SLOT_VIP,
                new ItemBuilder(vipIcon)
                        .name(LangHelper.get(player, "lobby.hotbar-vip-name"))
                        .lore(LangHelper.get(player, "lobby.hotbar-vip-lore"))
                        .customModelData(1003)
                        .glow(player).build());

        player.getInventory().setItem(SLOT_SOCIAL,
                new ItemBuilder(socialIcon)
                        .name(LangHelper.get(player, "social.hotbar-name"))
                        .lore(LangHelper.get(player, "social.hotbar-lore"))
                        .customModelData(1005)
                        .glow(player).build());

        if (Bukkit.getPluginManager().getPlugin("TropicubeCore") instanceof TropicubeCore core) {
            player.getInventory().setItem(SLOT_PROFILE,
                    core.getPlayerCenterMenu().createHotbarItem(player));
        }
    }

    private boolean consumeInitialLobbyWelcome(UUID playerId) {
        String key = PlayerSessionKeys.initialLobbyWelcome(playerId);
        boolean initialArrival = plugin.getRedisManager().exists(key);
        if (initialArrival) plugin.getRedisManager().delete(key);
        return initialArrival;
    }

    private void playAdaptiveWelcome(Player player, boolean initialLobbyArrival) {
        if (!plugin.getConfig().getBoolean("lobby.welcome.enabled", true)) return;
        plugin.getCore().getPlayerPreferenceService().load(player.getUniqueId()).thenAccept(preferences -> {
            if (!preferences.lobbyEffectsEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) return;
                if (!shouldShowWelcomeTitle(initialLobbyArrival)) {
                    player.sendActionBar(LangHelper.component(player, "lobby.welcome-return"));
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.4f, 1.4f);
                    return;
                }
                player.showTitle(Title.title(
                        LangHelper.component(player, "lobby.welcome-title"),
                        LangHelper.component(player, "lobby.welcome-subtitle"),
                        Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(2500), Duration.ofMillis(750))));
                plugin.getCosmeticEffects().playWelcome(player);
                player.getWorld().spawnParticle(Particle.HAPPY_VILLAGER,
                        player.getLocation().add(0, 1, 0), 16, 0.7, 0.8, 0.7, 0.05);
            });
        });
    }

    static boolean shouldShowWelcomeTitle(boolean initialLobbyArrival) {
        return initialLobbyArrival;
    }

    public boolean teleportToSpawn(Player player) {
        var spawn = plugin.getConfig().getConfigurationSection("lobby.spawn");
        if (spawn == null) return false;
        double x = spawn.getDouble("x", 0);
        double y = spawn.getDouble("y", 64);
        double z = spawn.getDouble("z", 0);
        float yaw = (float) spawn.getDouble("yaw", 0);
        float pitch = (float) spawn.getDouble("pitch", 0);
        String worldName = spawn.getString("world", "world");
        World world = Bukkit.getWorld(worldName);
        if (world == null && !Bukkit.getWorlds().isEmpty()) world = Bukkit.getWorlds().getFirst();
        if (world == null) return false;
        return player.teleport(new Location(world, x, y, z, yaw, pitch));
    }
}
