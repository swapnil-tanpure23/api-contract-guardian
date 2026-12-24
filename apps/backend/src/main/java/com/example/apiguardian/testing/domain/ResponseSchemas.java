package com.example.apiguardian.testing.domain;

import com.example.apiguardian.specification.domain.Constraints;
import com.example.apiguardian.specification.domain.SchemaNode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;

/**
 * The base contract's response as its client understands it. Tolerant on purpose: unknown extra
 * properties are accepted, {@code oneOf} is checked as {@code anyOf}, and {@code pattern} is left
 * out (a hostile pattern could stall the validator).
 */
final class ResponseSchemas {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final int MAX_PATHS = 50;

    private ResponseSchemas() {
    }

    static ObjectNode jsonSchema(SchemaNode node) {
        ObjectNode out = F.objectNode();
        if (node == null || node.circularRef()) {
            return out; // not checked further
        }
        if (!node.types().isEmpty()) {
            ArrayNode types = out.putArray("type");
            node.types().forEach(types::add);
        }
        if (node.enumValues() != null) {
            ArrayNode values = out.putArray("enum");
            node.enumValues().forEach(v -> values.add(ValueSynthesizer.typed(node, v)));
            if (node.isNullable() && !node.enumValues().contains("null")) {
                values.addNull();
            }
        }
        if (!node.properties().isEmpty()) {
            ObjectNode properties = out.putObject("properties");
            node.properties().forEach((name, p) -> {
                if (!p.isWriteOnly()) {
                    properties.set(name, jsonSchema(p));
                }
            });
        }
        List<String> required = node.required().stream()
                .filter(n -> node.properties().get(n) == null || !node.properties().get(n).isWriteOnly()).toList();
        if (!required.isEmpty()) {
            ArrayNode r = out.putArray("required");
            required.forEach(r::add);
        }
        if (node.items() != null) {
            out.set("items", jsonSchema(node.items()));
        }
        Constraints c = node.constraints();
        if (c.minimum() != null) {
            out.put(c.minimum().exclusive() ? "exclusiveMinimum" : "minimum", c.minimum().value());
        }
        if (c.maximum() != null) {
            out.put(c.maximum().exclusive() ? "exclusiveMaximum" : "maximum", c.maximum().value());
        }
        put(out, "minLength", c.minLength());
        put(out, "maxLength", c.maxLength());
        put(out, "minItems", c.minItems());
        put(out, "maxItems", c.maxItems());
        ArrayNode all = F.arrayNode();
        for (String keyword : List.of("oneOf", "anyOf")) {
            List<SchemaNode> members = node.variants().getOrDefault(keyword, List.of());
            if (!members.isEmpty()) {
                ArrayNode any = F.arrayNode();
                members.forEach(m -> any.add((JsonNode) jsonSchema(m)));
                all.add(F.objectNode().set("anyOf", any));
            }
        }
        if (!all.isEmpty()) {
            out.set("allOf", all);
        }
        return out;
    }

    private static void put(ObjectNode out, String key, Integer value) {
        if (value != null) {
            out.put(key, value);
        }
    }

    /**
     * Optional properties the base contract returns and the head contract no longer mentions. The
     * schema alone would accept their absence. Required ones are already checked by the schema.
     */
    static List<List<String>> droppedOptional(SchemaNode base, SchemaNode head) {
        List<List<String>> out = new ArrayList<>();
        collect(base, head, List.of(), out);
        return out;
    }

    private static void collect(SchemaNode base, SchemaNode head, List<String> at, List<List<String>> out) {
        if (base == null || head == null || base.circularRef() || head.circularRef() || out.size() >= MAX_PATHS) {
            return;
        }
        base.properties().forEach((name, b) -> {
            List<String> path = append(at, name);
            SchemaNode h = head.properties().get(name);
            if (h != null) {
                collect(b, h, path, out);
            } else if (!b.isWriteOnly() && !base.required().contains(name) && out.size() < MAX_PATHS) {
                out.add(path);
            }
        });
        collect(base.items(), head.items(), append(at, "*"), out);
    }

    static List<String> append(List<String> path, String segment) {
        List<String> out = new ArrayList<>(path);
        out.add(segment);
        return List.copyOf(out);
    }
}
