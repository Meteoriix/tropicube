package fr.tropicube.tools.languages;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

import java.awt.Desktop;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashMap;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** Local-only HTTP entry point for the Tropicube language editor. */
public final class LanguageEditorApplication {
    private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;
    private static final Pattern MATERIAL = Pattern.compile("[a-z0-9_]+");
    private final Gson gson = new Gson();
    private final Path repository;
    private final LanguageFiles files;
    private final UiFiles uiFiles;
    private final LiveLanguageDeployment liveDeployment;
    private SavedRevision lastSave;
    private final TranslationService translations = new TranslationService();
    private final MiniMessage miniMessage;
    private final Map<String, byte[]> itemTextureCache = new ConcurrentHashMap<>();

    private LanguageEditorApplication(Path repository) {
        this.repository = repository;
        this.files = new LanguageFiles(repository);
        this.uiFiles = new UiFiles(repository);
        this.liveDeployment = new LiveLanguageDeployment(repository);
        Component network = prefix("TROPICUBE", NamedTextColor.GOLD);
        Component sheepwars = prefix("SHEEPWARS", NamedTextColor.AQUA);
        this.miniMessage = MiniMessage.builder().tags(TagResolver.builder()
                .resolver(StandardTags.defaults())
                .tag("tc", Tag.inserting(network))
                .tag("sw", Tag.inserting(sheepwars))
                .build()).build();
    }

    public static void main(String[] arguments) throws Exception {
        Path repository = findRepository(Path.of(System.getProperty("user.dir")));
        int port = Integer.parseInt(System.getenv().getOrDefault("TROPICUBE_LANGUAGE_EDITOR_PORT", "8765"));
        HttpServer server = createServer(repository, port);
        server.start();
        URI address = URI.create("http://127.0.0.1:" + port);
        System.out.println("Éditeur de langues Tropicube : " + address);
        if (!List.of(arguments).contains("--no-browser") && Desktop.isDesktopSupported()) {
            try { Desktop.getDesktop().browse(address); } catch (IOException ignored) { }
        }
    }

    static HttpServer createServer(Path repository, int port) throws IOException {
        LanguageEditorApplication application = new LanguageEditorApplication(repository);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/api/", application::api);
        server.createContext("/", application::staticFile);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        return server;
    }

