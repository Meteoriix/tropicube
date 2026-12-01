package fr.tropicube.core.util;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Merges the new keys of an embedded resource with the file on disk,
 * without changing configured scalar values or removing user comments.
 * <p>
 * {@code YamlConfiguration} detects missing paths, then inserts
 * text returns them to their section while retaining the formatting. An inline
 * empty mapping is expanded when the defaults add children below that path.
 */
public final class ConfigUpdater {

    private ConfigUpdater() {}

    /** Renames or removes a legacy root section while preserving configured values and comments. */
    public static void migrateRootSection(File diskFile, String legacyName, String currentName) throws IOException {
        if (!diskFile.exists() || legacyName.equals(currentName)) return;
        String raw = Files.readString(diskFile.toPath(), StandardCharsets.UTF_8)
                .replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>(Arrays.asList(raw.split("\n", -1)));
        int legacyStart = findSectionStart(lines, legacyName);
        if (legacyStart < 0) return;
        int legacyEnd = findRootSectionEnd(lines, legacyStart);
        int currentStart = findSectionStart(lines, currentName);
        if (currentStart < 0) {
            String line = lines.get(legacyStart);
            lines.set(legacyStart, currentName + line.substring(legacyName.length()));
        } else {
            lines.subList(legacyStart, legacyEnd).clear();
        }
        String migrated = String.join("\n", lines);
        loadYaml(raw, diskFile.toString());
        loadYaml(migrated, diskFile.toString());
        replaceFile(diskFile.toPath(), migrated);
    }

