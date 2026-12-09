package fr.tropicube.sheepwars.game;

import fr.skytasul.glowingentities.GlowingEntities;
import fr.tropicube.docker.model.ServerInstance;
import fr.tropicube.sheepwars.TropicubeSheepwars;
import fr.tropicube.sheepwars.competitive.RoleLimitPolicy;
import fr.tropicube.sheepwars.competitive.SheepWarsMode;
import fr.tropicube.sheepwars.competitive.SheepWarsProgressionService;
import fr.tropicube.sheepwars.player.GamePlayer;
import fr.tropicube.sheepwars.player.HotbarLayout;
import fr.tropicube.sheepwars.player.PlayerClass;
import fr.tropicube.sheepwars.player.PlayerKit;
import fr.tropicube.sheepwars.powerup.TeamPowerUpManager;
import fr.tropicube.sheepwars.sheep.SheepType;
import fr.tropicube.sheepwars.util.ItemBuilder;
import fr.tropicube.sheepwars.util.MapsUtil;
import fr.tropicube.sheepwars.util.LangHelper;
import fr.tropicube.sheepwars.util.PlayerDisplayName;
import fr.tropicube.core.util.MessageStyle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import static net.kyori.adventure.text.format.NamedTextColor.*;

/**
 * Main state machine of a SheepWars game. She drives the wait,
 * the votes, the countdown, the game, the victory and the return to the lobby.
 */
public class GameManager {

    private final TropicubeSheepwars plugin;
    private final fr.tropicube.core.util.BackendIo io;
    private BukkitTask finishTask;
    private UUID matchId;
    public final NamespacedKey gameStartKey;
    public final NamespacedKey gameStartCancelKey;
    public final NamespacedKey leaveItemKey;
    private final List<GameMap> gameMaps = new ArrayList<>();
    private final Map<UUID, GamePlayer> players = new ConcurrentHashMap<>();
    private final Map<UUID, BukkitTask> reconnectTasks = new ConcurrentHashMap<>();
    private final Map<GameTeam, BukkitTask> teamForfeitTasks = new EnumMap<>(GameTeam.class);
    private static final UUID NO_HOST = new UUID(0, 0);
    private final UUID hostUuid;
    private final boolean privateCustomGame;
    private final SheepWarsMode mode;
    private final String instanceId = System.getenv("INSTANCE_ID");
    private GameMap selectedMap;

    private GameState state = GameState.WAITING;
    private Location lobby;
    private int lobbyVoidLimit;
    private BukkitTask currentTask;
    private SheepDeliverySchedule sheepDeliverySchedule;
    private int countdown;
    private int gameTime;
    private org.bukkit.entity.LivingEntity testTarget;
    private Location testTargetSpawn;
    private long gameStartedAt;
    private final GlowingEntities glowingEntities;
    private final TeamPowerUpManager teamPowerUpManager;
    private final Map<UUID, Integer> shieldUntilTick = new HashMap<>();
    private final Map<RevealView, Integer> revealedUntilTick = new HashMap<>();

    private record RevealView(UUID target, UUID viewer) { }

    public GameManager(TropicubeSheepwars plugin) {
        this.plugin = plugin;
        this.io = new fr.tropicube.core.util.BackendIo(plugin);
        this.gameStartKey = new NamespacedKey(plugin, "game_start_item");
        this.gameStartCancelKey = new NamespacedKey(plugin, "game_start_cancel_item");
        this.leaveItemKey = new NamespacedKey(plugin, "leave_game_item");
        this.hostUuid = parseHostUuid(System.getenv("HOST_UUID"));
        this.privateCustomGame = Boolean.parseBoolean(System.getenv("CUSTOM_GAME_PRIVATE"));
        this.mode = SheepWarsMode.fromEnvironment(System.getenv("GAME_MODE"), !hostUuid.equals(NO_HOST));
        boolean initialAutoStart = AutoStartPolicy.initialValue(
                !hostUuid.equals(NO_HOST),
                plugin.getConfig().getBoolean("default-settings.auto-start", true),
                plugin.getConfig().getBoolean("custom-game-default-settings.auto-start", false));
        plugin.getConfig().set("default-settings.auto-start", initialAutoStart);
        this.glowingEntities = new GlowingEntities(plugin);
        this.teamPowerUpManager = new TeamPowerUpManager(plugin, this, plugin.getTeamPowerUpSettings());
    }

    public List<GameMap> getGameMaps() {
        return List.copyOf(gameMaps);
    }

    public GameState getState() {
        return state;
    }

    public Location getLobby() { return lobby; }

    public int getLobbyVoidLimit() { return lobbyVoidLimit; }

    public Collection<GamePlayer> getPlayers() {
        return List.copyOf(players.values());
    }

    public GamePlayer getPlayer(UUID uuid) {
        return players.get(uuid);
    }

    public GamePlayer getPlayer(Player player) {
        return players.get(player.getUniqueId());
    }

    public List<GamePlayer> getTeamPlayers(GameTeam team) {
        return players.values().stream()
                .filter(p -> p.getTeam() == team)
                .toList();
    }

    public List<GamePlayer> getAlivePlayers() {
        return players.values().stream()
                .filter(GamePlayer::isAlive)
                .toList();
    }

    public List<GamePlayer> getAliveTeamPlayers(GameTeam team) {
        return players.values().stream()
                .filter(p -> p.getTeam() == team && p.isAlive())
                .toList();
    }

    public UUID getHostUuid() {
        return hostUuid;
    }

    /** Returns whether this hosted instance requires the proxy-managed player whitelist. */
    public boolean isPrivateCustomGame() {
        return privateCustomGame;
    }

    public GameMap getSelectedMap() { return selectedMap; }

    public SheepWarsMode getMode() { return mode; }

    public TeamPowerUpManager getTeamPowerUpManager() { return teamPowerUpManager; }

    /** Returns a mastery effect only in Quick Play; ranked and custom games keep base kits. */
    public double masteryEffect(GamePlayer player, String key, double fallback) {
        if (player == null || !mode.kitMasteryEnabled() || player.getKit() == PlayerKit.NONE) return fallback;
        return plugin.getProgressionService().masteryEffect(player.getUuid(), player.getKit(), key, fallback);
    }

    public void setSelectedMap(GameMap map) { this.selectedMap = map; }

    // ============================================================
    // PLAYER MANAGEMENT
    // ============================================================

    public boolean canJoin() {
        return GameJoinPolicy.admissionFor(state) != GameJoinPolicy.Admission.REJECTED;
    }

    public void addPlayer(Player player) {
        GamePlayer existing = players.get(player.getUniqueId());
        if (existing != null) {
            if (state == GameState.PLAYING && !existing.isConnected()) reconnectPlayer(player, existing);
            return;
        }
        if (!canJoin()) {
            player.sendMessage(LangHelper.component(player, "sw.game-already-started"));
            return;
        }

        if (GameJoinPolicy.admissionFor(state) == GameJoinPolicy.Admission.SPECTATOR) {
            addSpectator(player);
            return;
        }

        int maxPlayers = getMaxPlayers();
        if (players.size() >= maxPlayers) {
            player.sendMessage(LangHelper.component(player, "sw.game-already-started"));
            return;
        }

        GamePlayer gp = new GamePlayer(player.getUniqueId());
        gp.setTeam(assignTeam());

        PlayerKit kit = plugin.getPlayerDataManager().getKit(player.getUniqueId());
        PlayerClass playerClass = kit.getPlayerClass();

        if (plugin.getGameSettingsMenu().isClassEnabled(playerClass)
                && plugin.getGameSettingsMenu().isKitEnabled(kit) && canSelectRole(gp, playerClass)) {
            gp.setKit(kit);
            gp.setPlayerClass(playerClass);
        } else {
            gp.setKit(PlayerKit.NONE);
            gp.setPlayerClass(PlayerClass.NONE);
        }

        players.put(player.getUniqueId(), gp);
        // A new opponent can make a previously impossible party grouping balanced.
        players.keySet().forEach(this::alignPartyTeamAsync);

        // Resets player and sends to lobby
        resetPlayer(player);
        if (lobby != null) player.teleport(lobby);
        player.setGameMode(GameMode.ADVENTURE);
        setupWaitingHotbar(player);
        plugin.getScoreboardManager().updateAll();

        broadcastLang("sw.player-joined", PlayerDisplayName.resolve(player), players.size(), maxPlayers);

        evaluateAutoStart();
    }

