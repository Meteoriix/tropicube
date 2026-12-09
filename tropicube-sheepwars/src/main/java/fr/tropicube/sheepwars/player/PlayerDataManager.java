package fr.tropicube.sheepwars.player;

import fr.tropicube.core.util.MessageStyle;
import fr.tropicube.core.managers.DatabaseManager;
import fr.tropicube.sheepwars.TropicubeSheepwars;
import fr.tropicube.sheepwars.competitive.SheepWarsMode;
import org.bukkit.entity.Player;

import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/** Loads and saves persisted SheepWars statistics in MySQL. */
public class PlayerDataManager {

    public record SheepwarsPlayerProfile(UUID uuid, String username, PlayerKit kit) {}

    private final TropicubeSheepwars plugin;
    private final DatabaseManager db;
    private final boolean persistPreferences;
    private final Map<UUID, SheepwarsPlayerProfile> profileCache = new ConcurrentHashMap<>();
    private final Map<UUID, HotbarLayout> layoutCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> loadTokens = new ConcurrentHashMap<>();
    private final AtomicLong tokenSequence = new AtomicLong();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final ExecutorService layoutSaveExecutor = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("sheepwars-hotbar-save").factory());

    public PlayerDataManager(TropicubeSheepwars plugin, DatabaseManager db) {
        this.plugin = plugin;
        this.db = db;
        this.persistPreferences = plugin.getGameManager().getMode() != SheepWarsMode.TEST;
    }

    public CompletableFuture<SheepwarsPlayerProfile> loadPlayer(Player player) {
        UUID uuid = player.getUniqueId();
        String username = player.getName();
        long token = tokenSequence.incrementAndGet();
        loadTokens.put(uuid, token);
        return CompletableFuture.supplyAsync(() -> {
            try (Connection conn = db.getConnection();
                 PreparedStatement stmt = conn.prepareStatement(
                         "SELECT playerKit FROM tropicube_sheepwars WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();

                PlayerKit kit = PlayerKit.NONE;
                if (rs.next()) {
                    try {
                        kit = PlayerKit.valueOf(rs.getString("playerKit"));
                    } catch (IllegalArgumentException | NullPointerException e) {
                        plugin.getLogger().warning(MessageStyle.log("sw", "DATA", "<yellow>Kit inconnu en base pour " + username + ", utilisation de NONE"));
                    }
                } else {
                    plugin.getLogger().info(MessageStyle.log("sw", "DATA", "<gray>Nouveau joueur : " + username));
                }

                SheepwarsPlayerProfile profile = new SheepwarsPlayerProfile(uuid, username, kit);
                cacheIfCurrent(uuid, token, profile);
                return profile;
            } catch (SQLException e) {
                plugin.getLogger().log(Level.SEVERE, MessageStyle.log("sw", "DATA", "<red>Erreur chargement joueur " + username), e);
                SheepwarsPlayerProfile fallback = new SheepwarsPlayerProfile(uuid, username, PlayerKit.NONE);
                cacheIfCurrent(uuid, token, fallback);
                return fallback;
            }
        }, executor);
    }

    private void cacheIfCurrent(UUID uuid, long token, SheepwarsPlayerProfile profile) {
        if (loadTokens.getOrDefault(uuid, -1L) == token) profileCache.put(uuid, profile);
    }

    public void unloadPlayer(UUID uuid) {
        loadTokens.remove(uuid);
        layoutCache.remove(uuid);
        SheepwarsPlayerProfile profile = profileCache.remove(uuid);
        if (profile != null) saveKit(profile);
    }

    /** Updates the in-memory kit and persists to the database. */
    public void updateKit(UUID uuid, PlayerKit kit) {
        SheepwarsPlayerProfile current = profileCache.get(uuid);
        if (current == null) return;
        SheepwarsPlayerProfile updated = new SheepwarsPlayerProfile(current.uuid(), current.username(), kit);
        profileCache.put(uuid, updated);
        saveKit(updated);
    }

    /** Persists a profile to the database asynchronously (upsert). */
    public void saveKit(SheepwarsPlayerProfile profile) {
        if (!persistPreferences) return;
        CompletableFuture.runAsync(() -> persistKit(profile), executor)
                .exceptionally(error -> {
                    plugin.getLogger().log(Level.SEVERE, MessageStyle.log("sw", "DATA", "<red>Erreur sauvegarde joueur " + profile.username()), error);
                    return null;
                });
    }

    private void persistKit(SheepwarsPlayerProfile profile) {
        db.executeUpdate(
            "INSERT INTO tropicube_sheepwars (uuid, username, playerKit) VALUES (?, ?, ?) " +
            "ON DUPLICATE KEY UPDATE username = VALUES(username), playerKit = VALUES(playerKit)",
            profile.uuid().toString(), profile.username(), profile.kit().name()
        );
    }

    /** Returns the cached kit for the player, or NONE if not loaded. */
    public PlayerKit getKit(UUID uuid) {
        SheepwarsPlayerProfile profile = profileCache.get(uuid);
        return profile != null ? profile.kit() : PlayerKit.NONE;
    }

    /** Loads the durable combat layout without blocking the Paper thread. */
    public CompletableFuture<HotbarLayout> loadLayout(UUID uuid) {
        return CompletableFuture.supplyAsync(() -> {
            HotbarLayout layout = HotbarLayout.DEFAULT;
            try (Connection connection = db.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT sword_slot, bow_slot, arrow_slot, sheep_slot "
                                 + "FROM tropicube_sheepwars_hotbar_preferences WHERE player_uuid = ?")) {
                statement.setString(1, uuid.toString());
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next()) {
                        try {
                            layout = new HotbarLayout(result.getInt(1), result.getInt(2),
                                    result.getInt(3), result.getInt(4));
                        } catch (IllegalArgumentException invalid) {
                            plugin.getLogger().warning(MessageStyle.log("sw", "DATA",
                                    "<yellow>Barre SheepWars invalide pour " + uuid + ", valeurs par défaut utilisées"));
                        }
                    }
                }
            } catch (SQLException error) {
                plugin.getLogger().log(Level.WARNING,
                        MessageStyle.log("sw", "DATA", "<yellow>Lecture de la barre SheepWars impossible pour " + uuid), error);
                notifyPreferenceFailure(uuid);
            }
            if (loadTokens.containsKey(uuid)) layoutCache.put(uuid, layout);
            return layout;
        }, executor);
    }

    public HotbarLayout getLayout(UUID uuid) {
        return layoutCache.getOrDefault(uuid, HotbarLayout.DEFAULT);
    }

    /** Saves a validated choice asynchronously; the cache applies it immediately. */
    public void updateLayout(UUID uuid, HotbarLayout layout) {
        layoutCache.put(uuid, layout);
        if (!persistPreferences) return;
        CompletableFuture.runAsync(() -> db.executeUpdate(
                "INSERT INTO tropicube_sheepwars_hotbar_preferences "
                        + "(player_uuid, sword_slot, bow_slot, arrow_slot, sheep_slot) VALUES (?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE sword_slot=VALUES(sword_slot), bow_slot=VALUES(bow_slot), "
                        + "arrow_slot=VALUES(arrow_slot), sheep_slot=VALUES(sheep_slot)",
                uuid.toString(), layout.swordSlot(), layout.bowSlot(), layout.arrowSlot(), layout.sheepSlot()), layoutSaveExecutor)
                .exceptionally(error -> {
                    plugin.getLogger().log(Level.SEVERE,
                            MessageStyle.log("sw", "DATA", "<red>Sauvegarde de la barre SheepWars impossible pour " + uuid), error);
                    notifyPreferenceFailure(uuid);
                    return null;
                });
    }

    private void notifyPreferenceFailure(UUID uuid) {
        if (!plugin.isEnabled()) return;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            Player player = plugin.getServer().getPlayer(uuid);
            if (player != null) player.sendMessage(fr.tropicube.sheepwars.util.LangHelper.component(
                    player, "sw.hotbar-save-failed"));
        });
    }

    public void close() {
        loadTokens.clear();
        layoutCache.clear();
        layoutSaveExecutor.shutdown();
        if (persistPreferences) profileCache.values().forEach(profile -> executor.execute(() -> persistKit(profile)));
        profileCache.clear();
        executor.shutdown();
        try {
            if (!layoutSaveExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                plugin.getLogger().warning(MessageStyle.log("sw", "DATA", "<yellow>Sauvegarde de barre inachevée à l'arrêt"));
                layoutSaveExecutor.shutdownNow();
            }
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                plugin.getLogger().warning(MessageStyle.log("sw", "DATA", "<yellow>Certaines sauvegardes joueur n'ont pas terminé avant l'arrêt."));
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            layoutSaveExecutor.shutdownNow();
            executor.shutdownNow();
        }
    }
}
