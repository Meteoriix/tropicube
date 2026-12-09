package fr.tropicube.sheepwars.player;

import fr.tropicube.core.managers.DatabaseManager;
import fr.tropicube.core.util.BackendIo;
import fr.tropicube.core.util.MessageStyle;
import fr.tropicube.sheepwars.TropicubeSheepwars;
import fr.tropicube.sheepwars.competitive.SheepWarsMode;
import fr.tropicube.sheepwars.util.LangHelper;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;

/** Caches preferences for each connection and orders SQL reads and writes within this instance. */
public class PlayerDataManager {
    private final TropicubeSheepwars plugin;
    private final DatabaseManager db;
    private final boolean persistPreferences;
    private final BackendIo io;
    // The Paper thread owns the map. A load can only fill the preferences of its own connection.
    private final Map<UUID, Preferences> sessions = new HashMap<>();

    public PlayerDataManager(TropicubeSheepwars plugin, DatabaseManager db) {
        this.plugin = plugin;
        this.db = db;
        persistPreferences = plugin.getGameManager().getMode() != SheepWarsMode.TEST;
        io = new BackendIo(plugin);
    }

    /** Loads the preferences for a new connection, allowing the game to use defaults on failure. */
    public CompletableFuture<Void> loadPlayer(Player player) {
        UUID uuid = player.getUniqueId();
        var preferences = new Preferences(player.getName());
        sessions.put(uuid, preferences);
        return io.submit(() -> {
            preferences.kit.compareAndSet(null, readKit(uuid));
            preferences.layout.compareAndSet(null, readLayout(uuid));
        }).exceptionally(error -> {
            logFailure("Chargement des préférences SheepWars impossible pour " + uuid, error);
            return null;
        });
    }

    private PlayerKit readKit(UUID uuid) {
        try (var connection = db.getConnection();
             var statement = connection.prepareStatement("SELECT playerKit FROM tropicube_sheepwars WHERE uuid = ?")) {
            statement.setString(1, uuid.toString());
            try (var result = statement.executeQuery()) {
                if (result.next()) {
                    String stored = result.getString(1);
                    if (stored != null) return PlayerKit.valueOf(stored);
                }
            }
        } catch (SQLException | IllegalArgumentException error) {
            logFailure("Lecture du kit SheepWars impossible pour " + uuid, error);
        }
        return PlayerKit.NONE;
    }

    private HotbarLayout readLayout(UUID uuid) {
        try (var connection = db.getConnection();
             var statement = connection.prepareStatement("""
                     SELECT sword_slot, bow_slot, arrow_slot, sheep_slot
                     FROM tropicube_sheepwars_hotbar_preferences WHERE player_uuid = ?
                     """)) {
            statement.setString(1, uuid.toString());
            try (var result = statement.executeQuery()) {
                if (result.next()) {
                    return new HotbarLayout(result.getInt(1), result.getInt(2), result.getInt(3), result.getInt(4));
                }
            }
        } catch (SQLException | IllegalArgumentException error) {
            logFailure("Lecture de la barre SheepWars impossible pour " + uuid, error);
        }
        return HotbarLayout.DEFAULT;
    }

    public void unloadPlayer(UUID uuid) {
        sessions.remove(uuid);
    }

    public PlayerKit getKit(UUID uuid) {
        Preferences preferences = sessions.get(uuid);
        PlayerKit kit = preferences == null ? null : preferences.kit.get();
        return kit == null ? PlayerKit.NONE : kit;
    }

    public HotbarLayout getLayout(UUID uuid) {
        Preferences preferences = sessions.get(uuid);
        HotbarLayout layout = preferences == null ? null : preferences.layout.get();
        return layout == null ? HotbarLayout.DEFAULT : layout;
    }

    /** Applies a kit choice immediately and persists it in the order received. */
    public void updateKit(UUID uuid, PlayerKit kit) {
        Preferences preferences = sessions.get(uuid);
        if (preferences == null) return;
        preferences.kit.set(kit);
        if (!persistPreferences) return;
        io.submit(() -> db.executeUpdate("""
                INSERT INTO tropicube_sheepwars (uuid, username, playerKit) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE username = VALUES(username), playerKit = VALUES(playerKit)
                """, uuid.toString(), preferences.username, kit.name())).exceptionally(error -> {
            logFailure("Sauvegarde du kit SheepWars impossible pour " + uuid, error);
            return null;
        });
    }

    /** Applies a validated layout immediately and persists it in the order received. */
    public void updateLayout(UUID uuid, HotbarLayout layout) {
        Preferences preferences = sessions.get(uuid);
        if (preferences == null) return;
        preferences.layout.set(layout);
        if (!persistPreferences) return;
        io.submit(() -> db.executeUpdate("""
                INSERT INTO tropicube_sheepwars_hotbar_preferences
                    (player_uuid, sword_slot, bow_slot, arrow_slot, sheep_slot) VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE sword_slot = VALUES(sword_slot), bow_slot = VALUES(bow_slot),
                    arrow_slot = VALUES(arrow_slot), sheep_slot = VALUES(sheep_slot)
                """, uuid.toString(), layout.swordSlot(), layout.bowSlot(), layout.arrowSlot(), layout.sheepSlot()))
                .exceptionally(error -> {
                    logFailure("Sauvegarde de la barre SheepWars impossible pour " + uuid, error);
                    notifyLayoutSaveFailure(uuid, preferences);
                    return null;
                });
    }

    private void notifyLayoutSaveFailure(UUID uuid, Preferences preferences) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (sessions.get(uuid) != preferences) return;
                Player player = plugin.getServer().getPlayer(uuid);
                if (player != null) player.sendMessage(LangHelper.component(player, "sw.hotbar-save-failed"));
            });
        } catch (IllegalPluginAccessException ignored) {
            // Paper disabled the plugin before the write finished.
        }
    }

    private void logFailure(String message, Throwable failure) {
        plugin.getLogger().log(Level.WARNING, MessageStyle.log("sw", "DATA", "<yellow>" + message), failure);
    }

    /** Clears the session cache on Paper and finishes accepted writes before Core closes SQL. */
    public void close() {
        sessions.clear();
        plugin.getCorePlugin().finishBackendIo(io, Duration.ofSeconds(5), plugin.getLogger());
    }

    private static final class Preferences {
        private final String username;
        private final AtomicReference<PlayerKit> kit = new AtomicReference<>();
        private final AtomicReference<HotbarLayout> layout = new AtomicReference<>();

        private Preferences(String username) {
            this.username = username;
        }
    }
}
