package fr.tropicube.language;

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared conformance checks for language catalogs and editor drafts. */
public final class LanguageValidation {
    public static final List<String> LANGUAGES = List.of("fr", "en", "de", "es");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(?:\\d+|[a-z][a-z0-9_]*)}");
    private static final Pattern TAG = Pattern.compile("(?<!\\\\)<([^<>]+)>");
    private static final TagResolver STANDARD_TAGS = StandardTags.defaults();
    private static final Set<String> PROJECT_TAGS = Set.of("sw", "tc");

    // Each entry is verified against the game's typed placeholder adapter.
    private static final Set<String> NAMED_ARGUMENTS = Set.of("sw.summary-personal");

    private LanguageValidation() {}

    /** A diagnostic is blocking unless explicitly marked as a warning. */
    public record Diagnostic(String language, String key, String code, String message, boolean warning) {
        Diagnostic(String language, String key, String code, String message) {
            this(language, key, code, message, false);
        }
    }

    private static boolean matchingPlaceholders(String key, List<String> original, List<String> translated) {
        if (!original.stream().sorted().toList().equals(translated.stream().sorted().toList())) return false;
        return NAMED_ARGUMENTS.contains(key)
                || original.stream().distinct().toList().equals(translated.stream().distinct().toList());
    }

    /** Parses all locales with the caller's strict YAML parser before comparing their shape and tokens. */
    public static List<Diagnostic> validate(Map<String, String> documents, java.util.function.Function<String, Object> parse) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<String, Map<String, Object>> leaves = new LinkedHashMap<>();
        for (String language : LANGUAGES) {
            String content = documents.get(language);
            if (content == null) {
                diagnostics.add(new Diagnostic(language, "", "missing-document", "Document manquant"));
                continue;
            }
            try {
                Object loaded = parse.apply(content);
                if (!(loaded instanceof Map<?, ?> map)) {
                    diagnostics.add(new Diagnostic(language, "", "invalid-root", "La racine YAML doit être un objet"));
                    continue;
                }
                Map<String, Object> flat = new LinkedHashMap<>();
                flatten("", map, flat);
                leaves.put(language, flat);
                validateValues(language, flat, diagnostics);
            } catch (RuntimeException exception) {
                diagnostics.add(new Diagnostic(language, "", "invalid-yaml", exception.getMessage()));
            }
        }
        Map<String, Object> french = leaves.get("fr");
        if (french != null) {
            for (String language : LANGUAGES.subList(1, LANGUAGES.size())) {
                Map<String, Object> translated = leaves.get(language);
                if (translated == null) continue;
                if (!french.keySet().equals(translated.keySet())) {
                    Set<String> missing = new LinkedHashSet<>(french.keySet());
                    missing.removeAll(translated.keySet());
                    Set<String> extra = new LinkedHashSet<>(translated.keySet());
                    extra.removeAll(french.keySet());
                    diagnostics.add(new Diagnostic(language, "", "key-parity",
                            "Clés manquantes=" + missing + ", supplémentaires=" + extra));
                }
                for (String key : french.keySet()) {
                    if (!translated.containsKey(key)) continue;
                    Object original = french.get(key);
                    Object translation = translated.get(key);
                    if ((original instanceof List<?>) != (translation instanceof List<?>)) {
                        diagnostics.add(new Diagnostic(language, key, "value-type", "Type différent du français"));
                    }
                    if (!matchingPlaceholders(key, placeholders(original), placeholders(translation))) {
                        diagnostics.add(new Diagnostic(language, key, "placeholder-parity",
                                "Les placeholders diffèrent du français"));
                    }
                    if (!formattingTags(french.get(key)).equals(formattingTags(translated.get(key)))) {
                        diagnostics.add(new Diagnostic(language, key, "palette-parity",
                                "La palette MiniMessage diffère du français", true));
                    }
                }
            }
        }
        return diagnostics;
    }

    private static void validateValues(String language, Map<String, Object> leaves, List<Diagnostic> diagnostics) {
        leaves.forEach((key, value) -> {
            List<?> values = value instanceof List<?> list ? list : java.util.Collections.singletonList(value);
            for (Object item : values) {
                if (!(item instanceof String text)) {
                    diagnostics.add(new Diagnostic(language, key, "invalid-value", "Seuls les textes et listes de textes sont acceptés"));
                    continue;
                }
                Matcher matcher = TAG.matcher(text);
                while (matcher.find()) {
                    String name = matcher.group(1).replaceFirst("^/", "");
                    int separator = name.indexOf(':');
                    if (separator >= 0) name = name.substring(0, separator);
                    String normalizedName = name.toLowerCase(Locale.ROOT);
                    if (!STANDARD_TAGS.has(normalizedName) && !PROJECT_TAGS.contains(normalizedName)) {
                        diagnostics.add(new Diagnostic(language, key, "unknown-tag", "Balise inconnue <" + name + ">"));
                    }
                }
            }
        });
    }

    private static void flatten(String prefix, Map<?, ?> source, Map<String, Object> target) {
        source.forEach((key, value) -> {
            String path = prefix.isEmpty() ? String.valueOf(key) : prefix + "." + key;
            if (value instanceof Map<?, ?> nested) flatten(path, nested, target);
            else target.put(path, value);
        });
    }

    private static List<String> placeholders(Object value) {
        List<String> found = new ArrayList<>();
        Matcher matcher = PLACEHOLDER.matcher(String.valueOf(value));
        while (matcher.find()) found.add(matcher.group());
        return found;
    }

    private static Set<String> formattingTags(Object value) {
        Set<String> found = new LinkedHashSet<>();
        Matcher matcher = TAG.matcher(String.valueOf(value));
        while (matcher.find()) found.add(matcher.group(1).toLowerCase(Locale.ROOT));
        return found;
    }

}
