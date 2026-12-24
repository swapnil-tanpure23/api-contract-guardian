package com.example.apiguardian.testing.domain;

import com.example.apiguardian.specification.domain.MediaType;
import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.specification.domain.Operation;
import com.example.apiguardian.specification.domain.OperationKey;
import com.example.apiguardian.specification.domain.Parameter;
import com.example.apiguardian.specification.domain.ParameterKey;
import com.example.apiguardian.specification.domain.Response;
import com.example.apiguardian.specification.domain.SchemaNode;
import com.example.apiguardian.testing.domain.TestDefinition.BodyCheck;
import com.example.apiguardian.testing.domain.TestDefinition.Expect;
import com.example.apiguardian.testing.domain.TestDefinition.Kind;
import com.example.apiguardian.testing.domain.TestDefinition.Param;
import com.example.apiguardian.testing.domain.TestDefinition.Request;
import com.example.apiguardian.testing.domain.TestSuite.Gap;
import com.example.apiguardian.testing.domain.ValueSynthesizer.Unsupported;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Derives contract tests from the base and head contracts and the findings between them. Only
 * operations with a risky finding are tested. Pure and deterministic; no model is involved
 * (ADR 0011).
 */
public final class ContractTestGenerator {

    public static final String GENERATOR = "contract-tests-v1";
    public static final int MAX_TESTS = 100;
    private static final int MAX_SCHEMA_CHARS = 100_000;
    private static final Set<String> RISKY = Set.of("BREAKING", "POTENTIALLY_BREAKING", "UNKNOWN");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD");
    /** OpenAPI says header parameters with these names are ignored. */
    private static final Set<String> RESERVED_HEADERS = Set.of("accept", "content-type", "authorization");

    /** The finding fields the generator needs. */
    public record FindingRef(String fingerprint, String operation, String location, String direction,
                             String compatibility) {
    }

    /** A base operation being tested, with what the rest of the generator needs to know about it. */
    private record Subject(Operation base, Operation head, List<FindingRef> findings) {
        String name() {
            return base.displayName();
        }

        boolean mutating() {
            return !SAFE_METHODS.contains(base.method());
        }

        List<String> fingerprints(String... directions) {
            return findings.stream().filter(f -> List.of(directions).contains(f.direction()))
                    .map(FindingRef::fingerprint).toList();
        }
    }

    private final List<TestDefinition> tests = new ArrayList<>();
    private final Set<Gap> gaps = new LinkedHashSet<>();

    private ContractTestGenerator() {
    }

    public static TestSuite generate(NormalizedContract base, NormalizedContract head,
                                     Collection<FindingRef> findings) {
        return new ContractTestGenerator().run(base, head, findings);
    }

    private TestSuite run(NormalizedContract base, NormalizedContract head, Collection<FindingRef> findings) {
        List<FindingRef> open = new ArrayList<>(findings.stream()
                .filter(f -> RISKY.contains(f.compatibility())).toList());
        for (Map.Entry<OperationKey, Operation> e : base.operations().entrySet()) {
            Operation headOp = counterpart(e.getKey(), e.getValue(), base, head);
            List<FindingRef> own = open.stream().filter(f -> f.operation().equals(e.getValue().displayName())
                    || (headOp != null && f.operation().equals(headOp.displayName()))).toList();
            if (!own.isEmpty()) {
                open.removeAll(own);
                operation(new Subject(e.getValue(), headOp, own));
            }
        }
        open.stream().map(FindingRef::operation).distinct().forEach(op ->
                gaps.add(new Gap(op, "The change does not belong to one operation of the base contract")));
        List<TestDefinition> numbered = new ArrayList<>();
        for (TestDefinition t : tests) {
            if (numbered.size() == MAX_TESTS) {
                gaps.add(new Gap(t.operation(), "The suite is limited to " + MAX_TESTS + " tests"));
                continue;
            }
            numbered.add(new TestDefinition("T" + (numbered.size() + 1), t.name(), t.kind(), t.operation(),
                    t.findings(), t.mutating(), t.request(), t.expect()));
        }
        return new TestSuite(GENERATOR, numbered, List.copyOf(gaps));
    }

    /** The same operation in the head contract: same path, or moved but with the same operationId. */
    private static Operation counterpart(OperationKey key, Operation op, NormalizedContract base,
                                         NormalizedContract head) {
        Operation same = head.operations().get(key);
        if (same != null || op.operationId() == null) {
            return same;
        }
        List<Operation> moved = head.operations().entrySet().stream()
                .filter(e -> !base.operations().containsKey(e.getKey())
                        && op.operationId().equals(e.getValue().operationId()))
                .map(Map.Entry::getValue).toList();
        return moved.size() == 1 ? moved.getFirst() : null;
    }