    private void api(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if (method.equals("GET") && path.equals("/api/state")) state(exchange);
            else if (method.equals("GET") && path.equals("/api/translation/status")) json(exchange, 200,
                    Map.of("available", translations.available(), "url",
                            System.getenv().getOrDefault("LIBRETRANSLATE_URL", "http://127.0.0.1:5000")));
            else if (method.equals("GET") && path.equals("/api/usages")) usages(exchange);
            else if (method.equals("POST") && path.equals("/api/preview")) preview(exchange);
            else if (method.equals("POST") && path.equals("/api/translate")) translate(exchange);
            else if (method.equals("POST") && path.equals("/api/validate")) validate(exchange);
            else if (method.equals("POST") && path.equals("/api/save")) save(exchange);
            else if (method.equals("POST") && path.equals("/api/reload")) reload(exchange);
            else if (method.equals("POST") && path.equals("/api/ui/validate")) validateUi(exchange);
            else if (method.equals("GET") && path.startsWith("/api/assets/item/")) itemTexture(exchange, path.substring("/api/assets/item/".length()));
            else json(exchange, 404, Map.of("error", "Route inconnue"));
        } catch (EditorFileChanges.Conflict exception) {
            json(exchange, 409, Map.of("error", exception.getMessage(), "files", exception.files()));
        } catch (IllegalArgumentException | IllegalStateException exception) {
            json(exchange, 400, Map.of("error", exception.getMessage()));
        } catch (Exception exception) {
            exception.printStackTrace();
            json(exchange, 500, Map.of("error", exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage()));
        } finally {
            exchange.close();
        }
    }

    private synchronized void state(HttpExchange exchange) throws IOException {
        var state = snapshot();
        if (lastSave != null && lastSave.digest().equals(digest(state))) state.put("revision", lastSave.id());
        state.put("live", liveDeployment.status());
        json(exchange, 200, state);
    }

    private Map<String, Object> snapshot() throws IOException {
        var state = new LinkedHashMap<String, Object>();
        var catalogs = new java.util.ArrayList<Map<String, Object>>();
        for (var set : files.discover()) catalogs.add(Map.of("set", set, "files", files.read(set)));
        String catalog = catalogContents();
        state.put("sets", catalogs);
        state.put("ui", uiFiles.readAll());
        state.put("catalog", catalog);
        state.put("catalogHash", LanguageFiles.hash(catalog));
        return state;
    }

    private Path catalogPath() {
        return repository.resolve("tools/language-editor/catalog.yml");
    }

    private String catalogContents() throws IOException {
        return Files.exists(catalogPath()) ? Files.readString(catalogPath()) : "version: 1\n";
    }

    private void preview(HttpExchange exchange) throws IOException {
        JsonObject request = body(exchange);
        String message = request.get("message").getAsString();
        if (request.has("placeholders")) {
            for (Map.Entry<String, JsonElement> entry : request.getAsJsonObject("placeholders").entrySet()) {
                message = message.replace("{" + entry.getKey() + "}", miniMessage.escapeTags(entry.getValue().getAsString()));
            }
        }
        String serialized = GsonComponentSerializer.gson().serialize(miniMessage.deserialize(message));
        json(exchange, 200, JsonParser.parseString(serialized));
    }

    private void translate(HttpExchange exchange) throws Exception {
        JsonObject request = body(exchange);
        String target = request.get("target").getAsString();
        if (!List.of("en", "de", "es").contains(target)) throw new IllegalArgumentException("Langue cible invalide");
        Map<String, String> glossary = new LinkedHashMap<>();
        if (request.has("glossary")) request.getAsJsonObject("glossary").entrySet()
                .forEach(entry -> glossary.put(entry.getKey(), entry.getValue().getAsString()));
        List<String> protectedTerms = request.has("protectedTerms")
                ? gson.fromJson(request.getAsJsonArray("protectedTerms"),
                        new com.google.gson.reflect.TypeToken<List<String>>() { }.getType())
                : List.of();
        String translated = translations.translate(request.get("text").getAsString(), target, glossary,
                protectedTerms);
        json(exchange, 200, Map.of("translatedText", translated));
    }

    private void validate(HttpExchange exchange) throws IOException {
        JsonObject request = body(exchange);
        json(exchange, 200, Map.of("diagnostics", files.validate(stringMap(request.getAsJsonObject("documents")))));
    }

    private synchronized void save(HttpExchange exchange) throws IOException {
        JsonObject request = body(exchange);
        var changes = new EditorFileChanges(repository);
        JsonObject languageEdits = request.has("languages") ? request.getAsJsonObject("languages") : new JsonObject();
        var sets = files.discover();
        var finalLanguageDocuments = new HashMap<String, Map<String, String>>();
        for (var entry : languageEdits.entrySet()) {
            var set = sets.stream().filter(item -> item.id().equals(entry.getKey())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Catalogue inconnu : " + entry.getKey()));
            var edit = entry.getValue().getAsJsonObject();
            var documents = stringMap(edit.getAsJsonObject("documents"));
            files.prepare(set, stringMap(edit.getAsJsonObject("expectedHashes")), documents, changes);
            finalLanguageDocuments.put(set.id(), documents);
        }
        var uiEdits = request.getAsJsonObject("ui");
        var uiDocuments = uiEdits == null ? Map.<String, String>of() : stringMap(uiEdits.getAsJsonObject("documents"));
        if (uiEdits != null) uiFiles.prepare(stringMap(uiEdits.getAsJsonObject("expectedHashes")), uiDocuments, changes);

        if (finalLanguageDocuments.containsKey("tropicube-core") || !uiDocuments.isEmpty()) {
            var core = finalLanguageDocuments.get("tropicube-core");
            if (core == null) {
                var set = sets.stream().filter(item -> item.id().equals("tropicube-core")).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Catalogue Core introuvable"));
                core = new HashMap<>();
                for (var entry : files.read(set).entrySet()) core.put(entry.getKey(), entry.getValue().content());
            }
            Set<String> keys = new HashSet<>();
            collectLanguageKeys(LanguageFiles.safeYaml().load(core.get("fr")), "", keys);
            for (var snapshot : uiFiles.readAll()) {
                String manifest = uiDocuments.getOrDefault(snapshot.id(), snapshot.content());
                validateUiReferences(LanguageFiles.safeYaml().load(manifest), keys, snapshot.id());
            }
        }
        var catalog = request.getAsJsonObject("catalog");
        if (catalog != null) {
            String content = catalog.get("content").getAsString();
            if (!(LanguageFiles.safeYaml().load(content) instanceof Map<?, ?>)) {
                throw new IllegalArgumentException("Le catalogue doit être un objet YAML");
            }
            changes.expect("catalog.yml", catalog.get("expectedHash").getAsString(), LanguageFiles.hash(catalogContents()));
            changes.add(catalogPath(), content);
        }

        changes.commit();
        var state = snapshot();
        var languageIds = new HashSet<>(languageEdits.keySet());
        var uiIds = new HashSet<>(uiDocuments.keySet());
        if (lastSave != null) {
            languageIds.addAll(lastSave.languageIds());
            uiIds.addAll(lastSave.uiIds());
        }
        languageIds.retainAll(Set.of("tropicube-core", "tropicube-velocity"));
        if (!languageIds.isEmpty() || !uiIds.isEmpty()) {
            lastSave = new SavedRevision(UUID.randomUUID().toString(), digest(state), Set.copyOf(languageIds), Set.copyOf(uiIds), Set.of());
            state.put("revision", lastSave.id());
        }
        json(exchange, 200, state);
    }

    private synchronized void reload(HttpExchange exchange) throws IOException {
        String revision = body(exchange).get("revision").getAsString();
        SavedRevision saved = lastSave;
        if (saved == null || !saved.id().equals(revision) || !saved.digest().equals(digest(snapshot()))) {
            throw new EditorFileChanges.Conflict(List.of("révision du rechargement"));
        }
        var sets = files.discover().stream().filter(set -> saved.languageIds().contains(set.id())).toList();
        var manifests = uiFiles.readAll().stream().filter(item -> saved.uiIds().contains(item.id())).toList();
        var result = liveDeployment.deploy(sets, manifests, saved.failedContainers());
        lastSave = result.errors().isEmpty() ? null : new SavedRevision(
                saved.id(), saved.digest(), saved.languageIds(), saved.uiIds(), result.failedContainers());
        json(exchange, 200, result);
    }

    private String digest(Map<String, Object> state) {
        return LanguageFiles.hash(gson.toJson(state));
    }

    private static void collectLanguageKeys(Object value, String prefix, Set<String> keys) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, child) -> collectLanguageKeys(child, prefix.isEmpty() ? key.toString() : prefix + "." + key, keys));
        } else keys.add(prefix);
    }

    private static void validateUiReferences(Object value, Set<String> keys, String resource) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, child) -> {
                if (Set.of("key", "title-key", "name-key", "lore-key", "header-key", "footer-key").contains(key)
                        && child instanceof String reference && !keys.contains(reference)) {
                    throw new IllegalArgumentException(resource + " : clé de traduction inconnue " + reference);
                }
                validateUiReferences(child, keys, resource);
            });
        } else if (value instanceof List<?> list) {
            list.forEach(child -> validateUiReferences(child, keys, resource));
        }
    }

    private record SavedRevision(String id, String digest, Set<String> languageIds,
                                 Set<String> uiIds, Set<String> failedContainers) {}

    private void usages(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getRawQuery();
        String key = query == null ? "" : URLDecoder.decode(query.replaceFirst("^key=", ""), StandardCharsets.UTF_8);
        if (key.isBlank()) throw new IllegalArgumentException("Clé requise");
        List<Map<String, Object>> matches;
        try (var paths = Files.walk(repository)) {
            matches = paths.filter(Files::isRegularFile)
                    .filter(path -> !path.startsWith(repository.resolve(".git")) && !path.toString().contains("target")
                            && !path.toString().contains("node_modules"))
                    .filter(path -> List.of(".java", ".yml", ".yaml", ".md").stream()
                            .anyMatch(suffix -> path.toString().endsWith(suffix)))
                    .flatMap(path -> {
                        try {
                            List<String> lines = Files.readAllLines(path);
                            return java.util.stream.IntStream.range(0, lines.size())
                                    .filter(index -> lines.get(index).contains(key))
                                    .mapToObj(index -> Map.<String, Object>of(
                                            "file", repository.relativize(path).toString().replace('\\', '/'),
                                            "line", index + 1, "text", lines.get(index).trim()));
                        } catch (IOException ignored) { return java.util.stream.Stream.empty(); }
                    }).toList();
        }
        json(exchange, 200, Map.of("usages", matches));
    }

    private void validateUi(HttpExchange exchange) throws IOException {
        JsonObject request = body(exchange);
        json(exchange, 200, Map.of("errors", uiFiles.validate(
                request.get("type").getAsString(), request.get("content").getAsString())));
    }

    private void itemTexture(HttpExchange exchange, String requested) throws IOException {
        String material = requested.toLowerCase(java.util.Locale.ROOT);
        if (!MATERIAL.matcher(material).matches()) {
            text(exchange, 400, "Matériau invalide", "text/plain; charset=utf-8");
            return;
        }
        Path jar = minecraftClientJar();
        if (jar == null) {
            text(exchange, 404, "Assets Minecraft 26.3 indisponibles", "text/plain; charset=utf-8");
            return;
        }
        byte[] cached = itemTextureCache.get(material);
        if (cached != null) {
            png(exchange, cached);
            return;
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entry = zip.getEntry("assets/minecraft/textures/item/" + material + ".png");
            if (entry == null) entry = zip.getEntry("assets/minecraft/textures/block/" + material + ".png");
            if (entry == null) {
                text(exchange, 404, "Texture indisponible", "text/plain; charset=utf-8");
                return;
            }
            byte[] content = zip.getInputStream(entry).readAllBytes();
            itemTextureCache.put(material, content);
            png(exchange, content);
        }
    }

    private static void png(HttpExchange exchange, byte[] content) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "image/png");
        exchange.getResponseHeaders().set("Cache-Control", "private, max-age=86400");
        exchange.sendResponseHeaders(200, content.length);
        exchange.getResponseBody().write(content);
    }

    private static Path minecraftClientJar() {
        String configured = System.getenv("TROPICUBE_MINECRAFT_CLIENT_JAR");
        if (configured != null && Files.isRegularFile(Path.of(configured))) return Path.of(configured);
        String appData = System.getenv("APPDATA");
        Path root = appData == null ? Path.of(System.getProperty("user.home"), ".minecraft")
                : Path.of(appData, ".minecraft");
        Path direct = root.resolve(Path.of("versions", "26.3", "26.3.jar"));
        return Files.isRegularFile(direct) ? direct : null;
    }

    private void staticFile(HttpExchange exchange) throws IOException {
        try {
            String requested = exchange.getRequestURI().getPath();
            if (requested.equals("/")) requested = "/index.html";
            Path root = repository.resolve("tools/language-editor/frontend/dist").normalize();
            Path file = root.resolve(requested.substring(1)).normalize();
            if (!file.startsWith(root) || !Files.isRegularFile(file)) {
                file = root.resolve("index.html");
            }
            if (!Files.isRegularFile(file)) {
                text(exchange, 503, "Interface non construite. Lancez npm --prefix tools/language-editor/frontend run build.", "text/plain; charset=utf-8");
                return;
            }
            String type = file.toString().endsWith(".js") ? "text/javascript" : file.toString().endsWith(".css")
                    ? "text/css" : "text/html; charset=utf-8";
            byte[] content = Files.readAllBytes(file);
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, content.length);
            exchange.getResponseBody().write(content);
        } finally {
            exchange.close();
        }
    }

    private JsonObject body(HttpExchange exchange) throws IOException {
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) throw new IllegalArgumentException("Requête trop volumineuse");
        return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private Map<String, String> stringMap(JsonObject object) {
        Map<String, String> result = new LinkedHashMap<>();
        object.entrySet().forEach(entry -> result.put(entry.getKey(), entry.getValue().getAsString()));
        return result;
    }

    private void json(HttpExchange exchange, int status, Object value) throws IOException {
        text(exchange, status, gson.toJson(value), "application/json; charset=utf-8");
    }

    private void text(HttpExchange exchange, int status, String value, String type) throws IOException {
        byte[] content = value.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, content.length);
        exchange.getResponseBody().write(content);
    }

    private static Component prefix(String name, NamedTextColor color) {
        return Component.text().decoration(TextDecoration.BOLD, false)
                .append(Component.text(name, color, TextDecoration.BOLD))
                .append(Component.text(" > ", NamedTextColor.DARK_GRAY)).build();
    }

    private static Path findRepository(Path start) {
        Path current = start.toAbsolutePath().normalize();
        while (current != null && !Files.isDirectory(current.resolve(".git"))) current = current.getParent();
        if (current == null) throw new IllegalStateException("Exécutez l'éditeur depuis le dépôt Tropicube");
        return current;
    }
}
