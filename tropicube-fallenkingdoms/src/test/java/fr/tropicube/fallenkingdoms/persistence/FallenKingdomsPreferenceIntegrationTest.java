package fr.tropicube.fallenkingdoms.persistence;

import fr.tropicube.core.managers.DatabaseManager;
import fr.tropicube.core.util.BackendIo;
import fr.tropicube.fallenkingdoms.game.KingdomId;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "TROPICUBE_TEST_MYSQL_URL", matches = ".+")
class FallenKingdomsPreferenceIntegrationTest {
    @Test
    void keepsTheLatestSelectionAndPreservesTheOtherField() throws Exception {
        String url = System.getenv("TROPICUBE_TEST_MYSQL_URL");
        assertTrue(url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/tropicube_integration(?:[?].*)?"),
                "Refuse a non-disposable database");
        var database = new DatabaseManager((key, fallback) -> fallback) {
            @Override
            public Connection getConnection() throws SQLException {
                return DriverManager.getConnection(url, "tropicube_test", "integration-only");
            }
        };
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("getName")) return "fk-preference-test";
                    throw new UnsupportedOperationException(method.getName());
                });
        UUID playerId = UUID.randomUUID();
        try (var io = new BackendIo(plugin)) {
            var repository = new FallenKingdomsPreferenceService(database, io);
            KingdomId kingdom = KingdomId.values()[0];
            var first = repository.save(playerId, new FallenKingdomsPreferenceService.Preference("first", null));
            var second = repository.save(playerId, new FallenKingdomsPreferenceService.Preference(null, kingdom));
            var third = repository.save(playerId, new FallenKingdomsPreferenceService.Preference("last", null));
            var read = repository.load(playerId);

            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
            third.get(10, TimeUnit.SECONDS);
            assertEquals(new FallenKingdomsPreferenceService.Preference("last", kingdom), read.get(10, TimeUnit.SECONDS));
        } finally {
            try {
                database.executeUpdate("DELETE FROM tropicube_fallenkingdoms_preferences WHERE player_uuid = ?", playerId.toString());
            } finally {
                database.close();
            }
        }
    }
}