    private void operation(Subject s) {
        Optional<MediaType> body = jsonBody(s, s.base());
        if (body == null) {
            return; // recorded as a gap
        }
        Request valid;
        try {
            valid = request(s.base(), body.orElse(null), null);
        } catch (Unsupported e) {
            gaps.add(new Gap(s.name(), "No valid request could be built: " + e.getMessage()));
            return;
        }
        Expect works = success(s);
        boolean responseOnly = s.findings().stream().allMatch(f -> "RESPONSE".equals(f.direction()));
        add(s, responseOnly ? Kind.SERIALIZATION : Kind.POSITIVE,
                responseOnly ? "An existing client can still read the response" : "An existing client's request still works",
                s.fingerprints("REQUEST", "OPERATION", "RESPONSE"), valid, works);
        if (s.head() != null) {
            isolated(s, works);
        }
    }

    /**
     * Tests of one aspect each. Their requests follow the head contract in everything else, so a
     * refusal is about that aspect and not about another change to the same operation.
     */
    private void isolated(Subject s, Expect works) {
        Optional<MediaType> body = jsonBody(s, s.head());
        if (body == null) {
            return;
        }
        boundaries(s, body.orElse(null), works);
        Request valid;
        try {
            valid = request(s.head(), body.orElse(null), null);
        } catch (Unsupported e) {
            gaps.add(new Gap(s.name(), "No valid request for the head contract could be built: " + e.getMessage()));
            return;
        }
        negative(s, body.orElse(null), valid);
        if (secured(s.base())) {
            add(s, Kind.AUTHENTICATION, "A request without credentials is refused", List.of(),
                    new Request(valid.method(), valid.path(), valid.parameters(), valid.contentType(), valid.body(),
                            false), new Expect(List.of("401", "403"), Map.of()));
        }
    }

    private static boolean secured(Operation op) {
        return op.security() != null && !op.security().isEmpty()
                && op.security().stream().noneMatch(r -> r.isAnonymous());
    }

    /** The JSON body to send, empty when the operation needs none, or null when it is not JSON. */
    private Optional<MediaType> jsonBody(Subject s, Operation op) {
        if (op.requestBody() == null) {
            return Optional.empty();
        }
        Optional<MediaType> json = json(op.requestBody().content().values());
        if (json.isEmpty() && op.requestBody().required()) {
            gaps.add(new Gap(s.name(), "The request body is not JSON"));
            return null;
        }
        return json;
    }

    private static Optional<MediaType> json(Collection<MediaType> content) {
        return content.stream().filter(m -> isJson(m.name())).findFirst();
    }

    private static boolean isJson(String mediaType) {
        String type = mediaType.split(";")[0].strip().toLowerCase(java.util.Locale.ROOT);
        return type.equals("application/json") || type.endsWith("+json");
    }

    // ------------------------------------------------------------------ requests

    /** Where one value of the request is replaced: a parameter, or a place in the body. */
    private record Change(ParameterKey parameter, List<String> path, JsonNode value) {
    }

    private Request request(Operation op, MediaType body, Change change) throws Unsupported {
        List<Param> params = new ArrayList<>();
        for (Parameter p : op.parameters().values()) {
            boolean changed = change != null && p.key().equals(change.parameter());
            if ((!p.required() && !changed)
                    || ("header".equals(p.key().location()) && RESERVED_HEADERS.contains(p.key().name()))) {
                continue;
            }
            if ("cookie".equals(p.key().location())) {
                throw new Unsupported("a cookie parameter is required");
            }
            JsonNode value = changed ? ValueSynthesizer.at(p.schema(), change.path(), change.value())
                    : ValueSynthesizer.minimal(p.schema());
            params.add(new Param(p.key().location(), p.key().name(), values(p, value),
                    !changed && synthetic(p.schema())));
        }
        JsonNode payload = null;
        if (body != null) {
            boolean changed = change != null && change.parameter() == null;
            payload = changed ? ValueSynthesizer.at(body.schema(), change.path(), change.value())
                    : body.schema() == null ? com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                    : ValueSynthesizer.minimal(body.schema());
        }
        return new Request(op.method(), op.rawPath(), params, body == null ? null : body.name(), payload,
                secured(op));
    }

    private static boolean synthetic(SchemaNode schema) {
        return schema == null || (schema.enumValues() == null && !"boolean".equals(ValueSynthesizer.type(schema)));
    }

    private static List<String> values(Parameter p, JsonNode value) throws Unsupported {
        if (value.isNull()) {
            throw new Unsupported("a parameter cannot carry null");
        }
        if (value.isValueNode()) {
            return List.of(value.asText());
        }
        boolean repeated = "query".equals(p.key().location()) && !Boolean.FALSE.equals(p.explode())
                && (p.style() == null || "form".equalsIgnoreCase(p.style()));
        if (!value.isArray() || !repeated) {
            throw new Unsupported("a parameter has a complex serialization");
        }
        List<String> out = new ArrayList<>();
        value.forEach(v -> out.add(v.asText()));
        return out;
    }

