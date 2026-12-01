package fr.tropicube.core.managers;

import fr.tropicube.core.clan.ClanService;
import fr.tropicube.core.progression.MatchRewardOutbox;
import fr.tropicube.core.progression.MissionCatalog;
import fr.tropicube.core.progression.MissionService;
import fr.tropicube.core.progression.NetworkProgressionService;
import fr.tropicube.core.statistics.GameReturnReceipts;
import fr.tropicube.docker.client.RedisManager;
import fr.tropicube.docker.model.ServerInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

@EnabledIfEnvironmentVariable(named = "TROPICUBE_TEST_MYSQL_URL", matches = ".+")
class MatchRewardIntegrationTest {
    @Test
    void committedRewardIsRecoveredByAnotherWorkerAndAppliedOnlyOnce() throws Exception {
        var database = integrationDatabase();
        UUID playerId = UUID.randomUUID();
        try {
            try (var connection = database.getConnection()) {
                for (String schema : DatabaseSchema.baseStatements()) {
                    try (var statement = connection.createStatement()) {
                        statement.execute(schema);
                    }
                }
                new SchemaMigrationManager(ignored -> {}).migrate(connection);
                try (var insert = connection.prepareStatement("""
                        INSERT INTO tropicube_players (uuid, username, first_join, last_join)
                        VALUES (?, ?, 0, 0)
                        """)) {
                    insert.setString(1, playerId.toString());
                    insert.setString(2, playerId.toString().substring(0, 12));
                    insert.executeUpdate();
                }
                connection.setAutoCommit(false);
                MatchRewardOutbox.enqueue(connection, new MatchRewardOutbox.Reward(
                        UUID.randomUUID(), playerId, Instant.now(), 150, true, true, 2, 1, null, 0));
                connection.commit();
            }
            try (var resource = getClass().getResourceAsStream("/missions.yml")) {
                var progression = new NetworkProgressionService(null, database);
                var missions = new MissionService(null, database, MissionCatalog.load(resource));
                var clans = new ClanService(database, 50, 5, 5000);
                var first = new MatchRewardOutbox(database, progression, missions, clans, ignored -> {});
                var second = new MatchRewardOutbox(database, progression, missions, clans, ignored -> {});
                var drain = java.util.concurrent.CompletableFuture.allOf(first.drain(), second.drain());
                drain.get(10, TimeUnit.SECONDS);
                second.drain().get(10, TimeUnit.SECONDS);
                assertEquals(150, progression.get(playerId).get(5, TimeUnit.SECONDS).experience());
            }
        } finally {
            database.executeUpdate("DELETE FROM tropicube_players WHERE uuid = ?", playerId.toString());
            database.close();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "TROPICUBE_TEST_REDIS_PORT", matches = "[0-9]+")
    void committedReturnWaitsForPresentationThenRecoversAfterPaperStops() throws Exception {
        var database = integrationDatabase();
        int port = Integer.parseInt(System.getenv("TROPICUBE_TEST_REDIS_PORT"));
        var redis = new RedisManager("127.0.0.1", port, "integration-only");
        String instanceId = UUID.randomUUID().toString();
        UUID matchId = UUID.randomUUID();
        try {
            redis.initialize();
            var instance = new ServerInstance(instanceId, "sheepwars", "Test", 25600, false);
            instance.setServerType("SHEEPWARS");
            instance.setMaxPlayers(16);
            instance.setStatus(ServerInstance.Status.GAME_ENDING);
            redis.saveInstance(instance);
            String heartbeat = "health:backend:" + instanceId;
            redis.set(heartbeat, "healthy", 180);
            try (var connection = database.getConnection()) {
                for (String schema : DatabaseSchema.baseStatements()) {
                    try (var statement = connection.createStatement()) {
                        statement.execute(schema);
                    }
                }
                new SchemaMigrationManager(ignored -> {}).migrate(connection);
                connection.setAutoCommit(false);
                GameReturnReceipts.enqueue(connection, matchId, instanceId, 0);
                connection.commit();
            }
            var worker = new GameReturnReceipts(database, redis);
            worker.drain().get(10, TimeUnit.SECONDS);
            assertNull(redis.getGameReturn(instanceId));

            redis.delete(heartbeat);
            database.executeUpdate("UPDATE tropicube_game_return_receipts SET ready_after = 0 WHERE match_id = ?",
                    matchId.toString());
            worker.drain().get(10, TimeUnit.SECONDS);
            assertEquals("READY", redis.getGameReturn(instanceId));
            assertEquals(0, database.executeUpdate("DELETE FROM tropicube_game_return_receipts WHERE match_id = ?",
                    matchId.toString()));
            redis.removeInstance(instanceId, "SHEEPWARS");
            worker.drain().get(10, TimeUnit.SECONDS);
            assertNull(redis.getGameReturn(instanceId));
        } finally {
            redis.close();
            database.close();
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
