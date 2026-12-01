package fr.tropicube.tools.languages;

import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LanguageEditorApplicationTest {
    @TempDir
    Path repository;

    @Test
    void simultaneousEditsOfTheSameRevisionAcceptOnlyOne() throws Exception {
        Path languages = repository.resolve("test-module/src/main/resources/languages");
        Files.createDirectories(languages);
        for (String language : LanguageFiles.LANGUAGES) {
            Files.writeString(languages.resolve(language + ".yml"), "message: Initial\n");
        }
        Path catalog = repository.resolve("tools/language-editor/catalog.yml");
        Files.createDirectories(catalog.getParent());
        Files.writeString(catalog, "entries: {}\n");
        String catalogHash = LanguageFiles.hash(Files.readString(catalog));
        var files = new LanguageFiles(repository);
        var set = files.discover().getFirst();
        Map<String, String> hashes = new java.util.HashMap<>();
        files.read(set).forEach((language, snapshot) -> hashes.put(language, snapshot.hash()));
        HttpServer server = LanguageEditorApplication.createServer(repository, 0);
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            URI address = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/save");
            var requests = java.util.stream.Stream.of("First", "Second").map(text -> {
                Map<String, String> documents = new java.util.HashMap<>();
                LanguageFiles.LANGUAGES.forEach(language -> documents.put(language, "message: " + text + "\n"));
                return client.sendAsync(HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(new Gson().toJson(Map.of(
                                "languages", Map.of(set.id(), Map.of("expectedHashes", hashes, "documents", documents)),
                                "catalog", Map.of("expectedHash", catalogHash, "content", "edition: " + text + "\n"))))).build(),
                        HttpResponse.BodyHandlers.ofString());
            }).toList();
            assertEquals(Set.of(200, 409), Set.of(requests.getFirst().join().statusCode(),
                    requests.getLast().join().statusCode()));
            var saved = files.read(set);
            assertEquals(1, saved.values().stream().map(LanguageFiles.FileSnapshot::content).distinct().count());
            String edition = Files.readString(catalog).strip().substring("edition: ".length());
            assertEquals("message: " + edition + "\n", saved.get("fr").content());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void staticResponseCompletesWithItsDeclaredBody() throws Exception {
        Path distribution = repository.resolve("tools/language-editor/frontend/dist");
        Files.createDirectories(distribution);
        Files.writeString(distribution.resolve("index.html"), "<html>éditeur</html>");

        HttpServer server = LanguageEditorApplication.createServer(repository, 0);
        server.start();
        try {
            URI address = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            HttpResponse<String> response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(2)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertEquals("<html>éditeur</html>", response.body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void previewRendersFormattedScoreboardTitleAndEscapesPlaceholderValues() throws Exception {
        HttpServer server = LanguageEditorApplication.createServer(repository, 0);
        server.start();
        try {
            URI address = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/preview");
            HttpRequest request = HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(2))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"message":"<gold><bold>{server}</bold> {players}</gold>","placeholders":{"server":"<red>Tropicube","players":"42"}}
                            """))
                    .build();

            HttpResponse<String> response = HttpClient.newHttpClient().send(request,
                    HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("\"color\":\"gold\""));
            assertTrue(response.body().contains("\"bold\":true"));
            assertTrue(response.body().contains("Tropicube"));
            assertTrue(response.body().contains("42"));
            assertTrue(!response.body().contains("{server}"));
            assertTrue(!response.body().contains("{players}"));
            assertTrue(!response.body().contains("\"color\":\"red\""));
        } finally {
            server.stop(0);
        }
    }
}
