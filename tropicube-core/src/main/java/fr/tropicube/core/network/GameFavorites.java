package fr.tropicube.core.network;

import fr.tropicube.core.managers.DatabaseManager;
import fr.tropicube.docker.model.InstanceMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Persistent shortcuts to game modes. Availability is resolved independently by the lobby. */
public final class GameFavorites {
    public record Mode(String gameType, InstanceMode mode) {
        public Mode {
            gameType = gameType.toUpperCase(Locale.ROOT);
            if (!gameType.matches("[A-Z0-9_-]{1,64}") || !(mode == InstanceMode.QUICK_PLAY || mode.isRanked())) {
                throw new IllegalArgumentException("Invalid favorite game mode");
            }
        }
    }

    public record Page(List<Mode> modes, boolean hasNext) {
        public Page { modes = List.copyOf(modes); }
    }

    private final DatabaseManager database;

    public GameFavorites(DatabaseManager database) {
        this.database = database;
    }

    /** Lists the player's saved modes, including modes no longer published by the proxy. */
    public CompletableFuture<Page> page(UUID playerId, int page, int size) {
        if (page < 0 || size < 1 || size > 36) throw new IllegalArgumentException("Invalid favorites page");
        return database.supplyAsync(() -> {
            try (var connection = database.getConnection();
                 var statement = connection.prepareStatement("""
                         SELECT game_type, game_mode FROM tropicube_game_favorites
                         WHERE player_uuid = ? ORDER BY game_type, game_mode LIMIT ? OFFSET ?
                         """)) {
                statement.setQueryTimeout(5);
                statement.setString(1, playerId.toString());
                statement.setInt(2, size + 1);
                statement.setLong(3, (long) page * size);
                try (var rows = statement.executeQuery()) {
                    List<Mode> modes = new ArrayList<>();
                    while (modes.size() < size && rows.next()) {
                        modes.add(new Mode(rows.getString(1), InstanceMode.valueOf(rows.getString(2))));
                    }
                    return new Page(modes, rows.next());
                }
            }
        });
    }

    /** Resolves the selected state for every mode on one game sheet. */
    public CompletableFuture<List<Mode>> forGame(UUID playerId, String gameType) {
        return database.supplyAsync(() -> {
            try (var connection = database.getConnection();
                 var statement = connection.prepareStatement("""
                         SELECT game_mode FROM tropicube_game_favorites
                         WHERE player_uuid = ? AND game_type = ? ORDER BY game_mode
                         """)) {
                statement.setQueryTimeout(5);
                statement.setString(1, playerId.toString());
                statement.setString(2, gameType);
                try (var rows = statement.executeQuery()) {
                    List<Mode> modes = new ArrayList<>();
                    while (rows.next()) modes.add(new Mode(gameType, InstanceMode.valueOf(rows.getString(1))));
                    return List.copyOf(modes);
                }
            }
        });
    }

    /** Sets the requested state explicitly so a repeated request has the same effect. */
    public CompletableFuture<Void> set(UUID playerId, Mode favorite, boolean saved) {
        String sql = saved ? """
                INSERT INTO tropicube_game_favorites (player_uuid, game_type, game_mode) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE game_mode = game_mode
                """ : """
                DELETE FROM tropicube_game_favorites WHERE player_uuid = ? AND game_type = ? AND game_mode = ?
                """;
        return database.supplyAsync(() -> {
            try (var connection = database.getConnection();
                 var statement = connection.prepareStatement(sql)) {
                statement.setQueryTimeout(5);
                statement.setString(1, playerId.toString());
                statement.setString(2, favorite.gameType());
                statement.setString(3, favorite.mode().name());
                statement.executeUpdate();
            }
            return null;
        });
    }
}
