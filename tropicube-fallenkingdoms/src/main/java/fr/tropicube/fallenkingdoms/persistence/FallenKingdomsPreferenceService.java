package fr.tropicube.fallenkingdoms.persistence;

import fr.tropicube.core.managers.DatabaseManager;
import fr.tropicube.core.util.BackendIo;
import fr.tropicube.fallenkingdoms.game.KingdomId;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Asynchronous per-game preferences; runtime callbacks must return to the Paper scheduler before touching players. */
public final class FallenKingdomsPreferenceService {
    private final DatabaseManager database;
    private final BackendIo io;

    public FallenKingdomsPreferenceService(DatabaseManager database, BackendIo io) {
        this.database = database;
        this.io = io;
    }

    public CompletableFuture<Preference> load(UUID playerId) {
        return io.supply(() -> {
            try (var connection = database.getConnection();
                 var statement = connection.prepareStatement(
                         "SELECT kit_id, kingdom_id FROM tropicube_fallenkingdoms_preferences WHERE player_uuid=?")) {
                statement.setString(1, playerId.toString());
                try (var rows = statement.executeQuery()) {
                    if (!rows.next()) return new Preference(null, null);
                    String kingdom = rows.getString("kingdom_id");
                    return new Preference(rows.getString("kit_id"), kingdom == null ? null : KingdomId.valueOf(kingdom));
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Échec de lecture des préférences Fallen Kingdoms", failure);
            }
        });
    }

    /** Saves the selected fields. Null fields preserve their stored values. */
    public CompletableFuture<Void> save(UUID playerId, Preference preference) {
        return io.submit(() -> database.executeUpdate("""
                INSERT INTO tropicube_fallenkingdoms_preferences (player_uuid, kit_id, kingdom_id)
                VALUES (?, ?, ?) AS incoming
                ON DUPLICATE KEY UPDATE kit_id = COALESCE(incoming.kit_id, tropicube_fallenkingdoms_preferences.kit_id),
                    kingdom_id = COALESCE(incoming.kingdom_id, tropicube_fallenkingdoms_preferences.kingdom_id),
                    updated_at = CURRENT_TIMESTAMP
                """, playerId.toString(), preference.kitId(),
                preference.kingdom() == null ? null : preference.kingdom().name()));
    }

    public record Preference(String kitId, KingdomId kingdom) { }
}