    // ------------------------------------------------------------------ test kinds

    private void boundaries(Subject s, MediaType headBody, Expect works) {
        s.base().parameters().forEach((key, p) -> {
            Parameter h = s.head().parameters().get(key);
            if (h != null) {
                RequestVariations.between("parameter " + key, p.schema(), h.schema())
                        .forEach(v -> boundary(s, headBody, works, v, key));
            }
        });
        MediaType body = headBody == null || s.base().requestBody() == null ? null
                : s.base().requestBody().content().get(headBody.name());
        if (body != null) {
            RequestVariations.between("request.body[" + body.name() + "]", body.schema(), headBody.schema())
                    .forEach(v -> boundary(s, headBody, works, v, null));
        }
    }

    private void boundary(Subject s, MediaType body, Expect works, RequestVariations.Variation v, ParameterKey key) {
        try {
            Request r = request(s.head(), body, new Change(key, v.path(), v.value()));
            List<String> exact = s.findings().stream().filter(f -> v.location().equals(f.location()))
                    .map(FindingRef::fingerprint).toList();
            add(s, Kind.BOUNDARY, place(v.location()) + ": " + v.description(), exact, r,
                    new Expect(works.statuses(), Map.of()));
        } catch (Unsupported e) {
            gaps.add(new Gap(s.name(), v.location() + " could not be tested: " + e.getMessage()));
        }
    }

    /** {@code request.body[application/json].currency} reads better as {@code currency}. */
    private static String place(String location) {
        String out = location.replaceFirst("^request\\.body\\[[^\\]]*\\]\\.?", "");
        return out.isEmpty() ? "Request body" : out;
    }

    /** Leaving out something both contracts require must be refused, so validation is really on. */
    private void negative(Subject s, MediaType body, Request valid) {
        if (s.fingerprints("REQUEST").isEmpty()) {
            return;
        }
        Expect refused = new Expect(List.of("400", "422"), Map.of());
        if (valid.body() instanceof ObjectNode o && body.schema() != null) {
            MediaType base = s.base().requestBody() == null ? null : s.base().requestBody().content().get(body.name());
            Optional<String> name = base == null || base.schema() == null ? Optional.empty()
                    : base.schema().required().stream()
                    .filter(n -> o.has(n) && body.schema().required().contains(n)).findFirst();
            if (name.isPresent()) {
                ObjectNode without = o.deepCopy();
                without.remove(name.get());
                add(s, Kind.NEGATIVE, "A request without " + name.get() + " is refused", List.of(),
                        new Request(valid.method(), valid.path(), valid.parameters(), valid.contentType(), without,
                                valid.sendCredentials()), refused);
                return;
            }
        }
        valid.parameters().stream().filter(p -> "query".equals(p.in()) && s.base().parameters().values().stream()
                .anyMatch(b -> b.required() && b.key().toString().equals("query:" + p.name()))).findFirst().ifPresent(p ->
                add(s, Kind.NEGATIVE, "A request without " + p.name() + " is refused", List.of(),
                        new Request(valid.method(), valid.path(),
                                valid.parameters().stream().filter(x -> !x.equals(p)).toList(), valid.contentType(),
                                valid.body(), valid.sendCredentials()), refused));
    }

    private Expect success(Subject s) {
        List<String> statuses = new ArrayList<>();
        Map<String, BodyCheck> bodies = new LinkedHashMap<>();
        for (Response r : s.base().responses().values()) {
            if (!r.isSuccess()) {
                continue;
            }
            statuses.add(r.statusCode());
            json(r.content().values()).ifPresent(m -> {
                JsonNode schema = ResponseSchemas.jsonSchema(m.schema());
                if (schema.toString().length() > MAX_SCHEMA_CHARS) {
                    gaps.add(new Gap(s.name(), "The response schema is too large to check"));
                    return;
                }
                Response h = s.head() == null ? null : s.head().responses().get(r.statusCode());
                MediaType headType = h == null ? null : h.content().get(m.name());
                bodies.put(r.statusCode(), new BodyCheck(schema, headType == null ? List.of()
                        : ResponseSchemas.droppedOptional(m.schema(), headType.schema())));
            });
        }
        return new Expect(statuses.isEmpty() ? List.of("2XX") : statuses, bodies);
    }

    private void add(Subject s, Kind kind, String name, List<String> findings, Request request, Expect expect) {
        tests.add(new TestDefinition(null, name, kind, s.name(), findings, s.mutating(), request, expect));
    }
}