    private void addSpectator(Player player) {
        GamePlayer spectator = new GamePlayer(player.getUniqueId());
        spectator.setAlive(false);
        players.put(player.getUniqueId(), spectator);

        resetPlayer(player);
        Location destination = getAlivePlayers().stream()
                .map(GamePlayer::getBukkitPlayer)
                .filter(Objects::nonNull)
                .map(Player::getLocation)
                .findFirst()
                .orElse(lobby);
        if (destination != null) player.teleport(destination);
        player.setGameMode(GameMode.SPECTATOR);
        player.getInventory().setItem(8, createLeaveItem(player.getUniqueId()));
        player.sendMessage(LangHelper.component(player, "sw.spectator-joined"));
        plugin.getScoreboardManager().updateAll();
    }

    public void removePlayer(Player player) {
        removeCombatEffects(player.getUniqueId());
        GamePlayer gp = players.remove(player.getUniqueId());
        if (gp == null) return;
        restoreCombatAttributes(player);
        if (sheepDeliverySchedule != null) sheepDeliverySchedule.remove(player.getUniqueId());
        plugin.getSheepManager().forgetSheepHistory(player.getUniqueId());
        disableGlowingFor(gp);
        plugin.getMapVoteMenu().removeVote(player.getUniqueId());
        plugin.getScoreboardManager().clear(player);

        if (state == GameState.WAITING || state == GameState.STARTING) {
            broadcastLang("sw.player-left", PlayerDisplayName.resolve(player));
        } else if (state == GameState.PLAYING) {
            if (gp.isAlive()) {
                gp.setAlive(false);
                player.setGameMode(GameMode.SPECTATOR);
                checkWinCondition();
            }
        }

        // Cancels the countdown if there are not enough players
        int min = getMinPlayers();
        if (state == GameState.STARTING && players.size() < min) {
            cancelCountdown();
        }
        plugin.getScoreboardManager().updateAll();
    }

    /** Keeps a ranked participant in the match for the configured reconnection grace period. */
    public void disconnectPlayer(Player player) {
        removeCombatEffects(player.getUniqueId());
        GamePlayer gamePlayer = players.get(player.getUniqueId());
        if (gamePlayer == null) return;
        if (state == GameState.PLAYING && mode.ranked() && gamePlayer.getTeam() != null
                && !gamePlayer.isAlive()) {
            gamePlayer.setConnected(false);
            return;
        }
        if (state != GameState.PLAYING || (!mode.ranked() && mode != SheepWarsMode.TEST)
                || !gamePlayer.isAlive() || plugin.isShuttingDown()) {
            removePlayer(player);
            return;
        }
        gamePlayer.setConnected(false);
        gamePlayer.setDisconnectLocation(player.getLocation());
        gamePlayer.captureDisconnectState(player);
        disableGlowingFor(gamePlayer);
        if (mode == SheepWarsMode.TEST) return;
        String id = instanceId;
        UUID playerId = player.getUniqueId();
        if (id != null && !id.isBlank()) io.run(() -> plugin.getRedisManager().set(
                "sw:left-game:" + playerId, id, ReconnectPolicy.PLAYER_GRACE_SECONDS));
        BukkitTask old = reconnectTasks.remove(player.getUniqueId());
        if (old != null) old.cancel();
        reconnectTasks.put(player.getUniqueId(), Bukkit.getScheduler().runTaskLater(plugin,
                () -> expireDisconnected(player.getUniqueId()), ReconnectPolicy.PLAYER_GRACE_SECONDS * 20L));
        scheduleTeamForfeit(gamePlayer.getTeam());
        broadcastLang("sw.player-disconnected", PlayerDisplayName.resolve(player), ReconnectPolicy.PLAYER_GRACE_SECONDS);
        plugin.getScoreboardManager().updateAll();
    }

    /** Applies an immediate ranked abandon when the player deliberately leaves through the bed. */
    public void abandonPlayer(Player player) {
        GamePlayer gamePlayer = players.get(player.getUniqueId());
        if (gamePlayer != null && state == GameState.PLAYING && mode.ranked() && gamePlayer.isAlive()) {
            applyAbandonPenalty(player.getUniqueId());
            gamePlayer.setAlive(false);
            gamePlayer.setConnected(false);
            clearReconnectMarker(player.getUniqueId());
            disableGlowingFor(gamePlayer);
            checkWinCondition();
            plugin.getScoreboardManager().updateAll();
            return;
        }
        removePlayer(player);
    }

    private void reconnectPlayer(Player player, GamePlayer gamePlayer) {
        BukkitTask task = reconnectTasks.remove(player.getUniqueId());
        if (task != null) task.cancel();
        gamePlayer.setConnected(true);
        cancelTeamForfeitIfActive(gamePlayer.getTeam());
        clearReconnectMarker(player.getUniqueId());
        resetPlayer(player);
        Location destination = gamePlayer.getDisconnectLocation();
        if (destination == null || destination.getWorld() == null) {
            List<Location> spawns = selectedMap == null ? List.of() : selectedMap.getSpawns(gamePlayer.getTeam());
            destination = spawns.isEmpty() ? lobby : spawns.getFirst();
        }
        if (destination != null) player.teleport(destination);
        player.setGameMode(gamePlayer.isAlive() ? GameMode.SURVIVAL : GameMode.SPECTATOR);
        if (gamePlayer.isAlive()) {
            applyKitEffects(player, gamePlayer);
            gamePlayer.restoreDisconnectState(player);
        }
        player.sendMessage(LangHelper.component(player, "sw.player-reconnected"));
        enableTeamGlowing();
        plugin.getScoreboardManager().updateAll();
    }

    private void expireDisconnected(UUID playerId) {
        reconnectTasks.remove(playerId);
        GamePlayer player = players.get(playerId);
        if (state != GameState.PLAYING || player == null || player.isConnected() || !player.isAlive()) return;
        player.setAlive(false);
        clearReconnectMarker(playerId);
        applyAbandonPenalty(playerId);
        cancelTeamForfeitIfActive(player.getTeam());
        broadcastLang("sw.reconnect-expired", playerId.toString().substring(0, 8));
        checkWinCondition();
    }

    private void clearReconnectMarker(UUID playerId) {
        if (instanceId != null) {
            io.run(() -> plugin.getRedisManager().deleteIfValueMatches("sw:left-game:" + playerId, instanceId));
        }
    }

    private void applyAbandonPenalty(UUID playerId) {
        plugin.getProgressionService().recordAbandon(playerId).thenAccept(penalty ->
                plugin.getRedisManager().set("sw:ranked-penalty:" + playerId,
                        Long.toString(penalty.until()), (int) Math.max(1,
                                (penalty.until() - System.currentTimeMillis()) / 1000)));
    }