    /**
     * Adds resource keys missing from {@code diskFile}.
     * Existing configured values are preserved. An inline empty mapping such as
     * {@code buttons: {}} may be expanded to {@code buttons:} before children are
     * inserted, because keeping both forms would produce invalid YAML.
     *
     * @param plugin resource owner plugin
     * @param resourcePath path inside the JAR, for example {@code languages/fr.yml}
     * @param diskFile file to update on disk
     */
    public static void update(Plugin plugin, String resourcePath, File diskFile) throws IOException {
        if (!diskFile.exists()) return;

        String defaultsText;
        try (InputStream stream = plugin.getResource(resourcePath)) {
            if (stream == null) return;
            defaultsText = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        String diskText = Files.readString(diskFile.toPath(), StandardCharsets.UTF_8);
        String merged = merge(defaultsText, diskText, diskFile.toString());
        if (!merged.equals(diskText)) {
            replaceFile(diskFile.toPath(), merged);
            plugin.getLogger().info(MessageStyle.log("tc", "CONFIG",
                    "<gray>" + diskFile.getName() + " mis à jour avec succès."));
        }
    }

    static String merge(String defaultsText, String diskText, String path) throws IOException {
        YamlConfiguration defaults = loadYaml(defaultsText, "ressource embarquée de " + path);
        YamlConfiguration disk = loadYaml(diskText, path);

        // Lists the sheets present by default but absent from the disk.
        List<String> missing = new ArrayList<>();
        for (String key : defaults.getKeys(true)) {
            if (disk.isSet(key) && !sameType(defaults.get(key), disk.get(key))) {
                throw new IOException(path + " : type incompatible pour " + key);
            }
            if (!defaults.isConfigurationSection(key) && !disk.isSet(key)) {
                missing.add(key);
            }
        }
        if (missing.isEmpty()) return diskText;

        // Work on raw text to preserve comments and key order.
        String diskRaw = diskText.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines   = new ArrayList<>(Arrays.asList(diskRaw.split("\n", -1)));
        List<String> defLines = Arrays.asList(defaultsText.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1));

        // Groups keys by section; a key without a point is a root scalar.
        Map<String, List<String>> bySection = new LinkedHashMap<>();
        for (String key : missing) {
            int dot = key.indexOf('.');
            String section = dot == -1 ? "\0" + key : key.substring(0, dot);
            bySection.computeIfAbsent(section, k -> new ArrayList<>()).add(key);
        }

        // Prepare the inserts, then apply them from bottom to top.
        List<int[]> insertIndices = new ArrayList<>();
        List<List<String>> insertBlocks = new ArrayList<>();
        Set<String> insertedDeepPaths = new HashSet<>();

        for (Map.Entry<String, List<String>> entry : bySection.entrySet()) {
            String section   = entry.getKey();
            List<String> keys = entry.getValue();

            boolean topLevelScalar = section.startsWith("\0");
            String realSection     = topLevelScalar ? section.substring(1) : section;

            if (topLevelScalar || !disk.isConfigurationSection(realSection)) {
                // Adds an entirely missing section or root value to the end of the file.
                String block = topLevelScalar
                        ? extractTopLevelKeyBlock(defLines, realSection)
                        : extractSectionBlock(defLines, realSection);
                if (block.isEmpty()) continue;

                List<String> blockLines = new ArrayList<>();
                // Adds a separator only if the file does not already have one.
                if (!lines.isEmpty() && !lines.get(lines.size() - 1).isBlank()) {
                    blockLines.add("");
                }
                blockLines.addAll(Arrays.asList(block.split("\n", -1)));
                insertIndices.add(new int[]{lines.size(), insertBlocks.size()});
                insertBlocks.add(blockLines);
            } else {
                // Inserts subkeys after the last content of their section.
                expandInlineEmptyMapping(lines, realSection);
                int insertAt = findSectionInsertPoint(lines, realSection);
                List<String> blockLines = new ArrayList<>();
                for (String fullKey : keys) {
                    int dot = fullKey.indexOf('.');
                    String subKey = dot == -1 ? fullKey : fullKey.substring(dot + 1);
                    if (subKey.contains(".")) {
                        String blockPath = fullKey;
                        String parentPath = parentPath(blockPath);
                        while (!parentPath.isEmpty() && !disk.isConfigurationSection(parentPath)) {
                            blockPath = parentPath;
                            parentPath = parentPath(blockPath);
                        }
                        if (parentPath.isEmpty() || !insertedDeepPaths.add(blockPath)) continue;
                        String keyText = extractPathBlock(defLines, blockPath);
                        if (!keyText.isEmpty()) {
                            expandInlineEmptyMapping(lines, parentPath);
                            int deepInsertAt = findPathInsertPoint(lines, parentPath);
                            insertIndices.add(new int[]{deepInsertAt, insertBlocks.size()});
                            insertBlocks.add(new ArrayList<>(Arrays.asList(keyText.split("\n", -1))));
                        }
                        continue;
                    }
                    String keyText = extractSubKeyBlock(defLines, realSection, subKey);
                    if (!keyText.isEmpty()) {
                        blockLines.addAll(Arrays.asList(keyText.split("\n", -1)));
                    }
                }
                if (!blockLines.isEmpty()) {
                    insertIndices.add(new int[]{insertAt, insertBlocks.size()});
                    insertBlocks.add(blockLines);
                }
            }
        }

        // Applies inserts in reverse order to preserve previous indexes.
        insertIndices.sort((a, b) -> b[0] - a[0]);
        for (int[] ip : insertIndices) {
            int at = Math.min(ip[0], lines.size());
            lines.addAll(at, insertBlocks.get(ip[1]));
        }

        String merged = String.join("\n", lines);
        YamlConfiguration validated = loadYaml(merged, path);
        for (String key : disk.getKeys(true)) {
            if (!disk.isConfigurationSection(key) && !Objects.equals(disk.get(key), validated.get(key))) {
                throw new IOException(path + " : la fusion modifierait " + key);
            }
        }
        for (String key : missing) {
            if (!Objects.equals(defaults.get(key), validated.get(key))) {
                throw new IOException(path + " : impossible d'ajouter " + key);
            }
        }
        return merged;
    }

    private static boolean sameType(Object expected, Object actual) {
        if (expected instanceof ConfigurationSection) return actual instanceof ConfigurationSection;
        if (expected instanceof Number) return actual instanceof Number;
        if (expected instanceof List<?>) return actual instanceof List<?>;
        return expected.getClass().isInstance(actual);
    }

