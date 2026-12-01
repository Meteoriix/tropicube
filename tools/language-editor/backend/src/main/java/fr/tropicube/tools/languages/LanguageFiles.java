package fr.tropicube.tools.languages;

import fr.tropicube.language.LanguageValidation;
import fr.tropicube.language.LanguageValidation.Diagnostic;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Discovers, reads and validates editable language resources below a repository root. */
final class LanguageFiles {
    static final List<String> LANGUAGES = LanguageValidation.LANGUAGES;

    private final Path repository;

    LanguageFiles(Path repository) {
        this.repository = repository.toAbsolutePath().normalize();
    }

    List<LanguageSet> discover() throws IOException {
        List<LanguageSet> result = new ArrayList<>();
        try (var paths = Files.find(repository, 6, (path, attributes) -> attributes.isRegularFile()
                && path.endsWith(Path.of("src", "main", "resources", "languages", "fr.yml")))) {
            for (Path french : paths.sorted().toList()) {
                Path directory = french.getParent();
                if (!LANGUAGES.stream().allMatch(language -> Files.isRegularFile(directory.resolve(language + ".yml")))) {
                    continue;
                }
                Path module = directory.getParent().getParent().getParent().getParent();
                String id = module.getFileName().toString();
                Path mirror = dockerMirror(id);
                result.add(new LanguageSet(id, relative(directory), mirror == null ? null : relative(mirror)));
            }
        }
        return result;
    }

    Map<String, FileSnapshot> read(LanguageSet set) throws IOException {
        Path directory = resolve(set.sourceDirectory());
        Map<String, FileSnapshot> files = new LinkedHashMap<>();
        for (String language : LANGUAGES) {
            String content = Files.readString(directory.resolve(language + ".yml"), StandardCharsets.UTF_8);
            Path mirror = set.mirrorDirectory() == null ? null : resolve(set.mirrorDirectory()).resolve(language + ".yml");
            files.put(language, new FileSnapshot(content, revision(content, mirror)));
        }
        return files;
    }

    List<Diagnostic> validate(Map<String, String> documents) {
        return LanguageValidation.validate(documents, safeYaml()::load);
    }

    void prepare(LanguageSet set, Map<String, String> expectedHashes, Map<String, String> documents,
                 EditorFileChanges changes) throws IOException {
        var errors = validate(documents).stream().filter(diagnostic -> !diagnostic.warning()).toList();
        if (!errors.isEmpty()) throw new IllegalArgumentException("Validation refusée : " + errors);
        for (String locale : LANGUAGES) {
            String name = locale + ".yml";
            Path source = resolve(set.sourceDirectory()).resolve(name);
            String current = Files.readString(source, StandardCharsets.UTF_8);
            Path mirror = set.mirrorDirectory() == null ? null : resolve(set.mirrorDirectory()).resolve(name);
            changes.expect(set.id() + "/" + name, expectedHashes.get(locale), revision(current, mirror));
            String content = documents.get(locale);
            if (mirror != null) changes.add(mirror, content);
            changes.add(source, content);
        }
    }

    private static String revision(String content, Path mirror) throws IOException {
        return mirror == null ? hash(content)
                : hash(hash(content) + ":" + (Files.exists(mirror) ? hash(Files.readString(mirror)) : ""));
    }

    private Path dockerMirror(String module) {
        String plugin = switch (module) {
            case "tropicube-core" -> "TropicubeCore";
            case "tropicube-velocity" -> "TropicubeVelocity";
            default -> null;
        };
        if (plugin == null) return null;
        Path candidate = repository.resolve("dockerfiles/configs").resolve(plugin).resolve("languages");
        return Files.isDirectory(candidate) ? candidate : null;
    }

    private Path resolve(String relative) {
        Path path = repository.resolve(relative).normalize();
        if (!path.startsWith(repository)) throw new IllegalArgumentException("Chemin hors dépôt");
        return path;
    }

    private String relative(Path path) {
        return repository.relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Yaml safeYaml() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setCodePointLimit(8 * 1024 * 1024);
        return new Yaml(new SafeConstructor(options));
    }

    record LanguageSet(String id, String sourceDirectory, String mirrorDirectory) {}
    record FileSnapshot(String content, String hash) {}
}
