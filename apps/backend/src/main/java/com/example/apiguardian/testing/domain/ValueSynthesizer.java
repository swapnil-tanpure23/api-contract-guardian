package com.example.apiguardian.testing.domain;

import com.example.apiguardian.specification.domain.Constraints;
import com.example.apiguardian.specification.domain.SchemaNode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Set;

/** Builds the smallest value a schema accepts. Deterministic: the same schema gives the same value. */
final class ValueSynthesizer {

    static final int MAX_STRING = 10_000;
    private static final int MAX_ITEMS = 100;
    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    /** The schema needs a value this generator cannot build. */
    static final class Unsupported extends Exception {
        Unsupported(String reason) {
            super(reason, null, false, false);
        }
    }

    private ValueSynthesizer() {
    }

    static JsonNode minimal(SchemaNode node) throws Unsupported {
        return at(node, List.of(), null);
    }

    /** The smallest value that contains {@code value} at {@code path} ({@code *} enters array items). */
    static JsonNode at(SchemaNode node, List<String> path, JsonNode value) throws Unsupported {
        if (value != null && path.isEmpty()) {
            return value;
        }
        if (node == null) {
            return F.textNode("value");
        }
        if (node.circularRef()) {
            throw new Unsupported("a recursive schema is required");
        }
        if (node.variants().containsKey("not")) {
            throw new Unsupported("a value is constrained by \"not\"");
        }
        String type = type(node);
        if (type == null && node.enumValues() == null) {
            for (String keyword : List.of("oneOf", "anyOf")) {
                List<SchemaNode> members = node.variants().getOrDefault(keyword, List.of());
                if (!members.isEmpty()) {
                    return at(members.getFirst(), path, value);
                }
            }
        } else if (!node.variants().isEmpty()) {
            throw new Unsupported("a schema combines its own fields with oneOf or anyOf");
        }
        if (node.enumValues() != null) {
            return node.enumValues().stream().filter(v -> !"null".equals(v)).findFirst()
                    .map(v -> typed(node, v)).orElseThrow(() -> new Unsupported("an enum has no usable value"));
        }
        return switch (type == null ? "string" : type) {
            case "object" -> object(node, path, value);
            case "array" -> array(node, path, value);
            case "boolean" -> F.booleanNode(true);
            case "integer" -> number(node.constraints(), true);
            case "number" -> number(node.constraints(), false);
            default -> string(node);
        };
    }

    private static JsonNode object(SchemaNode node, List<String> path, JsonNode value) throws Unsupported {
        ObjectNode out = F.objectNode();
        String target = path.isEmpty() ? null : path.getFirst();
        for (var e : node.properties().entrySet()) {
            if (e.getKey().equals(target)) {
                out.set(target, at(e.getValue(), path.subList(1, path.size()), value));
            } else if (node.required().contains(e.getKey()) && !e.getValue().isReadOnly()) {
                out.set(e.getKey(), minimal(e.getValue()));
            }
        }
        if (path.size() == 1 && !node.properties().containsKey(target)) {
            out.set(target, value); // a property this schema no longer knows
        }
        for (String name : node.required()) {
            if (!out.has(name) && !node.properties().containsKey(name)) {
                out.put(name, "value");
            }
        }
        Integer min = node.constraints().minProperties();
        if (min != null && out.size() < min) {
            throw new Unsupported("an object needs more properties than the contract names");
        }
        return out;
    }

    private static JsonNode array(SchemaNode node, List<String> path, JsonNode value) throws Unsupported {
        ArrayNode out = F.arrayNode();
        Constraints c = node.constraints();
        int count = Math.max(c.minItems() == null ? 0 : c.minItems(), path.isEmpty() ? 0 : 1);
        if (count > MAX_ITEMS || (count > 1 && Boolean.TRUE.equals(c.uniqueItems()))) {
            throw new Unsupported("an array needs many or unique items");
        }
        List<String> rest = path.isEmpty() ? path : path.subList(1, path.size());
        for (int i = 0; i < count; i++) {
            out.add(at(node.items(), rest, path.isEmpty() ? null : value));
        }
        return out;
    }

