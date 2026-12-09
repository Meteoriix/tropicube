package fr.tropicube.fallenkingdoms.map;

import fr.tropicube.fallenkingdoms.game.KitCatalog;
import fr.tropicube.fallenkingdoms.game.GameState;
import fr.tropicube.fallenkingdoms.config.ConvoySettings;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BundledMapCatalogTest {
    @Test void bundledConfigurationContainsAPlayableGenericMapAndFiveKits() throws Exception {
        try (var input = getClass().getResourceAsStream("/config.yml")) {
            var config = YamlConfiguration.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
            MapCatalog catalog = MapCatalog.load(config);
            assertEquals("cactus", catalog.select("cactus").id());
            assertEquals(5, catalog.select("cactus").bases().size());
            assertEquals(5, catalog.select("cactus").layouts().get(2).size());
            assertEquals(10, catalog.select("cactus").lootChests().size());
            assertEquals(-698.0, catalog.select("cactus").lootChests().stream()
                    .filter(chest -> chest.id().equals("coffre-10"))
                    .findFirst().orElseThrow().position().x());
            assertEquals(-712.0, catalog.select("cactus").lobby().x());
            assertEquals(59.0, catalog.select("cactus").lobby().y());
            assertEquals(5, KitCatalog.load(config).definitions().size());
            assertEquals(6, KitCatalog.load(config).definitions().get("alchemist").items().size());
            assertEquals(9,KitCatalog.load(config).definitions().get("enchanter").items().size());
            assertTrue(config.getBoolean("game.auto-start"));
        }
    }

    @Test void convoySitesUseExistingLootLandmarksAndThePilotIsDisabledByDefault() throws Exception {
        try (var input = getClass().getResourceAsStream("/config.yml")) {
            var config = YamlConfiguration.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
            var map = MapCatalog.load(config).select("cactus");
            assertEquals("coffre-10", map.convoySite(GameState.PVP).id());
            assertEquals("coffre-3", map.convoySite(GameState.ASSAULT).id());
            assertNull(map.convoySite(GameState.SUDDEN_DEATH));
            assertEquals(new ConvoySettings(false, 60, 2), ConvoySettings.load(config));
            config.set("locations.maps.cactus.convoy-sites.pvp", "unknown");
            assertThrows(IllegalArgumentException.class, () -> MapCatalog.load(config));
            config.set("locations.maps.cactus.convoy-sites", null);
            assertNull(MapCatalog.load(config).select("cactus").convoySite(GameState.PVP));
            config.set("experimental.convoy.reward-tnt", 0);
            assertThrows(IllegalArgumentException.class, () -> ConvoySettings.load(config));
        }
    }

    @Test void dockerWorldContainsCurrentPaperMetadata() throws Exception {
        Path world = repositoryRoot().resolve(Path.of("dockerfiles", "worlds", "fallenkingdoms"));
        for (Path relative : java.util.List.of(
                Path.of("dimensions", "minecraft", "overworld", "data", "minecraft", "world_gen_settings.dat"),
                Path.of("dimensions", "minecraft", "overworld", "data", "paper", "metadata.dat"),
                Path.of("dimensions", "minecraft", "overworld", "data", "paper", "level_overrides.dat"))) {
            Path metadata = world.resolve(relative);
            assertTrue(Files.isRegularFile(metadata) && Files.size(metadata) > 0,
                    "Métadonnée Paper 26.3 absente: " + relative);
        }
    }

    @Test void dockerMapAndBalanceConfigurationMatchesTheEmbeddedResource() throws Exception {
        var resource = getClass().getResourceAsStream("/config.yml");
        assertNotNull(resource);
        var embedded = YamlConfiguration.loadConfiguration(new InputStreamReader(resource, StandardCharsets.UTF_8));
        Path directory = repositoryRoot();
        Path relative = Path.of("dockerfiles", "configs", "TropicubeFallenKingdoms", "config.yml");
        var deployed = YamlConfiguration.loadConfiguration(directory.resolve(relative).toFile());
        for (String path : java.util.List.of("world-cycle.day-duration-seconds",
                "world-cycle.night-duration-seconds", "spawns.natural-hostile-night-retention",
                "drops.flint-base-chance", "drops.creeper-gunpowder-multiplier",
                "protections.enemy-base-barrier.render-interval-ticks", "locations.lobby.x",
                "locations.lobby.y", "locations.lobby.z", "progressive-loot.rolls-per-chest",
                "locations.maps.cactus.loot-chests.coffre-10.x",
                "locations.maps.cactus.convoy-sites.pvp", "locations.maps.cactus.convoy-sites.assault",
                "experimental.convoy.enabled", "experimental.convoy.duration-seconds", "experimental.convoy.reward-tnt")) {
            assertEquals(embedded.get(path), deployed.get(path), path);
        }
        assertEquals(embedded.getStringList("locations.maps.cactus.layouts.2"),
                deployed.getStringList("locations.maps.cactus.layouts.2"));
    }

    private static Path repositoryRoot() {
        Path directory = Path.of("").toAbsolutePath();
        Path marker = Path.of("dockerfiles", "Dockerfile.fallenkingdoms");
        while (directory != null && !Files.isRegularFile(directory.resolve(marker))) directory = directory.getParent();
        assertNotNull(directory, "Racine du dépôt introuvable");
        return directory;
    }
}
