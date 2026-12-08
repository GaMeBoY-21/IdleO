package com.idleo.controlplane;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one translation layer (ADR 0066). The code says everything in English, and a language is one file, {@code
 * locales/<language>.json}, from English to the translation, with {@code {0}} for what changes. A sentence is translated as it
 * leaves: an error in {@link ProblemWords}, a message as it's sent, a line as a PDF draws it. So nothing is translated
 * where it's written, and a sentence that has no translation is shown in English, never half of each.
 */
@Component
public class Words {

    private static final Pattern HOLE = Pattern.compile("\\{(\\d)}");

    /** One English sentence with holes, and its translation. */
    private record Sentence(Pattern english, List<Integer> holes, String translated, int said) {}

    private record Language(Map<String, String> exact, List<Sentence> sentences) {}

    private final Map<String, Language> languages = new HashMap<>();

    public Words() {
        var json = JsonMapper.builder().build();
        try {
            for (var file : new PathMatchingResourcePatternResolver().getResources("classpath*:locales/*.json")) {
                try (var in = file.getInputStream()) {
                    var all = new HashMap<String, String>();
                    json.readTree(in)
                            .properties()
                            .forEach(entry ->
                                    all.put(entry.getKey(), entry.getValue().asString("")));
                    languages.put(
                            String.valueOf(file.getFilename())
                                    .replace(".json", "")
                                    .toLowerCase(Locale.ROOT),
                            read(all));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("the translations couldn't be read", e);
        }
    }

    Words(Map<String, Map<String, String>> given) {
        given.forEach((language, all) -> languages.put(language.toLowerCase(Locale.ROOT), read(all)));
    }

    private static Language read(Map<String, String> all) {
        var exact = new HashMap<String, String>();
        var sentences = new ArrayList<Sentence>();
        all.forEach((english, translated) -> {
            if (translated.isBlank()) {
                return;
            }
            var hole = HOLE.matcher(english);
            if (!hole.find()) {
                exact.put(english, translated);
                return;
            }
            var pattern = new StringBuilder();
            var holes = new ArrayList<Integer>();
            int at = 0;
            int said = 0;
            do {
                pattern.append(Pattern.quote(english.substring(at, hole.start())))
                        .append("(.+?)");
                said += hole.start() - at;
                holes.add(Integer.parseInt(hole.group(1)));
                at = hole.end();
            } while (hole.find());
            pattern.append(Pattern.quote(english.substring(at)));
            said += english.length() - at;
            sentences.add(new Sentence(Pattern.compile(pattern.toString(), Pattern.DOTALL), holes, translated, said));
        });
        // The one that says most of it itself first: "{0} was added to your credit" before "{0} {1}".
        sentences.sort(Comparator.comparingInt(Sentence::said).reversed());
        return new Language(exact, sentences);
    }

    /** The languages there are beside English, as their tags. */
    public Set<String> languages() {
        return Set.copyOf(languages.keySet());
    }

    /** The text in a reader's language, or as it is when there's no translation of it. */
    public String in(Locale reader, String english) {
        var language = language(reader);
        return language == null ? english : in(language, english, 0);
    }

    private @Nullable Language language(Locale reader) {
        if (languages.isEmpty()) {
            return null;
        }
        var whole = languages.get(reader.toLanguageTag().toLowerCase(Locale.ROOT));
        return whole != null ? whole : languages.get(reader.getLanguage());
    }

    private static String in(Language language, String english, int depth) {
        var exact = language.exact().get(english);
        if (exact != null || depth > 3) {
            return exact == null ? english : exact;
        }
        for (var sentence : language.sentences()) {
            var found = sentence.english().matcher(english);
            if (found.matches()) {
                return filled(language, sentence, found, depth);
            }
        }
        return english;
    }

    /** What filled a hole may itself be a sentence of ours; somebody's own words have no translation and stay. */
    private static String filled(Language language, Sentence sentence, Matcher found, int depth) {
        var values = new HashMap<Integer, String>();
        for (int i = 0; i < sentence.holes().size(); i++) {
            values.put(sentence.holes().get(i), in(language, found.group(i + 1), depth + 1));
        }
        return HOLE.matcher(sentence.translated())
                .replaceAll(hole ->
                        Matcher.quoteReplacement(values.getOrDefault(Integer.parseInt(hole.group(1)), hole.group())));
    }
}