    private static YamlConfiguration loadYaml(String text, String path) throws IOException {
        YamlConfiguration config = new YamlConfiguration();
        try {
            config.loadFromString(text);
        } catch (InvalidConfigurationException failure) {
            throw new IOException(path + " : YAML invalide", failure);
        }
        return config;
    }

    private static void replaceFile(Path target, String content) throws IOException {
        Path temporary = Files.createTempFile(target.toAbsolutePath().getParent(), ".config-update-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Returns the index following the last indented line of a root section.
     * Blank lines and comments separating two sections are not included.
     */
    private static int findSectionInsertPoint(List<String> lines, String section) {
        int start = findSectionStart(lines, section);
        if (start == -1) return lines.size();

        int lastContent = start;
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!line.isEmpty()) {
                char first = line.charAt(0);
                if (first != ' ' && first != '\t' && first != '#') break; // next top-level key
                if (first == ' ' || first == '\t') lastContent = i;       // indented = section content
            }
        }
        return lastContent + 1;
    }

    private static int findSectionStart(List<String> lines, String section) {
        for (int i = 0; i < lines.size(); i++) {
            if (isSectionHeader(lines.get(i), section)) return i;
        }
        return -1;
    }

    private static int findRootSectionEnd(List<String> lines, int start) {
        for (int index = start + 1; index < lines.size(); index++) {
            String line = lines.get(index);
            if (!line.isEmpty() && line.charAt(0) != ' ' && line.charAt(0) != '\t' && line.charAt(0) != '#') {
                return index;
            }
        }
        return lines.size();
    }

    private static boolean isSectionHeader(String line, String section) {
        if (!line.startsWith(section + ":")) return false;
        if (line.length() == section.length() + 1) return true;
        char next = line.charAt(section.length() + 1);
        return next == ' ' || next == '\t';
    }

    /**
     * Extracts a complete root section and its contiguous comments.
     */
    private static String extractSectionBlock(List<String> defLines, String section) {
        int sectionStart = -1;
        for (int i = 0; i < defLines.size(); i++) {
            if (isSectionHeader(defLines.get(i), section)) { sectionStart = i; break; }
        }
        if (sectionStart == -1) return "";

        // Go back to the adjacent comments, without crossing an empty line.
        int blockStart = sectionStart;
        for (int i = sectionStart - 1; i >= 0; i--) {
            if (defLines.get(i).startsWith("#")) blockStart = i;
            else break;
        }

        // The next root key completes the section.
        int end = defLines.size();
        for (int i = sectionStart + 1; i < defLines.size(); i++) {
            String line = defLines.get(i);
            if (!line.isEmpty() && line.charAt(0) != ' ' && line.charAt(0) != '\t' && line.charAt(0) != '#') {
                end = i;
                break;
            }
        }
        return String.join("\n", defLines.subList(blockStart, end));
    }

    /**
     * Extracts an isolated scalar value from the root.
     */
    private static String extractTopLevelKeyBlock(List<String> defLines, String key) {
        String prefix = key + ":";
        for (int i = 0; i < defLines.size(); i++) {
            String line = defLines.get(i);
            if (line.equals(prefix) || line.startsWith(prefix + " ") || line.startsWith(prefix + "\t")) {
                // Includes previous contiguous comments.
                int blockStart = i;
                for (int j = i - 1; j >= 0; j--) {
                    if (defLines.get(j).startsWith("#")) blockStart = j;
                    else break;
                }
                return String.join("\n", defLines.subList(blockStart, i + 1));
            }
        }
        return "";
    }