    private void scheduleTeamForfeit(GameTeam team) {
        if (team == null || getAliveTeamPlayers(team).stream().anyMatch(GamePlayer::isConnected)
                || teamForfeitTasks.containsKey(team)) return;
        teamForfeitTasks.put(team, Bukkit.getScheduler().runTaskLater(plugin, () -> {
            teamForfeitTasks.remove(team);
            if (state != GameState.PLAYING || getAliveTeamPlayers(team).stream().anyMatch(GamePlayer::isConnected)) return;
            getAliveTeamPlayers(team).stream().filter(player -> !player.isConnected())
                    .map(GamePlayer::getUuid).toList().forEach(this::expireDisconnected);
        }, ReconnectPolicy.EMPTY_TEAM_FORFEIT_SECONDS * 20L));
    }

    private void cancelTeamForfeitIfActive(GameTeam team) {
        if (team == null || getAliveTeamPlayers(team).stream().noneMatch(GamePlayer::isConnected)) return;
        BukkitTask task = teamForfeitTasks.remove(team);
        if (task != null) task.cancel();
    }

    public GameTeam assignTeam() {
        long redCount = 0, blueCount = 0;
        for (GamePlayer gp : players.values()) {
            if (gp.getTeam() == GameTeam.RED) redCount++;
            else if (gp.getTeam() == GameTeam.BLUE) blueCount++;
        }
        if (redCount == blueCount) return GameTeam.random();
        return redCount < blueCount ? GameTeam.RED : GameTeam.BLUE;
    }

