package com.example.apiguardian.knowledge.domain;

import com.example.apiguardian.dependency.domain.FindingRef;
import com.example.apiguardian.specification.domain.SourceLocator.SourceIndex;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;

/**
 * Splits an OpenAPI document into semantic chunks (ADR 0009): one per operation, one per component
 * schema. Text is the entity's own subtree rendered as YAML, so descriptions and examples are kept;
 * large schemas are split into property groups that each stay within the budget.
 */
public final class SpecChunker {

    /** Characters per chunk. Chunks are trimmed again when sent as context. */
    public static final int MAX_CHUNK_CHARS = 3000;
    public static final int MAX_CHUNKS = 5000;
    private static final Set<String> METHODS = Set.of("get", "put", "post", "delete", "options", "head", "patch",
            "trace");

    private final ObjectMapper yaml;

    public SpecChunker(int maxDocumentChars) {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(Math.max(maxDocumentChars, 1));
        options.setMaxAliasesForCollections(50);
        options.setNestingDepthLimit(200);
        this.yaml = new ObjectMapper(YAMLFactory.builder().loaderOptions(options)
                .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
                .build());
    }

    public List<Chunk> chunk(String document, SourceIndex lines) {
        JsonNode root;
        try {
            root = yaml.readTree(document);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Specification cannot be read for indexing", e);
        }
        List<Chunk> chunks = new ArrayList<>();
        JsonNode paths = root == null ? null : root.get("paths");
        if (paths != null && paths.isObject()) {
            for (Iterator<Map.Entry<String, JsonNode>> it = paths.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> path = it.next();
                if (!path.getValue().isObject()) {
                    continue;
                }
                JsonNode shared = path.getValue().get("parameters");
                for (Iterator<Map.Entry<String, JsonNode>> ops = path.getValue().fields(); ops.hasNext(); ) {
                    Map.Entry<String, JsonNode> op = ops.next();
                    if (METHODS.contains(op.getKey()) && op.getValue().isObject()) {
                        chunks.add(operation(path.getKey(), op.getKey(), op.getValue(), shared, lines));
                    }
                }
            }
        }
        JsonNode schemas = root == null ? null : root.path("components").get("schemas");
        if (schemas != null && schemas.isObject()) {
            for (Iterator<Map.Entry<String, JsonNode>> it = schemas.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> schema = it.next();
                chunks.addAll(schema(schema.getKey(), schema.getValue(), lines));
            }
        }
        if (chunks.size() > MAX_CHUNKS) {
            throw new IllegalArgumentException("Specification has more than " + MAX_CHUNKS + " indexable entities");
        }
        return chunks;
    }

    private Chunk operation(String path, String method, JsonNode node, JsonNode sharedParameters, SourceIndex lines) {
        String pointer = "/paths/" + escape(path) + "/" + method;
        String upper = method.toUpperCase(Locale.ROOT);
        String display = upper + " " + path;
        ObjectNode body = node.deepCopy();
        if (sharedParameters != null && sharedParameters.isArray() && !body.has("parameters")) {
            body.set("parameters", sharedParameters);
        }
        String text = bounded(display + "\n" + render(body));
        String operationKey = FindingRef.parseOperation(display).map(Object::toString).orElse(null);
        return new Chunk(ChunkKind.OPERATION, pointer, pointer, upper, path, operationKey,
                text(node.get("operationId")), null, null, lines.line(pointer), text);
    }

    private List<Chunk> schema(String name, JsonNode node, SourceIndex lines) {
        String pointer = "/components/schemas/" + escape(name);
        String full = "schema " + name + "\n" + render(node);
        Integer line = lines.line(pointer);
        if (full.length() <= MAX_CHUNK_CHARS || !node.path("properties").isObject()) {
            return List.of(new Chunk(ChunkKind.SCHEMA, pointer, pointer, null, null, null, null, name, null, line,
                    bounded(full)));
        }
        // Large schema: the schema's own keywords once, then its properties in groups within the budget.
        ObjectNode head = node.deepCopy();
        head.remove("properties");
        List<Chunk> parts = new ArrayList<>();
        ObjectNode group = yaml.createObjectNode();
        for (Iterator<Map.Entry<String, JsonNode>> it = node.get("properties").fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> p = it.next();
            ObjectNode candidate = group.deepCopy();
            candidate.set(p.getKey(), p.getValue());
            if (!group.isEmpty() && partText(name, head, candidate, parts.size() + 1).length() > MAX_CHUNK_CHARS) {
                parts.add(part(name, pointer, head, group, parts.size() + 1, line));
                group = yaml.createObjectNode();
            }
            group.set(p.getKey(), p.getValue());
        }
        if (!group.isEmpty()) {
            parts.add(part(name, pointer, head, group, parts.size() + 1, line));
        }
        return parts;
    }

    private Chunk part(String name, String pointer, ObjectNode head, ObjectNode properties, int n, Integer line) {
        return new Chunk(ChunkKind.SCHEMA, pointer + "#part" + n, pointer, null, null, null, null, name, null, line,
                bounded(partText(name, head, properties, n)));
    }

    private String partText(String name, ObjectNode head, ObjectNode properties, int n) {
        ObjectNode node = head.deepCopy();
        node.set("properties", properties);
        return "schema " + name + " (part " + n + ")\n" + render(node);
    }

    private String render(JsonNode node) {
        try {
            return yaml.writeValueAsString(node).strip();
        } catch (JsonProcessingException e) {
            return node.toString();
        }
    }

    private static String bounded(String text) {
        return text.length() <= MAX_CHUNK_CHARS ? text : text.substring(0, MAX_CHUNK_CHARS - 1) + "…";
    }

    private static String text(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    static String escape(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }
}