    /**
     * Extracts a subkey and its contiguous comments in a given section.
     *
     * @param section root section name
     * @param subKey direct name of the subkey, without a dot
     */
    private static String extractSubKeyBlock(List<String> defLines, String section, String subKey) {
        int sectionStart = -1;
        for (int i = 0; i < defLines.size(); i++) {
            if (isSectionHeader(defLines.get(i), section)) { sectionStart = i; break; }
        }
        if (sectionStart == -1) return "";

        int sectionEnd = defLines.size();
        for (int i = sectionStart + 1; i < defLines.size(); i++) {
            String line = defLines.get(i);
            if (!line.isEmpty() && line.charAt(0) != ' ' && line.charAt(0) != '\t' && line.charAt(0) != '#') {
                sectionEnd = i;
                break;
            }
        }

        // Locates the expected key with two indentation spaces.
        String keyPrefix = "  " + subKey + ":";
        int keyLine = -1;
        for (int i = sectionStart + 1; i < sectionEnd; i++) {
            String line = defLines.get(i);
            if (line.equals(keyPrefix) || line.startsWith(keyPrefix + " ") || line.startsWith(keyPrefix + "\t")) {
                keyLine = i;
                break;
            }
        }
        if (keyLine == -1) return "";

        // Include previous contiguous comments in the same section.
        int blockStart = keyLine;
        for (int i = keyLine - 1; i > sectionStart; i--) {
            String line = defLines.get(i);
            if (line.trim().startsWith("#")) blockStart = i;
            else break;
        }

        // Includes descendants indented by at least four spaces.
        int blockEnd = keyLine + 1;
        for (int i = keyLine + 1; i < sectionEnd; i++) {
            String line = defLines.get(i);
            if (line.isBlank()) break;
            int indent = leadingSpaces(line);
            if (indent <= 2) break; // sibling or section header
            blockEnd = i + 1;
        }

        return String.join("\n", defLines.subList(blockStart, blockEnd));
    }

    private static int leadingSpaces(String line) {
        int count = 0;
        for (char c : line.toCharArray()) {
            if (c == ' ') count++;
            else break;
        }
        return count;
    }

    private static String parentPath(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(0, dot);
    }

    private static int findPathInsertPoint(List<String> lines, String path) {
        int start = findPathStart(lines, path);
        if (start < 0) return lines.size();
        int parentIndent = leadingSpaces(lines.get(start));
        int lastContent = start;
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int indent = leadingSpaces(line);
            if (indent <= parentIndent) break;
            lastContent = i;
        }
        return lastContent + 1;
    }

    /**
     * Converts an inline empty mapping into a block mapping header before adding
     * descendants. Bukkit exposes {@code key: {}} as a configuration section, but
     * inserting indented children below the unchanged line would make invalid YAML.
     */
    private static void expandInlineEmptyMapping(List<String> lines, String path) {
        int start = findPathStart(lines, path);
        if (start < 0) return;

        String line = lines.get(start);
        int colon = line.indexOf(':');
        if (colon < 0) return;

        String suffix = line.substring(colon + 1);
        int commentStart = suffix.indexOf('#');
        String rawValue = commentStart < 0 ? suffix : suffix.substring(0, commentStart);
        String value = rawValue.trim();
        if (value.length() < 2 || value.charAt(0) != '{' || value.charAt(value.length() - 1) != '}'
                || !value.substring(1, value.length() - 1).isBlank()) {
            return;
        }

        String comment = commentStart < 0 ? "" : " " + suffix.substring(commentStart).stripLeading();
        lines.set(start, line.substring(0, colon + 1) + comment);
    }

    private static String extractPathBlock(List<String> lines, String path) {
        int start = findPathStart(lines, path);
        if (start < 0) return "";
        int indent = leadingSpaces(lines.get(start));
        int end = start + 1;
        for (int i = start + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (!line.isBlank() && !line.stripLeading().startsWith("#") && leadingSpaces(line) <= indent) break;
            end = i + 1;
        }
        return String.join("\n", lines.subList(start, end));
    }

    private static int findPathStart(List<String> lines, String path) {
        String[] expected = path.split("\\.");
        String[] stack = new String[expected.length];
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int indent = leadingSpaces(line);
            if (indent % 2 != 0) continue;
            int level = indent / 2;
            if (level >= stack.length) continue;
            String trimmed = line.substring(indent);
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            stack[level] = trimmed.substring(0, colon).trim();
            Arrays.fill(stack, level + 1, stack.length, null);
            if (level == expected.length - 1 && Arrays.equals(stack, expected)) return i;
        }
        return -1;
    }
}