    /** Tries to co-locate party members without ever creating a team-size difference above one. */
    private void alignPartyTeamAsync(UUID joiningPlayer) {
        java.util.concurrent.CompletableFuture
                .supplyAsync(() -> plugin.getRedisManager().getParty(joiningPlayer))
                .whenComplete((party, error) -> {
                    if (!plugin.isEnabled()) return;
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (error != null || party == null || state != GameState.WAITING) return;
                        GamePlayer joining = players.get(joiningPlayer);
                        if (joining == null) return;
                        GameTeam partyTeam = party.members().stream()
                                .map(member -> players.get(member.playerId()))
                                .filter(Objects::nonNull)
                                .filter(member -> member != joining)
                                .map(GamePlayer::getTeam)
                                .filter(Objects::nonNull)
                                .findFirst().orElse(null);
                        if (partyTeam == null || partyTeam == joining.getTeam()) return;
                        long red = players.values().stream().filter(p -> p.getTeam() == GameTeam.RED).count();
                        long blue = players.values().stream().filter(p -> p.getTeam() == GameTeam.BLUE).count();
                        if (joining.getTeam() == GameTeam.RED) red--; else blue--;
                        if (partyTeam == GameTeam.RED) red++; else blue++;
                        if (Math.abs(red - blue) <= 1
                                && canSelectRole(joining, joining.getPlayerClass(), partyTeam)) {
                            joining.setTeam(partyTeam);
                            plugin.getScoreboardManager().updateAll();
                        }
                    });
                });
    }

    // ============================================================
    //                     HOTBAR
    // ============================================================

    public void setupWaitingHotbar(Player player) {
        player.getInventory().clear();
        // Slot 0: Team selector
        player.getInventory().setItem(0, plugin.getTeamMenu().createSelectorItem(player));
        // Slot 1: Class selector
        player.getInventory().setItem(1, plugin.getClassKitMenu().createSelectorItem(player));
        // Slot 2: Map Vote
        player.getInventory().setItem(2, plugin.getMapVoteMenu().createSelectorItem(player));
        player.getInventory().setItem(3, plugin.getHotbarLayoutMenu().createSelectorItem(player));
        // Slot 4: Settings+Launch (host)
        if (player.getUniqueId().equals(hostUuid)) {
            player.getInventory().setItem(4, plugin.getGameSettingsMenu().createSelectorItem(player));
            if (privateCustomGame) {
                player.getInventory().setItem(6, plugin.getWhitelistMenu().createSelectorItem(player));
            }
        }
        // Slot 7: same global player center as in the main lobby.
        if (Bukkit.getPluginManager().getPlugin("TropicubeCore") instanceof fr.tropicube.core.TropicubeCore core) {
            player.getInventory().setItem(7, core.getPlayerCenterMenu().createHotbarItem(player));
        }
        // Slot 8: Leave game (bed)
        player.getInventory().setItem(8, createLeaveItem(player.getUniqueId()));
    }

    public ItemStack createLeaveItem(UUID uuid) {
        return new ItemBuilder(Material.RED_BED)
                .name(LangHelper.component(uuid, "sw.leave-item-name")
                        .decoration(TextDecoration.ITALIC, false))
                .lore(LangHelper.component(uuid, "sw.leave-item-lore")
                        .decoration(TextDecoration.ITALIC, false))
                .persistentData(leaveItemKey, PersistentDataType.BYTE, (byte) 1)
                .build();
    }

    public boolean isLeaveItem(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer()
                .has(leaveItemKey, PersistentDataType.BYTE);
    }

    public void sendToLobby(Player player) {
        UUID playerId = player.getUniqueId();
        io.run(() -> plugin.getRedisManager().publishCommand("PROXY", "CONNECT:" + playerId + ":lobby"));
    }

    private void resetPlayer(Player player) {
        // Restores attributes changed by kits before draining health.
        Objects.requireNonNull(player.getAttribute(Attribute.MAX_HEALTH)).setBaseValue(20.0);
        var knockbackAttr = player.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        if (knockbackAttr != null) knockbackAttr.setBaseValue(0.0);
        var movement = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (movement != null) movement.setBaseValue(0.1);
        restoreCombatAttributes(player);

        player.getInventory().clear();
        player.setHealth(20.0);
        player.setFoodLevel(20);
        player.setSaturation(0);
        player.setFireTicks(0);
        player.getActivePotionEffects().forEach(e -> player.removePotionEffect(e.getType()));
    }

    // ============================================================
    // COUNTDOWN
    // ============================================================

    public void startCountdown() {
        if (state != GameState.WAITING || currentTask != null) return;
        int minPlayers = getMinPlayers();
        if (players.size() < minPlayers) return;
        state = GameState.STARTING;
        updateInstanceStatus(ServerInstance.Status.GAME_STARTING);
        countdown = Math.max(1, plugin.getConfig().getInt("default-settings.countdown", 10));

        currentTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (countdown <= 0) {
                startGame();
                return;
            }

            if (countdown <= 5 || countdown == 10 || countdown == 15) {
                broadcastLang("sw.countdown", countdown);
                playSoundAll(Sound.BLOCK_NOTE_BLOCK_PLING, 1.0F, 1.0F);
            }
            countdown--;
            plugin.getScoreboardManager().updateAll();
        }, 0L, 20L);
    }

    public void cancelCountdown() {
        if (currentTask != null) {
            currentTask.cancel();
            currentTask = null;
        }
        if (state != GameState.STARTING) return;
        state = GameState.WAITING;
        updateInstanceStatus(ServerInstance.Status.GAME_WAITING);
        broadcastLang("sw.countdown-cancelled");
        plugin.getScoreboardManager().updateAll();
    }

    /** Starts the countdown if the automatic setting and the number of players allow it. */
    public void evaluateAutoStart() {
        boolean enabled = plugin.getConfig().getBoolean("default-settings.auto-start", true);
        if (AutoStartPolicy.shouldStart(enabled, state, players.size(), getMinPlayers())) {
            startCountdown();
        }
    }

    // ============================================================
    // START OF GAME
    // ============================================================

    public void startGame() {
        if (state != GameState.STARTING) return;
        int minPlayers = getMinPlayers();
        if (players.size() < minPlayers) {
            cancelCountdown();
            return;
        }
        if (plugin.getGameSettingsMenu().isMapVoteEnabled()) {
            selectedMap = plugin.getMapVoteMenu().resolveWinnerAndReset();
        }

        if (selectedMap == null || selectedMap.isNotReady()) {
            broadcastLang("sw.arena-not-ready-start");
            if (currentTask != null) { currentTask.cancel(); currentTask = null; }
            state = GameState.WAITING;
            updateInstanceStatus(ServerInstance.Status.GAME_WAITING);
            plugin.getScoreboardManager().updateAll();
            return;
        }

        if (currentTask != null) {
            currentTask.cancel();
            currentTask = null;
        }
        state = GameState.PLAYING;
        Bukkit.getOnlinePlayers().forEach(Player::closeInventory);
        matchId = UUID.randomUUID();
        gameStartedAt = System.currentTimeMillis();
        updateInstanceStatus(ServerInstance.Status.GAME_PLAYING);
        if (instanceId != null) io.run(() -> {
            plugin.getRedisManager().set("sw:game-started:" + instanceId, "1", 7200);
            var selfInstance = plugin.getRedisManager().getInstance(instanceId);
            if (selfInstance != null && selfInstance.getTemplateId() != null
                    && NextGameCreationPolicy.shouldPrepare(hostUuid)) {
                plugin.getRedisManager().publishCommand("PROXY", "CREATE_GAME:" + selfInstance.getTemplateId() + ":" + instanceId);
            }
        });
        gameTime = Math.max(1, plugin.getConfig().getInt("default-settings.game-duration", 600));

        plugin.getSheepManager().reset();

        int configuredSheepDelaySeconds = Math.max(1,
                plugin.getConfig().getInt("default-settings.sheep-give-delay", 15));
        int sheepDelaySeconds = SheepDeliveryIntervalPolicy.resolve(!hostUuid.equals(NO_HOST),
                configuredSheepDelaySeconds, players.size());
        if (sheepDelaySeconds < 5) {
            Player host = Bukkit.getPlayer(hostUuid);
            if (host != null)
                host.sendMessage(LangHelper.component(host, "sw.settings-apocalypse-chat", sheepDelaySeconds));
        }

        boolean randomKits = plugin.getConfig().getBoolean("default-settings.random-kits", false);

        // Pre-mix spawns per team to avoid duplicates
        Map<GameTeam, List<Location>> shuffledSpawns = new EnumMap<>(GameTeam.class);
        Map<GameTeam, Integer> spawnIndex = new EnumMap<>(GameTeam.class);
        for (GameTeam team : GameTeam.values()) {
            List<Location> list = new ArrayList<>(selectedMap.getSpawns(team));
            Collections.shuffle(list);
            shuffledSpawns.put(team, list);
            spawnIndex.put(team, 0);
        }
        if (mode == SheepWarsMode.TEST) {
            GameTeam playerTeam = players.values().iterator().next().getTeam();
            GameTeam opposite = playerTeam == GameTeam.RED ? GameTeam.BLUE : GameTeam.RED;
            testTargetSpawn = shuffledSpawns.get(opposite).getFirst();
            spawnTestTarget();
        }

        // Teleport each player to their team's spawn
        for (GamePlayer gp : players.values()) {
            Player p = gp.getBukkitPlayer();
            if (p == null) continue;

            // Kit resolution: random or checking that the selected kit is still active
            if (randomKits) {
                gp.setKit(randomEnabledKit());
            } else if (!plugin.getGameSettingsMenu().isKitEnabled(gp.getKit())) {
                gp.setKit(PlayerKit.NONE);
            }

            GameTeam team = gp.getTeam();
            List<Location> spawns = shuffledSpawns.get(team);
            Location spawn = null;
            if (spawns != null && !spawns.isEmpty()) {
                int idx = spawnIndex.merge(team, 1, Integer::sum) - 1;
                spawn = spawns.get(idx % spawns.size());
            }
            if (spawn != null) p.teleport(spawn);

            p.setGameMode(GameMode.SURVIVAL);
            resetPlayer(p);
            clearMomentum(p);
            var attackSpeed = p.getAttribute(Attribute.ATTACK_SPEED);
            if (attackSpeed != null) {
                attackSpeed.setBaseValue(plugin.getGameplayBalance().decimal("pvp.legacy-attack-speed"));
            }

            // Starter kit (modified depending on the class chosen)
            giveBaseKit(p, gp);
            applyKitEffects(p, gp);
            if (isTraining()) plugin.getTrainingMenu().giveSelector(p);

        // Welcome title
            p.showTitle(Title.title(
                    Component.text(LangHelper.get(p.getUniqueId(), "sw.title-start"), gp.getTeam().getColor()),
                    Component.text(LangHelper.get(p.getUniqueId(), "sw.subtitle-start", LangHelper.get(p, gp.getTeam().languageKey())), NamedTextColor.GRAY),
                    Title.Times.times(Duration.ofMillis(500), Duration.ofSeconds(2), Duration.ofMillis(500))
            ));
            p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 1.0F, 1.0F);

        }

        int blueCount = getTeamPlayers(GameTeam.BLUE).size();
        int redCount = getTeamPlayers(GameTeam.RED).size();
        if (!isTraining() && blueCount != redCount) {
            GameTeam disadvantaged = blueCount > redCount ? GameTeam.RED : GameTeam.BLUE;
            List<GamePlayer> disadvantagedPlayers = getTeamPlayers(disadvantaged);
            List<Integer> bonuses = UnderdogBonusAllocator.allocate(disadvantagedPlayers.size(),
                    Math.abs(blueCount - redCount),
                    plugin.getGameplayBalance().integer("global.underdog-sheep-per-missing-player"),
                    plugin.getGameplayBalance().integer("global.underdog-max-per-player"));
            for (int playerIndex = 0; playerIndex < bonuses.size(); playerIndex++) {
                Player bukkitPlayer = disadvantagedPlayers.get(playerIndex).getBukkitPlayer();
                if (bukkitPlayer == null) continue;
                for (int bonus = 0; bonus < bonuses.get(playerIndex); bonus++) {
                    giveCombatSheep(bukkitPlayer, plugin.getSheepManager().randomSheepType(bukkitPlayer.getUniqueId()));
                }
            }
        }

        // Install the colored scoreboard teams before sending glow metadata.
        plugin.getScoreboardManager().updateAll();
        enableTeamGlowing();

        broadcastLang("sw.game-started");

        sheepDeliverySchedule = isTraining() ? null : new SheepDeliverySchedule(sheepDelaySeconds, players.keySet());
        teamPowerUpManager.start(selectedMap);

        // Periodic task during the game
        currentTask = Bukkit.getScheduler().runTaskTimer(plugin, this::gameTick, 20L, 20L);

    }

    // ============================================================
    // KIT MANAGEMENT
    // ============================================================

    private void giveBaseKit(Player p, GamePlayer gp) {
        PlayerKit kit = gp.getKit();
        HotbarLayout layout = plugin.getPlayerDataManager().getLayout(p.getUniqueId());

        // Sword
        ItemStack sword;
        if (kit == PlayerKit.DPS_SWORD) {
            sword = new ItemStack(Material.STONE_SWORD);
            ItemMeta m = sword.getItemMeta();
            m.setUnbreakable(true);
            sword.setItemMeta(m);
        } else {
            sword = new ItemStack(Material.WOODEN_SWORD);
            ItemMeta m = sword.getItemMeta();
            m.setUnbreakable(true);
            sword.setItemMeta(m);
        }
        p.getInventory().setItem(layout.swordSlot(), sword);

        // Arc
        ItemStack bow = new ItemStack(Material.BOW);
        ItemMeta bowMeta = bow.getItemMeta();
        bowMeta.setUnbreakable(true);
        bowMeta.addEnchant(Enchantment.INFINITY, 1, true);
        if (kit == PlayerKit.DPS_BOW) bowMeta.addEnchant(Enchantment.POWER, 1, true);
        bowMeta.setHideTooltip(true);
        bowMeta.setEnchantmentGlintOverride(false);
        bow.setItemMeta(bowMeta);
        p.getInventory().setItem(layout.arrowSlot(), new ItemStack(Material.ARROW));
        p.getInventory().setItem(layout.bowSlot(), bow);

        // Armor
        LeatherArmorMeta leatherArmorMeta = (LeatherArmorMeta) new ItemStack(Material.LEATHER_HELMET).getItemMeta();
        leatherArmorMeta.setUnbreakable(true);
        leatherArmorMeta.setHideTooltip(true);
        leatherArmorMeta.setColor(gp.getTeam().getDyeColor().getColor());


        ItemStack helmet = new ItemStack(Material.LEATHER_HELMET);
        helmet.setItemMeta(leatherArmorMeta);

        ItemStack chestplate = new ItemStack(Material.LEATHER_CHESTPLATE);
        chestplate.setItemMeta(leatherArmorMeta);

        ItemStack leggings = new ItemStack(Material.LEATHER_LEGGINGS);
        leggings.setItemMeta(leatherArmorMeta);

        ItemStack boots = new ItemStack(Material.LEATHER_BOOTS);
        boots.setItemMeta(leatherArmorMeta);

        p.getInventory().setItem(EquipmentSlot.HEAD, helmet);
        p.getInventory().setItem(EquipmentSlot.CHEST, chestplate);
        p.getInventory().setItem(EquipmentSlot.LEGS, leggings);
        p.getInventory().setItem(EquipmentSlot.FEET, boots);

        // Starting sheep
        if (!isTraining()) giveCombatSheep(p, plugin.getSheepManager().randomSheepType(p.getUniqueId()));
        if (plugin.getSheepManager().sheepPassEnabled()) {
            p.sendMessage(LangHelper.component(p, "sw.sheep-pass-guide"));
        }
    }

    /** Fills the preferred sheep slot when free, preserving changes made during combat. */
    public boolean giveCombatSheep(Player player, SheepType type) {
        ItemStack item = plugin.getSheepManager().createSheepItem(type, player);
        int preferred = plugin.getPlayerDataManager().getLayout(player.getUniqueId()).sheepSlot();
        ItemStack current = player.getInventory().getItem(preferred);
        if (current == null || current.getType().isAir()) {
            player.getInventory().setItem(preferred, item);
            return true;
        }
        return player.getInventory().addItem(item).isEmpty();
    }

    private PlayerKit randomEnabledKit() {
        List<PlayerKit> enabled = Arrays.stream(PlayerKit.values())
                .filter(k -> k != PlayerKit.NONE && plugin.getGameSettingsMenu().isKitEnabled(k))
                .toList();
        if (enabled.isEmpty()) return PlayerKit.NONE;
        return enabled.get(ThreadLocalRandom.current().nextInt(enabled.size()));
    }

    private void applyKitEffects(Player p, GamePlayer gp) {
        PlayerKit kit = gp.getKit();
        switch (kit) {
            case TANK_HEARTS -> {
                var maxHp = p.getAttribute(Attribute.MAX_HEALTH);
                if (maxHp != null) {
                    double health = masteryEffect(gp, "max-health",
                            plugin.getGameplayBalance().decimal("kits.tank-health"));
                    maxHp.setBaseValue(health);
                    p.setHealth(health);
                }
            }
            case TANK_KNOCKBACK -> {
                var kb = p.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
                if (kb != null) kb.setBaseValue(masteryEffect(gp, "knockback-resistance",
                        plugin.getGameplayBalance().decimal("kits.tank-knockback-resistance")));
            }
            case SUPPORT_JUMP ->
                p.addPotionEffect(new PotionEffect(
                        PotionEffectType.JUMP_BOOST, Integer.MAX_VALUE,
                        (int) masteryEffect(gp, "jump-amplifier", 1), false, false));
            default -> { /* other kits act through listeners */ }
        }
        var maxHealth = p.getAttribute(Attribute.MAX_HEALTH);
        double configuredMaxHealth = masteryEffect(gp, "max-health",
                maxHealth == null ? 20.0 : maxHealth.getBaseValue());
        if (maxHealth != null && configuredMaxHealth != maxHealth.getBaseValue()) {
            maxHealth.setBaseValue(configuredMaxHealth);
            p.setHealth(Math.min(configuredMaxHealth, Math.max(1.0, p.getHealth())));
        }
        var knockback = p.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        if (knockback != null) knockback.setBaseValue(Math.min(1.0, knockback.getBaseValue()
                + masteryEffect(gp, "knockback-bonus", 0.0)));
        var movement = p.getAttribute(Attribute.MOVEMENT_SPEED);
        if (movement != null) movement.setBaseValue(0.1 * masteryEffect(gp, "movement-speed", 1.0));
    }

    private void gameTick() {
        gameTime--;
        expireCombatEffects();
        if (isTraining() && (testTarget == null || !testTarget.isValid()
                || testTarget.getLocation().distanceSquared(testTargetSpawn) > 36)) {
            removeTestTarget();
            spawnTestTarget();
        }

        if (gameTime <= 0) {
            // Tie by timeout: the team with the most players alive wins
            int red = getAliveTeamPlayers(GameTeam.RED).size();
            int blue = getAliveTeamPlayers(GameTeam.BLUE).size();
            GameTeam winner = (red > blue) ? GameTeam.RED : (blue > red) ? GameTeam.BLUE : null;
            endGame(winner);
            return;
        }

        if (sheepDeliverySchedule != null) {
            sheepDeliverySchedule.advanceSecond();
            distributeSpecialSheep();
        }

        applyMapHazards();

        plugin.getScoreboardManager().updateAll();
    }

    private void applyMapHazards() {
        if (selectedMap == null || !selectedMap.getHazards().waterPoisonEnabled()) return;
        var hazards = selectedMap.getHazards();
        for (GamePlayer gamePlayer : getAlivePlayers()) {
            Player player = gamePlayer.getBukkitPlayer();
            if (player == null || !player.isInWater()) continue;
            player.addPotionEffect(new PotionEffect(PotionEffectType.POISON,
                    hazards.waterPoisonDurationTicks(), hazards.waterPoisonAmplifier(), false, true, true), false);
        }
    }

    private void distributeSpecialSheep() {
        if (state != GameState.PLAYING) return;
        for (GamePlayer gp : getAlivePlayers()) {
            Player p = gp.getBukkitPlayer();
            if (p == null) continue;
            if (sheepDeliverySchedule == null || !sheepDeliverySchedule.isDue(p.getUniqueId())) continue;
            if (plugin.getSheepManager().countStoredSheep(p)
                    >= plugin.getGameplayBalance().integer("global.max-stored-sheep")) continue;
            SheepType type = plugin.getSheepManager().randomSheepType(p.getUniqueId());
            if (!giveCombatSheep(p, type)) continue;
            int nextInterval = (int) Math.max(1, Math.round(sheepDeliverySchedule.intervalSeconds()
                    * masteryEffect(gp, "delivery-interval-multiplier", 1.0)));
            sheepDeliverySchedule.markDelivered(p.getUniqueId(), nextInterval);
            p.playSound(p.getLocation(), Sound.ENTITY_SHEEP_AMBIENT, 1.0F, 1.0F);
        }
    }

    // ============================================================
    //                      DEATH / VICTORY
    // ============================================================

    public void onPlayerDeath(Player player, Player killer) {
        GamePlayer gp = getPlayer(player);
        if (gp == null || !gp.isAlive()) return;

        removeCombatEffects(player.getUniqueId());
        gp.setAlive(false);
        disableGlowingFor(gp);
        player.setGameMode(GameMode.SPECTATOR);
        player.removePotionEffect(PotionEffectType.GLOWING);

        Component swPrefix = MessageStyle.component("<sw>");
        if (killer != null && !killer.equals(player)) {
            GamePlayer killerGp = getPlayer(killer);
            if (killerGp != null && killerGp.getTeam() != gp.getTeam()) {
                killerGp.addKill();
                killer.sendActionBar(LangHelper.component(killer, "sw.combat-elimination"));
                killer.playSound(killer.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6F, 1.2F);
                for (GamePlayer gp2 : players.values()) {
                    Player p2 = gp2.getBukkitPlayer();
                    if (p2 == null) continue;
                    p2.sendMessage(swPrefix.append(
                        Component.text(player.getName(), gp.getTeam().getColor())
                            .append(LangHelper.component(p2.getUniqueId(), "sw.killed-by-connector"))
                            .append(Component.text(killer.getName(), killerGp.getTeam().getColor()))));
                }
            } else {
                broadcastDeath(player, gp);
            }
        } else {
            broadcastDeath(player, gp);
        }

        checkWinCondition();
    }

    private void checkWinCondition() {
        if (state != GameState.PLAYING) return;
        int redAlive = getAliveTeamPlayers(GameTeam.RED).size();
        int blueAlive = getAliveTeamPlayers(GameTeam.BLUE).size();
        if (mode == SheepWarsMode.TEST) {
            if (redAlive + blueAlive == 0) endGame(null);
            return;
        }

        if (redAlive == 0 && blueAlive == 0) {
            endGame(null);
        } else if (redAlive == 0) {
            endGame(GameTeam.BLUE);
        } else if (blueAlive == 0) {
            endGame(GameTeam.RED);
        }
    }

    private void endGame(GameTeam winner) {
        if (state != GameState.PLAYING) return;
        state = GameState.ENDING;
        clearCombatEffects();
        removeTestTarget();
        updateInstanceStatus(ServerInstance.Status.GAME_ENDING);

        if (currentTask != null) currentTask.cancel();
        cancelReconnectTasks();
        sheepDeliverySchedule = null;
        teamPowerUpManager.stop();
        if (mode == SheepWarsMode.TEST) {
            if (instanceId != null) io.run(() -> {
                plugin.getRedisManager().delete("sw:game-started:" + instanceId);
                plugin.getRedisManager().requestGameReturn(instanceId, true);
            });
            return;
        }

        List<SheepWarsProgressionService.Participant> resultSnapshot = players.values().stream()
                .filter(player -> player.getTeam() != null)
                .map(player -> new SheepWarsProgressionService.Participant(player.getUuid(), player.getTeam().name(),
                        player.getKit(), player.getKills(), player.getSheepThrown(), player.isAlive()))
                .toList();
        String mapName = selectedMap == null || selectedMap.getName() == null ? "unknown" : selectedMap.getName();
        UUID finishedMatch = matchId;
        String winningTeam = winner == null ? null : winner.name();
        long startedAt = gameStartedAt;
        long endedAt = System.currentTimeMillis();
        long presentationTicks = 160L;
        var completion = new fr.tropicube.core.util.GameCompletion(plugin, io, finishedMatch,
                () -> plugin.getProgressionService().complete(finishedMatch, instanceId, mode, mapName,
                        winningTeam, startedAt, endedAt, endedAt + presentationTicks * 50, resultSnapshot),
                () -> prepareReturn(resultSnapshot.stream().map(SheepWarsProgressionService.Participant::playerId).toList()),
                () -> {
                    if (instanceId != null) plugin.getRedisManager().requestGameReturn(instanceId, true);
                });

        Component endPrefix = MessageStyle.component("<sw>");
        for (GamePlayer gp : players.values()) {
            Player p = gp.getBukkitPlayer();
            if (p == null) continue;
            restoreCombatAttributes(p);
            Component locTitle = winner == null
                    ? Component.text(LangHelper.get(p.getUniqueId(), "sw.title-draw"), NamedTextColor.YELLOW)
                    : Component.text(LangHelper.get(p.getUniqueId(), "sw.title-winner", LangHelper.get(p, winner.languageKey())), winner.getColor());
            p.showTitle(Title.title(
                    locTitle,
                    Component.text(LangHelper.get(p.getUniqueId(), "sw.subtitle-end"), NamedTextColor.GRAY),
                    Title.Times.times(Duration.ofMillis(500), Duration.ofSeconds(4), Duration.ofMillis(500))
            ));
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0F, 1.0F);
            p.sendMessage(endPrefix.append(locTitle));
            GamePlayer topKills = visibleSummaryPlayers(gp).stream()
                    .max(Comparator.comparingInt(GamePlayer::getKills)).orElse(gp);
            GamePlayer topSheep = visibleSummaryPlayers(gp).stream()
                    .max(Comparator.comparingInt(GamePlayer::getSheepThrown)).orElse(gp);
            p.sendMessage(LangHelper.component(p, "sw.summary-mode",
                    LangHelper.get(p, mode.summaryLanguageKey())));
            Component matchResult = LangHelper.component(p,
                    gp.isAlive() ? "sw.summary-survived" : "sw.summary-eliminated");
            p.sendMessage(LangHelper.component(p, "sw.summary-personal",
                    MatchSummaryPlaceholders.create(gp.getKills(), gp.getSheepThrown(), matchResult)));
            p.sendMessage(LangHelper.component(p, "sw.summary-distinctions",
                    displayName(topKills), topKills.getKills(), displayName(topSheep), topSheep.getSheepThrown()));
        }

        removeGameArrows();
        removeGameItems();

        // Update scoreboard to end-of-game state immediately
        plugin.getScoreboardManager().updateAll();

        // Returns all players to the lobby after eight seconds and offers a rematch.
        completion.start(presentationTicks);
        finishTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            finishTask = null;
            if (state != GameState.ENDING || !finishedMatch.equals(matchId)) return;
            sendAllToLobbyAndReset();
        }, presentationTicks);
    }

    private void prepareReturn(List<UUID> participants) {
        if (instanceId == null) return;
        var redis = plugin.getRedisManager();
        redis.delete("sw:game-started:" + instanceId);
        if (!hostUuid.equals(NO_HOST)) redis.deleteIfValueMatches("host:" + hostUuid, instanceId);
        String nextServer = redis.get("sw:next-game:" + instanceId);
        var selfInstance = redis.getInstance(instanceId);
        String serverType = selfInstance != null && selfInstance.getServerType() != null
                ? selfInstance.getServerType() : "sheepwars";
        String postGameValue = (nextServer != null ? nextServer : "") + "|" + serverType;
        for (UUID uuid : participants) redis.set("post-game:" + uuid, postGameValue, 120);
        redis.requestGameReturn(instanceId, false);
    }

    private void sendAllToLobbyAndReset() {
        for (GamePlayer gamePlayer : players.values()) {
            Player player = gamePlayer.getBukkitPlayer();
            if (player == null) continue;
            player.sendMessage(LangHelper.component(player.getUniqueId(), "sw.replay-message"));
            if (instanceId == null) sendToLobby(player);
        }
        players.clear();
        plugin.getSheepManager().reset();
        plugin.getScoreboardManager().clearAll();
        state = GameState.ENDED;
        plugin.getScoreboardManager().updateAll();
    }

    private void updateInstanceStatus(ServerInstance.Status status) {
        if (instanceId == null || instanceId.isBlank()) return;
        io.run(() -> plugin.getRedisManager().updateGameStatus(instanceId, status));
    }

    private void removeGameArrows() {
        World world = getGameWorld();
        if (world == null) return;
        for (var e : world.getEntities()) {
            if (e instanceof AbstractArrow) e.remove();
        }
    }

    private void removeGameItems() {
        World world = getGameWorld();
        if (world == null) return;
        for (var e : world.getEntities()) {
            if (e instanceof Item) e.remove();
        }
    }

    private World getGameWorld() {
        if (selectedMap != null) {
            for (GameTeam team : GameTeam.values()) {
                List<Location> spawns = selectedMap.getSpawns(team);
                if (!spawns.isEmpty()) return spawns.getFirst().getWorld();
            }
        }
        return lobby != null ? lobby.getWorld() : null;
    }

    /** Returns the validated player capacity used by admission and the HUD. */
    public int getMaxPlayers() {
        if (mode != SheepWarsMode.CUSTOM) return mode.maximumPlayers();
        // MapsUtil loads a maximum of eight spawns per team.
        return PlayerLimitPolicy.maximum(plugin.getConfig().getInt("default-settings.max-players", 16));
    }

    /** Returns the validated minimum player count required to start. */
    public int getMinPlayers() {
        if (mode == SheepWarsMode.TEST) return 1;
        if (mode.ranked()) return mode.minimumPlayers();
        return PlayerLimitPolicy.minimum(plugin.getConfig().getInt("default-settings.min-players", 2),
                getMaxPlayers());
    }

    /** Publishes a host capacity change so Velocity stops routing excess players immediately. */
    public void publishConfiguredCapacityAsync() {
        if (instanceId == null || instanceId.isBlank()) return;
        int capacity = getMaxPlayers();
        io.run(() -> plugin.getRedisManager().updateExistingInstance(instanceId, instance -> {
            if (!instance.getStatus().acceptsGameUpdates()) return false;
            instance.setMaxPlayers(capacity);
            return true;
        }));
    }

    // ============================================================
    //                     UTILITAIRES
    // ============================================================

    public void broadcastLang(String key, Object... args) {
        for (GamePlayer gp : players.values()) {
            Player p = gp.getBukkitPlayer();
            if (p != null) p.sendMessage(LangHelper.component(p.getUniqueId(), key, args));
        }
    }

    private void broadcastDeath(Player player, GamePlayer gp) {
        Component prefix = MessageStyle.component("<sw>");
        for (GamePlayer gp2 : players.values()) {
            Player p2 = gp2.getBukkitPlayer();
            if (p2 == null) continue;
            p2.sendMessage(prefix.append(
                Component.text(player.getName(), gp.getTeam().getColor())
                    .append(LangHelper.component(p2.getUniqueId(), "sw.died-connector"))));
        }
    }

    public void playSoundAll(Sound sound, float volume, float pitch) {
        for (GamePlayer gp : players.values()) {
            Player p = gp.getBukkitPlayer();
            if (p != null) p.playSound(p.getLocation(), sound, volume, pitch);
        }
    }

    public int getCountdown() {
        return countdown;
    }

    public int getGameTime() {
        return gameTime;
    }

    /** Returns the Redis identifier of the current instance, or {@code null} outside orchestration. */
    public String getInstanceId() {
        return instanceId;
    }

    /** Enforces the configured per-team role composition in ranked games. */
    public boolean canSelectRole(GamePlayer player, PlayerClass role) {
        return canSelectRole(player, role, player == null ? null : player.getTeam());
    }

    /** Checks a role against an explicit destination team before a team switch. */
    public boolean canSelectRole(GamePlayer player, PlayerClass role, GameTeam destinationTeam) {
        if (!mode.ranked() || role == PlayerClass.NONE || player == null || destinationTeam == null) return true;
        String size = mode == SheepWarsMode.RANKED_4V4 ? "4v4" : "8v8";
        RoleLimitPolicy policy = new RoleLimitPolicy(Map.of(
                PlayerClass.DPS, Math.max(1, plugin.getConfig().getInt("competitive.role-limits." + size + ".dps")),
                PlayerClass.TANK, Math.max(1, plugin.getConfig().getInt("competitive.role-limits." + size + ".tank")),
                PlayerClass.SUPPORT, Math.max(1, plugin.getConfig().getInt("competitive.role-limits." + size + ".support"))));
        long current = players.values().stream().filter(other -> other != player)
                .filter(other -> other.getTeam() == destinationTeam && other.getPlayerClass() == role).count();
        return policy.accepts(role, current);
    }

    private String displayName(GamePlayer player) {
        Player bukkit = player.getBukkitPlayer();
        return bukkit == null ? player.getUuid().toString().substring(0, 8) : PlayerDisplayName.resolve(bukkit);
    }

    private List<GamePlayer> visibleSummaryPlayers(GamePlayer viewer) {
        return players.values().stream().filter(subject -> plugin.getProgressionService().canPublishDetails(
                subject.getUuid(), viewer.getUuid(), subject.getTeam() == viewer.getTeam())).toList();
    }

    /** Applies the configured shield once to allies standing near the impact. */
    public void grantShield(Player thrower, Location impact) {
        GamePlayer owner = getPlayer(thrower);
        if (state != GameState.PLAYING || owner == null || !owner.isAlive()) return;
        double radius = plugin.getGameplayBalance().decimal("sheep.shield.radius");
        int expiry = Bukkit.getCurrentTick() + plugin.getGameplayBalance().ticks("sheep.shield.duration-seconds");
        for (GamePlayer ally : getAliveTeamPlayers(owner.getTeam())) {
            Player recipient = ally.getBukkitPlayer();
            if (recipient == null || recipient.getWorld() != impact.getWorld()
                    || recipient.getLocation().distanceSquared(impact) > radius * radius) continue;
            shieldUntilTick.put(recipient.getUniqueId(), expiry);
            recipient.sendActionBar(LangHelper.component(recipient, "sw.shield-active"));
        }
    }

    /** Exposes enemies near an impact to connected members of the caster's team only. */
    public void revealEnemies(Player thrower, Location impact) {
        GamePlayer owner = getPlayer(thrower);
        if (state != GameState.PLAYING || owner == null || !owner.isAlive()) return;
        double radius = plugin.getGameplayBalance().decimal("sheep.reveal.radius");
        int expiry = Bukkit.getCurrentTick() + plugin.getGameplayBalance().ticks("sheep.reveal.duration-seconds");
        Set<UUID> notifiedViewers = new HashSet<>();
        for (GamePlayer enemy : getAliveTeamPlayers(owner.getTeam() == GameTeam.RED ? GameTeam.BLUE : GameTeam.RED)) {
            Player target = enemy.getBukkitPlayer();
            if (target == null || target.getWorld() != impact.getWorld()
                    || target.getLocation().distanceSquared(impact) > radius * radius) continue;
            for (GamePlayer ally : getAliveTeamPlayers(owner.getTeam())) {
                Player viewer = ally.getBukkitPlayer();
                if (viewer == null) continue;
                if (notifiedViewers.add(viewer.getUniqueId())) {
                    viewer.sendActionBar(LangHelper.component(viewer, "sw.reveal-active"));
                }
                RevealView key = new RevealView(target.getUniqueId(), viewer.getUniqueId());
                if (revealedUntilTick.containsKey(key)) {
                    revealedUntilTick.put(key, expiry);
                    continue;
                }
                try {
                    glowingEntities.setGlowing(target, viewer);
                    revealedUntilTick.put(key, expiry);
                } catch (ReflectiveOperationException error) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            MessageStyle.log("sw", "GAME", "<yellow>Repérage impossible"), error);
                }
            }
        }
    }

    public boolean isShielded(UUID playerId) {
        return shieldUntilTick.getOrDefault(playerId, 0) > Bukkit.getCurrentTick();
    }

    private void expireCombatEffects() {
        int now = Bukkit.getCurrentTick();
        shieldUntilTick.entrySet().removeIf(entry -> entry.getValue() <= now);
        for (RevealView key : List.copyOf(revealedUntilTick.keySet())) {
            if (revealedUntilTick.get(key) <= now) clearReveal(key);
        }
    }

    private void removeCombatEffects(UUID playerId) {
        shieldUntilTick.remove(playerId);
        for (RevealView key : List.copyOf(revealedUntilTick.keySet())) {
            if (key.target().equals(playerId) || key.viewer().equals(playerId)) clearReveal(key);
        }
    }

    private void clearCombatEffects() {
        shieldUntilTick.clear();
        for (RevealView key : List.copyOf(revealedUntilTick.keySet())) clearReveal(key);
    }

    private void clearReveal(RevealView key) {
        revealedUntilTick.remove(key);
        Player target = Bukkit.getPlayer(key.target());
        Player viewer = Bukkit.getPlayer(key.viewer());
        if (target == null || viewer == null) return;
        try {
            glowingEntities.unsetGlowing(target, viewer);
        } catch (ReflectiveOperationException error) {
            plugin.getLogger().log(java.util.logging.Level.FINE,
                    MessageStyle.log("sw", "GAME", "<yellow>Retrait du repérage impossible"), error);
        }
    }

    public void enableTeamGlowing() {
        for(GameTeam team : GameTeam.values()) {
            for(GamePlayer teamPlayer : getTeamPlayers(team)) {
                Player bukkitTeamPlayer = teamPlayer.getBukkitPlayer();
                if (bukkitTeamPlayer == null) continue;
                for(GamePlayer teammate : getTeamPlayers(team)) {
                    Entity teammateEntity = teammate.getBukkitPlayer();
                    if (teammateEntity == null) continue;
                    try {
                        // The personal scoreboard remains the sole owner of the team and its color.
                        // Providing a color here would create a second glow-* team on the client side.
                        glowingEntities.setGlowing(teammateEntity, bukkitTeamPlayer);
                    } catch (ReflectiveOperationException e) {
                        plugin.getLogger().log(java.util.logging.Level.WARNING,
                                MessageStyle.log("sw", "GAME", "<yellow>Impossible d'activer le surlignage d'équipe"), e);
                    }
                }

            }
        }

    }

    /** Rebuilds cached player-facing items immediately after /lang. */
    public void refreshLanguage(Player player) {
        GamePlayer gamePlayer = players.get(player.getUniqueId());
        if (gamePlayer == null) return;
        if (state == GameState.WAITING || state == GameState.STARTING) {
            setupWaitingHotbar(player);
        } else {
            plugin.getSheepManager().refreshPlayerItems(player);
            if (!gamePlayer.isAlive()) player.getInventory().setItem(8, createLeaveItem(player.getUniqueId()));
        }
    }

    private void disableGlowingFor(GamePlayer gamePlayer) {
        Player entity = gamePlayer.getBukkitPlayer();
        if (entity == null || gamePlayer.getTeam() == null) return;
        for (GamePlayer teammate : getTeamPlayers(gamePlayer.getTeam())) {
            Player viewer = teammate.getBukkitPlayer();
            if (viewer == null) continue;
            try {
                glowingEntities.unsetGlowing(entity, viewer);
            } catch (ReflectiveOperationException e) {
                plugin.getLogger().log(java.util.logging.Level.FINE,
                        MessageStyle.log("sw", "GAME", "<yellow>Impossible de retirer le surlignage d'équipe"), e);
            }
        }
    }

    // ============================================================
    //                       ARENA LOADING
    // ============================================================

    public void loadGame() {
        gameMaps.clear();
        var section = plugin.getConfig().getConfigurationSection("locations");
        if (section == null) return;

        String worldName = section.getString("world");
        if (worldName == null) return;

        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            plugin.getLogger().severe(MessageStyle.log("sw", "GAME", "<red>Monde SheepWars introuvable : " + worldName));
            return;
        }

        lobby = MapsUtil.loadLocation(section, world, "lobby");
        ConfigurationSection lobbySection = section.getConfigurationSection("lobby");
        if (lobbySection != null) lobbyVoidLimit = lobbySection.getInt("void_limit");
        gameMaps.addAll(MapsUtil.loadMaps(section, world));
    }

    public void shutdown() {
        if (finishTask != null) finishTask.cancel();
        io.close();
        clearCombatEffects();
        removeTestTarget();
        if (currentTask != null) currentTask.cancel();
        currentTask = null;
        cancelReconnectTasks();
        sheepDeliverySchedule = null;
        teamPowerUpManager.stop();
        players.values().stream().map(GamePlayer::getBukkitPlayer).filter(Objects::nonNull).forEach(player -> {
            restoreCombatAttributes(player);
            plugin.getCorePlugin().getNetworkProgressionService().releaseDisplay(player.getUniqueId());
        });
        players.clear();
        glowingEntities.disable();
        if (plugin.getSheepManager() != null) plugin.getSheepManager().reset();
    }

    public boolean isTraining() {
        return mode == SheepWarsMode.TEST && "true".equals(System.getenv("SHEEPWARS_TRAINING"));
    }

    /** Exposes only the training target to the radial damage calculation. */
    public org.bukkit.entity.LivingEntity trainingTarget() {
        return isTraining() && testTarget != null && testTarget.isValid() ? testTarget : null;
    }

    public void expireTraining() {
        if (state == GameState.PLAYING) {
            endGame(null);
        } else if (state == GameState.WAITING || state == GameState.STARTING) {
            if (currentTask != null) currentTask.cancel();
            state = GameState.ENDING;
            updateInstanceStatus(ServerInstance.Status.GAME_ENDING);
            if (instanceId != null) io.run(() -> plugin.getRedisManager().requestGameReturn(instanceId, true));
        }
    }

    private void spawnTestTarget() {
        testTarget = testTargetSpawn.getWorld().spawn(testTargetSpawn, org.bukkit.entity.Pig.class, target -> {
            target.setAI(false);
            target.setPersistent(false);
            target.setRemoveWhenFarAway(false);
        });
    }

    private void removeTestTarget() {
        if (testTarget == null) return;
        testTarget.remove();
        testTarget = null;
    }

    private void cancelReconnectTasks() {
        reconnectTasks.values().forEach(BukkitTask::cancel);
        reconnectTasks.clear();
        teamForfeitTasks.values().forEach(BukkitTask::cancel);
        teamForfeitTasks.clear();
    }

    private UUID parseHostUuid(String value) {
        if (value == null || value.isBlank()) return NO_HOST;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning(MessageStyle.log("sw", "GAME", "<yellow>HOST_UUID invalide : '" + value + "'. Mode sans hôte activé."));
            return NO_HOST;
        }
    }

    /** Removes velocity inherited from the waiting room and any pending fall damage. */
    public void clearMomentum(Player player) {
        player.setVelocity(new org.bukkit.util.Vector());
        player.setFallDistance(0);
    }

    private void restoreCombatAttributes(Player player) {
        var attackSpeed = player.getAttribute(Attribute.ATTACK_SPEED);
        if (attackSpeed != null) attackSpeed.setBaseValue(4.0);
    }
}
