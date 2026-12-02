package fr.tropicube.core.ui;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Migrates unchanged former bundled translations while preserving editor customizations. */
final class BundledLanguageMigrations {
    private static final Map<String, List<ValueMigration>> MIGRATIONS = Map.of(
            "core/languages/fr.yml", List.of(
                    new ValueMigration("lobby.hotbar-servers-name", "<aqua>⚡ Sélecteur de serveur", "<green>⚡ Jeux"),
                    new ValueMigration("lobby.hotbar-servers-name", "<green>⚡ Jeux", "<dark_aqua>⚡ Jeux"),
                    new ValueMigration("lobby.type-lore-left-click", "<yellow>Clic gauche : choisir le type de partie",
                            "<green>▶ Clic gauche : file Quick Play."),
                    new ValueMigration("lobby.hint-game-selector",
                            "<tc><gray>Astuce : gauche Quick Play, droite Ranked, molette instances publiques.",
                            "<tc><gray>Ouvre un jeu pour voir ses modes, ses parties publiques et les actions de favoris."),
                    new ValueMigration("lobby.sw-rejoin-message",
                            "<tc><yellow>⚔ Ta partie SheepWars est toujours en cours ! <aqua><click:run_command:'/sw join'><bold><u>Revenir dans la partie</u></bold></click></aqua>",
                            "<tc><yellow>⚔ Ta partie SheepWars est toujours en cours ! <aqua><click:run_command:'/rejoin'><bold><u>Revenir dans la partie</u></bold></click></aqua>"),
                    new ValueMigration("cosmetics.help-play",
                            "<gray>Ouvre Jeux dans la hotbar, puis choisis un jeu.<br>Clic gauche : partie rapide. Clic droit : classé. Maj + clic gauche : parties publiques.",
                            "<gray>Ouvre Jeux dans la barre d’objets, puis choisis un jeu.<br>Sa fiche présente les modes disponibles, les parties publiques et les favoris."),
                    new ValueMigration("social.hotbar-name", "<aqua>☀ Social", "<green>☀ Social")),
            "core/languages/en.yml", List.of(
                    new ValueMigration("lobby.hotbar-servers-name", "<aqua>⚡ Server Selector", "<green>⚡ Games"),
                    new ValueMigration("lobby.hotbar-servers-name", "<green>⚡ Games", "<dark_aqua>⚡ Games"),
                    new ValueMigration("lobby.type-lore-left-click", "<yellow>Left click: choose a match type",
                            "<green>▶ Left click: Quick Play queue."),
                    new ValueMigration("lobby.hint-game-selector",
                            "<tc><gray>Tip: left Quick Play, right Ranked, middle public instances.",
                            "<tc><gray>Open a game to see its modes, public games and favorite actions."),
                    new ValueMigration("lobby.sw-rejoin-message",
                            "<tc><yellow>⚔ Your SheepWars game is still running! <aqua><click:run_command:'/sw join'><bold><u>Rejoin the game</u></bold></click></aqua>",
                            "<tc><yellow>⚔ Your SheepWars game is still running! <aqua><click:run_command:'/rejoin'><bold><u>Rejoin the game</u></bold></click></aqua>"),
                    new ValueMigration("cosmetics.help-play",
                            "<gray>Open Games in your hotbar, then choose a game.<br>Left click: quick play. Right click: ranked. Shift + left click: public matches.",
                            "<gray>Open Games in your hotbar and choose a game.<br>Its page shows available modes, public games and favorites."),
                    new ValueMigration("social.hotbar-name", "<aqua>☀ Social", "<green>☀ Social")),
            "core/languages/de.yml", List.of(
                    new ValueMigration("lobby.hotbar-servers-name", "<aqua>⚡ Serverauswahl", "<green>⚡ Spiele"),
                    new ValueMigration("lobby.hotbar-servers-name", "<green>⚡ Spiele", "<dark_aqua>⚡ Spiele"),
                    new ValueMigration("lobby.type-lore-left-click", "<yellow>Linksklick: Art der Partie wählen",
                            "<green>▶ Linksklick: Quick-Play-Warteschlange."),
                    new ValueMigration("lobby.hint-game-selector",
                            "<tc><gray>Tipp: links Quick Play, rechts Ranked, Mitte öffentliche Instanzen.",
                            "<tc><gray>Öffne ein Spiel, um seine Modi, öffentliche Spiele und Favoritenaktionen zu sehen."),
                    new ValueMigration("lobby.sw-rejoin-message",
                            "<tc><yellow>⚔ Dein SheepWars-Spiel läuft noch! <aqua><click:run_command:'/sw join'><bold><u>Zurück ins Spiel</u></bold></click></aqua>",
                            "<tc><yellow>⚔ Dein SheepWars-Spiel läuft noch! <aqua><click:run_command:'/rejoin'><bold><u>Zurück ins Spiel</u></bold></click></aqua>"),
                    new ValueMigration("cosmetics.help-play",
                            "<gray>Öffne Spiele in der Schnellleiste und wähle ein Spiel.<br>Linksklick: Schnellspiel. Rechtsklick: Rangliste. Umschalt + Linksklick: öffentliche Partien.",
                            "<gray>Öffne Spiele in deiner Schnellleiste und wähle ein Spiel.<br>Die Spielübersicht zeigt verfügbare Modi, öffentliche Spiele und Favoriten."),
                    new ValueMigration("social.hotbar-name", "<aqua>☀ Sozial", "<green>☀ Sozial")),
            "core/languages/es.yml", List.of(
                    new ValueMigration("lobby.hotbar-servers-name", "<aqua>⚡ Selector de servidor", "<green>⚡ Juegos"),
                    new ValueMigration("lobby.hotbar-servers-name", "<green>⚡ Juegos", "<dark_aqua>⚡ Juegos"),
                    new ValueMigration("lobby.type-lore-left-click", "<yellow>Clic izquierdo: elegir el tipo de partida",
                            "<green>▶ Clic izquierdo: cola Quick Play."),
                    new ValueMigration("lobby.hint-game-selector",
                            "<tc><gray>Consejo: izquierda Quick Play, derecha Ranked, central instancias públicas.",
                            "<tc><gray>Abre un juego para ver sus modos, las partidas públicas y las acciones de favoritos."),
                    new ValueMigration("lobby.sw-rejoin-message",
                            "<tc><yellow>⚔ ¡Tu partida de SheepWars sigue en curso! <aqua><click:run_command:'/sw join'><bold><u>Volver a la partida</u></bold></click></aqua>",
                            "<tc><yellow>⚔ ¡Tu partida de SheepWars sigue en curso! <aqua><click:run_command:'/rejoin'><bold><u>Volver a la partida</u></bold></click></aqua>"),
                    new ValueMigration("cosmetics.help-play",
                            "<gray>Abre Juegos en la barra y elige un juego.<br>Clic izquierdo: partida rápida. Clic derecho: clasificatoria. Mayús + clic izquierdo: partidas públicas.",
                            "<gray>Abre Juegos en la barra rápida y elige un juego.<br>Su ficha muestra los modos disponibles, las partidas públicas y los favoritos."),
                    new ValueMigration("social.hotbar-name", "<aqua>☀ Social", "<green>☀ Social")));