    private static JsonNode string(SchemaNode node) throws Unsupported {
        Constraints c = node.constraints();
        if (c.pattern() != null) {
            throw new Unsupported("a string must match a pattern");
        }
        String byFormat = switch (String.valueOf(node.format())) {
            case "date-time" -> "2026-01-01T00:00:00Z";
            case "date" -> "2026-01-01";
            case "uuid" -> "00000000-0000-4000-8000-000000000001";
            case "email" -> "contract-test@example.com";
            case "uri", "url" -> "https://example.com/contract-test";
            case "byte" -> "dGVzdA==";
            case "time" -> "00:00:00Z";
            case "ipv4" -> "192.0.2.1";
            case "ipv6" -> "2001:db8::1";
            case "hostname" -> "example.com";
            default -> "contract-test";
        };
        int min = c.minLength() == null ? 0 : c.minLength();
        int max = c.maxLength() == null ? Integer.MAX_VALUE : c.maxLength();
        if (byFormat.length() >= min && byFormat.length() <= max) {
            return F.textNode(byFormat);
        }
        if (min > MAX_STRING) {
            throw new Unsupported("a very long string is required");
        }
        if (node.format() != null && !byFormat.equals("contract-test")) {
            throw new Unsupported("a formatted string has unusual length limits");
        }
        String s = "contract-test";
        return F.textNode(s.length() < min ? s + "x".repeat(min - s.length()) : s.substring(0, Math.min(s.length(), max)));
    }

    private static JsonNode number(Constraints c, boolean integer) throws Unsupported {
        BigDecimal v = BigDecimal.ONE;
        if (!within(v, c)) {
            BigDecimal low = c.minimum() == null ? null : c.minimum().value();
            BigDecimal high = c.maximum() == null ? null : c.maximum().value();
            v = low != null ? (integer ? low.setScale(0, RoundingMode.CEILING) : low) : high;
            if (integer && low == null) {
                v = high.setScale(0, RoundingMode.FLOOR);
            }
            if (!within(v, c)) { // an exclusive bound
                v = !integer && low != null && high != null ? low.add(high).divide(BigDecimal.TWO)
                        : low != null ? v.add(BigDecimal.ONE) : v.subtract(BigDecimal.ONE);
            }
            if (!within(v, c)) {
                throw new Unsupported("a number has no value within its bounds");
            }
        }
        return numberNode(v, integer);
    }

    static JsonNode numberNode(BigDecimal v, boolean integer) {
        return integer ? F.numberNode(v.toBigInteger()) : F.numberNode(v);
    }

    static boolean within(BigDecimal v, Constraints c) {
        if (c.minimum() != null) {
            int cmp = v.compareTo(c.minimum().value());
            if (cmp < 0 || (cmp == 0 && c.minimum().exclusive())) {
                return false;
            }
        }
        if (c.maximum() != null) {
            int cmp = v.compareTo(c.maximum().value());
            return cmp < 0 || (cmp == 0 && !c.maximum().exclusive());
        }
        return true;
    }

    /** The JSON type to generate, or null when the schema does not say. */
    static String type(SchemaNode node) {
        Set<String> types = node.nonNullTypes();
        if (types.size() == 1) {
            return types.iterator().next();
        }
        if (!node.properties().isEmpty() || types.contains("object")) {
            return "object";
        }
        if (node.items() != null) {
            return "array";
        }
        return types.isEmpty() ? null : types.contains("string") ? "string" : types.iterator().next();
    }

    /** An enum value in the schema's type (the canonical model keeps enum values as text). */
    static JsonNode typed(SchemaNode node, String value) {
        if ("null".equals(value) && node.isNullable()) {
            return F.nullNode();
        }
        Set<String> types = node.nonNullTypes();
        if (types.contains("string") || types.isEmpty()) {
            return F.textNode(value);
        }
        try {
            if (types.contains("integer")) {
                return F.numberNode(new BigDecimal(value).toBigIntegerExact());
            }
            if (types.contains("number")) {
                return F.numberNode(new BigDecimal(value));
            }
        } catch (ArithmeticException | NumberFormatException e) {
            return F.textNode(value);
        }
        return types.contains("boolean") ? F.booleanNode(Boolean.parseBoolean(value)) : F.textNode(value);
    }
}
