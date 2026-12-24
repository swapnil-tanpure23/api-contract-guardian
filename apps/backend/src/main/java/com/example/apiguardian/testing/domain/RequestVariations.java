package com.example.apiguardian.testing.domain;

import com.example.apiguardian.specification.domain.Constraints;
import com.example.apiguardian.specification.domain.SchemaNode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Request values the base contract accepts and the head contract no longer does. Each becomes one
 * boundary test.
 */
final class RequestVariations {

    /**
     * @param location same notation as {@code ContractFinding.location}, to link test and finding
     * @param path     where the value goes, relative to the schema's root
     */
    record Variation(String location, List<String> path, JsonNode value, String description) {
    }

    private static final int MAX_PER_ENUM = 5;
    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    private RequestVariations() {
    }

    static List<Variation> between(String location, SchemaNode base, SchemaNode head) {
        List<Variation> out = new ArrayList<>();
        collect(location, base, head, List.of(), out);
        return out;
    }

    private static void collect(String at, SchemaNode base, SchemaNode head, List<String> path, List<Variation> out) {
        if (base == null || head == null || base.circularRef() || head.circularRef()) {
            return;
        }
        if (!base.nonNullTypes().isEmpty() && !head.nonNullTypes().isEmpty()
                && base.nonNullTypes().stream().noneMatch(t -> accepts(head, t))) {
            minimal(base, at, path, "keeps the type " + String.join("/", base.nonNullTypes()), out);
            return;
        }
        if (base.isNullable() && !head.isNullable()) {
            out.add(new Variation(at, path, F.nullNode(), "null is still accepted"));
        }
        if (head.enumValues() != null) {
            if (base.enumValues() != null) {
                base.enumValues().stream().filter(v -> !head.enumValues().contains(v) && !"null".equals(v))
                        .limit(MAX_PER_ENUM)
                        .forEach(v -> out.add(new Variation(at, path, ValueSynthesizer.typed(base, v),
                                "value " + shorten(v) + " is still accepted")));
            } else {
                List<Variation> free = new ArrayList<>();
                minimal(base, at, path, "a value outside the new enum is still accepted", free);
                free.stream().filter(v -> !head.enumValues().contains(v.value().asText())).forEach(out::add);
            }
        } else if (base.enumValues() == null) {
            constraints(at, base, head, path, out);
        }
        base.properties().forEach((name, b) -> {
            if (b.isReadOnly()) {
                return;
            }
            SchemaNode h = head.properties().get(name);
            List<String> child = ResponseSchemas.append(path, name);
            if (h == null) {
                if (base.required().contains(name)) {
                    return; // the smallest request already contains it
                }
                minimal(b, at + "." + name, child, "the property is still accepted", out);
            } else {
                collect(at + "." + name, b, h, child, out);
            }
        });
        collect(at + "[]", base.items(), head.items(), ResponseSchemas.append(path, "*"), out);
    }

    private static boolean accepts(SchemaNode head, String type) {
        return head.types().contains(type) || ("integer".equals(type) && head.types().contains("number"));
    }

    private static void minimal(SchemaNode base, String at, List<String> path, String description,
                                List<Variation> out) {
        try {
            out.add(new Variation(at, path, ValueSynthesizer.minimal(base), description));
        } catch (ValueSynthesizer.Unsupported e) {
            // The operation's base-client test reports the gap if the value is required.
        }
    }

    private static void constraints(String at, SchemaNode base, SchemaNode head, List<String> path,
                                    List<Variation> out) {
        Constraints b = base.constraints();
        Constraints h = head.constraints();
        if (b.equals(h)) {
            return;
        }
        String type = String.valueOf(ValueSynthesizer.type(base));
        if (type.equals("integer") || type.equals("number")) {
            boolean integer = type.equals("integer");
            numbers(b, h, true, integer).findFirst().ifPresent(v -> out.add(new Variation(at, path,
                    ValueSynthesizer.numberNode(v, integer), v.toPlainString() + " is still accepted")));
            numbers(b, h, false, integer).findFirst().ifPresent(v -> out.add(new Variation(at, path,
                    ValueSynthesizer.numberNode(v, integer), v.toPlainString() + " is still accepted")));
        } else if (type.equals("string") && b.pattern() == null && base.format() == null) {
            Stream.of(plus(h.minLength(), -1), plus(h.maxLength(), 1)).filter(Objects::nonNull)
                    .filter(n -> n >= 0 && n <= ValueSynthesizer.MAX_STRING && fits(n, b) && !fits(n, h))
                    .forEach(n -> out.add(new Variation(at, path, F.textNode("x".repeat(n)),
                            "a string of length " + n + " is still accepted")));
        }
    }

    /** Values just outside the head's bound that the base still admits. */
    private static Stream<BigDecimal> numbers(Constraints b, Constraints h, boolean lower, boolean integer) {
        Constraints.Bound headBound = lower ? h.minimum() : h.maximum();
        Constraints.Bound baseBound = lower ? b.minimum() : b.maximum();
        if (headBound == null) {
            return Stream.empty();
        }
        BigDecimal step = lower ? BigDecimal.ONE.negate() : BigDecimal.ONE;
        return Stream.of(headBound.value(), headBound.value().add(step), baseBound == null ? null : baseBound.value())
                .filter(Objects::nonNull)
                .filter(v -> !integer || v.stripTrailingZeros().scale() <= 0)
                .filter(v -> ValueSynthesizer.within(v, b) && !ValueSynthesizer.within(v, h));
    }

    private static boolean fits(int length, Constraints c) {
        return (c.minLength() == null || length >= c.minLength()) && (c.maxLength() == null || length <= c.maxLength());
    }

    private static Integer plus(Integer n, int d) {
        return n == null || n == Integer.MAX_VALUE ? null : Integer.valueOf(n + d);
    }

    private static String shorten(String v) {
        return v.length() <= 40 ? v : v.substring(0, 39) + "…";
    }
}
