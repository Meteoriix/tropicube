package fr.tropicube.core.managers;

import fr.tropicube.core.network.GameFavorites;
import fr.tropicube.core.network.ProfileService;
import fr.tropicube.docker.model.InstanceMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Covers the match and favorite queries on the disposable MySQL database. */
@EnabledIfEnvironmentVariable(named = "TROPICUBE_TEST_MYSQL_URL", matches = ".+")
class PlayerGameMenusIntegrationTest {
    @Test
    void favoriteWritesAreIdempotentAndPlayerScoped() throws Exception {
        var database = integrationDatabase();
        UUID playerId = UUID.randomUUID();
        var quick = new GameFavorites.Mode("sheepwars", InstanceMode.QUICK_PLAY);
        var ranked = new GameFavorites.Mode("SHEEPWARS", InstanceMode.RANKED_4V4);
        try {
            prepareSchema(database);
            database.executeUpdate("""
                    INSERT INTO tropicube_players (uuid, username, first_join, last_join) VALUES (?, ?, 0, 0)
                    """, playerId.toString(), playerId.toString().substring(0, 12));
            var favorites = new GameFavorites(database);
            var save = favorites.set(playerId, quick, true);
            favorites.set(playerId, quick, true).get(5, TimeUnit.SECONDS);
            save.get(5, TimeUnit.SECONDS);
            favorites.set(playerId, ranked, true).get(5, TimeUnit.SECONDS);

            var afterReconnect = new GameFavorites(database);
            var first = afterReconnect.page(playerId, 0, 1).get(5, TimeUnit.SECONDS);
            assertEquals(List.of(quick), first.modes());
            assertTrue(first.hasNext());
            var second = afterReconnect.page(playerId, 1, 1).get(5, TimeUnit.SECONDS);
            assertEquals(List.of(ranked), second.modes());
            assertFalse(second.hasNext());
            assertTrue(afterReconnect.page(UUID.randomUUID(), 0, 5).get(5, TimeUnit.SECONDS).modes().isEmpty());

            afterReconnect.set(playerId, ranked, false).get(5, TimeUnit.SECONDS);
            afterReconnect.set(playerId, ranked, false).get(5, TimeUnit.SECONDS);
            assertEquals(List.of(quick), afterReconnect.forGame(playerId, "SHEEPWARS").get(5, TimeUnit.SECONDS));
            database.executeUpdate("DELETE FROM tropicube_players WHERE uuid = ?", playerId.toString());
            assertTrue(afterReconnect.page(playerId, 0, 5).get(5, TimeUnit.SECONDS).modes().isEmpty());
        } finally {
            database.executeUpdate("DELETE FROM tropicube_players WHERE uuid = ?", playerId.toString());
            database.close();
        }
    }

    @Test
    void personalHistoryPaginatesRatedAndOlderUnratedResults() throws Exception {
        var database = integrationDatabase();
        UUID playerId = UUID.randomUUID();
        UUID rated = UUID.randomUUID();
        UUID unrated = UUID.randomUUID();
        UUID loss = UUID.randomUUID();
        try {
            prepareSchema(database);
            insertMatch(database, rated, playerId, "RANKED_4V4", "RED", 3000, 1498.6, 1510.8);
            insertMatch(database, unrated, playerId, "QUICK_PLAY", null, 2000, null, null);
            insertMatch(database, loss, playerId, "CUSTOM", "BLUE", 1000, null, null);

            var profiles = new ProfileService(database, null);
            var first = profiles.recentSheepWarsMatches(playerId, 0, 1).get(5, TimeUnit.SECONDS);
            assertEquals(List.of(new ProfileService.SheepWarsMatch(
                    "RANKED_4V4", ProfileService.MatchOutcome.WIN, 3000, 12L)), first.matches());
            assertTrue(first.hasNext());

            var rest = profiles.recentSheepWarsMatches(playerId, 1, 1).get(5, TimeUnit.SECONDS);
            assertEquals(ProfileService.MatchOutcome.DRAW, rest.matches().getFirst().outcome());
            assertNull(rest.matches().getFirst().ratingChange());
            assertTrue(rest.hasNext());
            var last = profiles.recentSheepWarsMatches(playerId, 2, 1).get(5, TimeUnit.SECONDS);
            assertEquals(ProfileService.MatchOutcome.LOSS, last.matches().getFirst().outcome());
            assertFalse(last.hasNext());
            assertTrue(profiles.recentSheepWarsMatches(UUID.randomUUID(), 0, 5)
                    .get(5, TimeUnit.SECONDS).matches().isEmpty());
        } finally {
            database.executeUpdate("DELETE FROM tropicube_sheepwars_matches WHERE id IN (?, ?, ?)",
                    rated.toString(), unrated.toString(), loss.toString());
            database.close();
        }
    }

    private static void insertMatch(DatabaseManager database, UUID match, UUID player, String mode,
                                    String winner, long end, Double before, Double after) throws SQLException {
        database.executeUpdate("""
                INSERT INTO tropicube_sheepwars_matches
                    (id, instance_id, mode, map_id, winning_team, started_at, ended_at, timeline_json)
                VALUES (?, ?, ?, 'test', ?, 0, ?, '[]')
                """, match.toString(), match.toString(), mode, winner, end);
        database.executeUpdate("""
                INSERT INTO tropicube_sheepwars_match_players
                    (match_id, player_uuid, team, kit, rating_before, rating_after)
                VALUES (?, ?, 'RED', 'test', ?, ?)
                """, match.toString(), player.toString(), before, after);
    }

    private static void prepareSchema(DatabaseManager database) throws SQLException {
        try (var connection = database.getConnection(); var statement = connection.createStatement()) {
            for (String schema : DatabaseSchema.baseStatements()) statement.execute(schema);
            new SchemaMigrationManager(ignored -> { }).migrate(connection);
        }
    }

    private static DatabaseManager integrationDatabase() {
        String url = System.getenv("TROPICUBE_TEST_MYSQL_URL");
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/tropicube_integration(?:[?].*)?"));
        return new DatabaseManager((key, fallback) -> fallback) {
            @Override
            public Connection getConnection() throws SQLException {
                return DriverManager.getConnection(url, "tropicube_test", "integration-only");
            }
        };
    }
}
