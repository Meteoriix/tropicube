package fr.tropicube.tools.languages;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Stages an entire editor save before replacing any tracked resource. */
final class EditorFileChanges {
    private final Path repository;
    private final Map<Path, byte[]> writes = new LinkedHashMap<>();
    private final LinkedHashSet<String> conflicts = new LinkedHashSet<>();

    EditorFileChanges(Path repository) throws IOException {
        this.repository = repository.toRealPath();
    }

    void expect(String resource, String expected, String current) {
        if (!Objects.equals(expected, current)) conflicts.add(resource);
    }

    void add(Path path, String content) throws IOException {
        Path directory = path.getParent();
        Path existing = directory;
        while (!Files.exists(existing)) existing = existing.getParent();
        Path resolved = existing.toRealPath().resolve(existing.relativize(directory));
        if (!resolved.startsWith(repository) || Files.isSymbolicLink(path)) {
            throw new IllegalArgumentException("Ressource hors dépôt : " + path.getFileName());
        }
        byte[] current = Files.exists(path) ? Files.readAllBytes(path) : null;
        if (current != null && Arrays.equals(current, content.getBytes(java.nio.charset.StandardCharsets.UTF_8))) return;
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        if (!normalized.endsWith("\n")) normalized += "\n";
        writes.put(resolved.resolve(path.getFileName()), normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    void commit() throws IOException {
        if (!conflicts.isEmpty()) throw new Conflict(List.copyOf(conflicts));
        var staged = new ArrayList<Replacement>();
        var replaced = new ArrayList<Replacement>();
        try {
            for (var entry : writes.entrySet()) {
                Path target = entry.getKey();
                byte[] original = Files.exists(target) ? Files.readAllBytes(target) : null;
                if (Arrays.equals(original, entry.getValue())) continue;
                Files.createDirectories(target.getParent());
                Path next = temporary(target);
                Replacement replacement = new Replacement(target, next, original);
                staged.add(replacement);
                Files.write(next, entry.getValue());
            }
            for (Replacement replacement : staged) {
                replace(replacement.next(), replacement.target());
                replaced.add(replacement);
            }
        } catch (IOException failure) {
            for (Replacement replacement : replaced.reversed()) {
                try {
                    if (replacement.original() == null) Files.deleteIfExists(replacement.target());
                    else {
                        Files.write(replacement.next(), replacement.original());
                        replace(replacement.next(), replacement.target());
                    }
                } catch (IOException restorationFailure) {
                    failure.addSuppressed(restorationFailure);
                }
            }
            throw failure;
        } finally {
            for (Replacement replacement : staged) Files.deleteIfExists(replacement.next());
        }
    }

    private static Path temporary(Path target) throws IOException {
        return Files.createTempFile(target.getParent(), ".language-editor-", ".tmp");
    }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private record Replacement(Path target, Path next, byte[] original) {}

    static final class Conflict extends IllegalStateException {
        private final List<String> files;

        Conflict(List<String> files) {
            super("Révisions obsolètes : " + String.join(", ", files));
            this.files = files;
        }

        List<String> files() { return files; }
    }
}