    private BundledLanguageMigrations() {}

    static void apply(Plugin plugin, String id, String resource, Path file) throws IOException {
        List<ValueMigration> migrations = MIGRATIONS.get(id);
        if (migrations == null) return;

        migrations = new ArrayList<>(migrations);
        addMenuTextMigrations(plugin, resource, migrations);
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        String normalized = Files.readString(file, StandardCharsets.UTF_8)
                .replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>(List.of(normalized.split("\n", -1)));
        boolean changed = false;
        for (ValueMigration migration : migrations) {
            if (!Objects.equals(migration.previousValue(), yaml.getString(migration.path()))) continue;
            int line = findScalarLine(lines, migration.path());
            if (line < 0) continue;
            replaceScalar(lines, line, migration.currentValue());
            yaml.set(migration.path(), migration.currentValue());
            changed = true;
        }
        if (changed) Files.writeString(file, String.join("\n", lines), StandardCharsets.UTF_8);
    }

    private static void addMenuTextMigrations(Plugin plugin, String resource, List<ValueMigration> migrations)
            throws IOException {
        String locale = resource.substring("languages/".length(), resource.length() - ".yml".length());
        try (var previous = new InputStreamReader(plugin.getResource("migrations/menu-text-defaults.yml"),
                     StandardCharsets.UTF_8);
             var current = new InputStreamReader(plugin.getResource(resource), StandardCharsets.UTF_8)) {
            var oldValues = YamlConfiguration.loadConfiguration(previous).getConfigurationSection(locale);
            var defaults = YamlConfiguration.loadConfiguration(current);
            for (String key : oldValues.getKeys(true)) {
                if (!oldValues.isString(key)) continue;
                String replacement = defaults.getString(key);
                if (replacement != null) {
                    migrations.add(new ValueMigration(key, oldValues.getString(key), replacement));
                }
            }
        }
    }

    private static int findScalarLine(List<String> lines, String path) {
        String[] keys = path.split("\\.");
        String section = null;
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int indentation = line.length() - line.stripLeading().length();
            String trimmed = line.substring(indentation);
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            String key = trimmed.substring(0, colon).trim();
            if (indentation == 0) section = key;
            else if (indentation == 2 && keys.length == 2 && keys[0].equals(section) && keys[1].equals(key)) return index;
        }
        return -1;
    }

    private static void replaceScalar(List<String> lines, int index, String value) {
        String line = lines.get(index);
        int colon = line.indexOf(':');
        int comment = findComment(line, colon + 1);
        String suffix = comment < 0 ? "" : " " + line.substring(comment).stripLeading();
        String encoded = value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t");
        lines.set(index, line.substring(0, colon + 1) + " \"" + encoded + "\"" + suffix);
        // SnakeYAML can wrap a localized scalar onto lines indented below the key.
        int indentation = line.length() - line.stripLeading().length();
        int end = index + 1;
        for (int candidate = end; candidate < lines.size(); candidate++) {
            String next = lines.get(candidate);
            String trimmed = next.stripLeading();
            if (trimmed.isEmpty()) continue;
            if (next.length() - trimmed.length() <= indentation || trimmed.startsWith("#")) break;
            end = candidate + 1;
        }
        lines.subList(index + 1, end).clear();
    }

    private static int findComment(String line, int start) {
        boolean quoted = false;
        boolean escaped = false;
        for (int index = start; index < line.length(); index++) {
            char character = line.charAt(index);
            if (escaped) escaped = false;
            else if (character == '\\' && quoted) escaped = true;
            else if (character == '"') quoted = !quoted;
            else if (character == '#' && !quoted) return index;
        }
        return -1;
    }

    private record ValueMigration(String path, String previousValue, String currentValue) {}
}
