package com.example.apiguardian.knowledge.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Identifier-aware tokens: {@code legacyStatus}, {@code legacy_status} and {@code legacy-status}
 * all yield {@code legacy} and {@code status} (plus the joined form), so exact API names and prose
 * meet in the same vocabulary. Output is restricted to {@code [a-z0-9]}, which also makes it safe
 * to place in a PostgreSQL {@code to_tsquery} expression.
 */
public final class Tokenizer {

    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9]+");
    private static final Pattern CAMEL = Pattern.compile("[A-Z]+(?![a-z])|[A-Z]?[a-z]+|[0-9]+");
    private static final Set<String> STOP = Set.of("a", "an", "and", "are", "as", "at", "be", "by", "for", "from",
            "in", "is", "it", "of", "on", "or", "that", "the", "this", "to", "with", "type", "string", "object",
            "description", "properties", "schema", "schemas", "components", "ref", "content", "application", "json");
    private static final int MAX_TOKEN = 40;

    private Tokenizer() {
    }

    public static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher words = WORD.matcher(text);
        while (words.find()) {
            String word = words.group();
            List<String> parts = new ArrayList<>();
            Matcher camel = CAMEL.matcher(word);
            while (camel.find()) {
                parts.add(camel.group().toLowerCase(Locale.ROOT));
            }
            String joined = word.toLowerCase(Locale.ROOT);
            if (parts.size() > 1) {
                add(out, joined);
            }
            parts.forEach(p -> add(out, p));
            if (parts.isEmpty()) {
                add(out, joined);
            }
        }
        return out;
    }

    /** Space-separated tokens, for the stored full-text column. */
    public static String normalizedText(String text) {
        return String.join(" ", tokens(text));
    }

    private static void add(List<String> out, String token) {
        if (token.length() > 1 && token.length() <= MAX_TOKEN && !STOP.contains(token)) {
            out.add(token);
        }
    }
}
