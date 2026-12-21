package com.example.apiguardian.analysis.domain;

import com.example.apiguardian.specification.domain.Constraints;
import com.example.apiguardian.specification.domain.Header;
import com.example.apiguardian.specification.domain.MediaType;
import com.example.apiguardian.specification.domain.NormalizedContract;
import com.example.apiguardian.specification.domain.Operation;
import com.example.apiguardian.specification.domain.OperationKey;
import com.example.apiguardian.specification.domain.Parameter;
import com.example.apiguardian.specification.domain.ParameterKey;
import com.example.apiguardian.specification.domain.RequestBody;
import com.example.apiguardian.specification.domain.Response;
import com.example.apiguardian.specification.domain.SchemaNode;
import com.example.apiguardian.specification.domain.SecurityRequirement;
import com.example.apiguardian.specification.domain.SecurityScheme;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Deterministic semantic diff over the canonical model. Pure domain logic: no I/O, no framework.
 *
 * <p>The engine only reports <em>what</em> changed and on which side of the exchange
 * ({@link Direction}); whether that is breaking is decided by {@link CompatibilityRule}s.
 */
public class SemanticContractDiffEngine implements ContractDiffEngine {

    /** Effect of a constraint change on the set of accepted values. */
    public static final String NARROWED = "NARROWED";
    public static final String WIDENED = "WIDENED";
    public static final String CHANGED = "CHANGED";

    private static final String GLOBAL = "(components)";

    @Override
    public List<ContractChange> compare(NormalizedContract base, NormalizedContract head) {
        Collector out = new Collector();

        Map<OperationKey, Operation> removed = new TreeMap<>();
        Map<OperationKey, Operation> added = new TreeMap<>();
        for (Map.Entry<OperationKey, Operation> entry : base.operations().entrySet()) {
            Operation headOp = head.operations().get(entry.getKey());
            if (headOp == null) {
                removed.put(entry.getKey(), entry.getValue());
            } else {
                compareOperation(entry.getValue(), headOp, out);
            }
        }
        for (Map.Entry<OperationKey, Operation> entry : head.operations().entrySet()) {
            if (!base.operations().containsKey(entry.getKey())) {
                added.put(entry.getKey(), entry.getValue());
            }
        }

        // Pair removed/added operations that keep the same operationId: report a move, then diff contents.
        Map<String, Operation> addedById = new HashMap<>();
        added.values().stream().filter(o -> o.operationId() != null)
                .forEach(o -> addedById.merge(o.operationId(), o, (a, b) -> null));
        Set<Operation> moved = new java.util.HashSet<>();
        for (Operation baseOp : removed.values()) {
            Operation headOp = baseOp.operationId() == null ? null : addedById.get(baseOp.operationId());
            if (headOp != null && !moved.contains(headOp)) {
                moved.add(headOp);
                out.add(ChangeType.OPERATION_MOVED, Direction.OPERATION, baseOp.displayName(), "",
                        baseOp.pointer(), headOp.pointer(), baseOp.displayName(), headOp.displayName(),
                        Map.of("operationId", baseOp.operationId()));
                compareOperation(baseOp, headOp, out);
            } else {
                out.add(ChangeType.OPERATION_REMOVED, Direction.OPERATION, baseOp.displayName(), "",
                        baseOp.pointer(), null, baseOp.displayName(), null,
                        Map.of("deprecatedInBase", String.valueOf(baseOp.deprecated())));
            }
        }
        for (Operation headOp : added.values()) {
            if (!moved.contains(headOp)) {
                out.add(ChangeType.OPERATION_ADDED, Direction.OPERATION, headOp.displayName(), "",
                        null, headOp.pointer(), null, headOp.displayName(), Map.of());
            }
        }

        compareSecuritySchemes(base.securitySchemes(), head.securitySchemes(), out);
        return out.changes();
    }

    private void compareOperation(Operation base, Operation head, Collector out) {
        String op = head.displayName();

        if (!Objects.equals(base.operationId(), head.operationId())) {
            out.add(ChangeType.OPERATION_ID_CHANGED, Direction.OPERATION, op, "operationId",
                    base.pointer() + "/operationId", head.pointer() + "/operationId",
                    base.operationId(), head.operationId(), Map.of());
        }
        if (!base.deprecated() && head.deprecated()) {
            out.add(ChangeType.OPERATION_DEPRECATED, Direction.OPERATION, op, "deprecated",
                    base.pointer(), head.pointer(), "false", "true", Map.of());
        }

        compareParameters(op, base.parameters(), head.parameters(), out);
        compareRequestBody(op, base.requestBody(), head.requestBody(), out);
        compareResponses(op, base.responses(), head.responses(), out);
        compareSecurity(op, base, head, out);
    }

    // ---------------------------------------------------------------- parameters

    private void compareParameters(String op, SortedMap<ParameterKey, Parameter> base,
                                   SortedMap<ParameterKey, Parameter> head, Collector out) {
        for (Map.Entry<ParameterKey, Parameter> e : base.entrySet()) {
            Parameter b = e.getValue();
            Parameter h = head.get(e.getKey());
            String location = "parameter " + e.getKey();
            if (h == null) {
                out.add(ChangeType.PARAMETER_REMOVED, Direction.REQUEST, op, location, b.pointer(), null,
                        e.getKey().toString(), null, Map.of("location", e.getKey().location(), "required", String.valueOf(b.required())));
                continue;
            }
            if (b.required() != h.required()) {
                out.add(ChangeType.PARAMETER_REQUIRED_CHANGED, Direction.REQUEST, op, location, b.pointer(), h.pointer(),
                        String.valueOf(b.required()), String.valueOf(h.required()),
                        Map.of("nowRequired", String.valueOf(h.required())));
            }
            if (!b.deprecated() && h.deprecated()) {
                out.add(ChangeType.PARAMETER_DEPRECATED, Direction.REQUEST, op, location, b.pointer(), h.pointer(),
                        "false", "true", Map.of());
            }
            if (!Objects.equals(b.style(), h.style()) || !Objects.equals(b.explode(), h.explode())) {
                out.add(ChangeType.PARAMETER_SERIALIZATION_CHANGED, Direction.REQUEST, op, location, b.pointer(), h.pointer(),
                        "style=" + b.style() + ",explode=" + b.explode(), "style=" + h.style() + ",explode=" + h.explode(), Map.of());
            }
            compareSchema(op, location, Direction.REQUEST, b.schema(), h.schema(), out, new LinkedHashSet<>());
        }
        for (Map.Entry<ParameterKey, Parameter> e : head.entrySet()) {
            if (!base.containsKey(e.getKey())) {
                Parameter h = e.getValue();
                out.add(ChangeType.PARAMETER_ADDED, Direction.REQUEST, op, "parameter " + e.getKey(), null, h.pointer(),
                        null, e.getKey().toString(), Map.of("required", String.valueOf(h.required()), "location", e.getKey().location()));
            }
        }
    }

    // ---------------------------------------------------------------- request body

    private void compareRequestBody(String op, RequestBody base, RequestBody head, Collector out) {
        if (base == null && head == null) {
            return;
        }
        if (base == null) {
            out.add(ChangeType.REQUEST_BODY_ADDED, Direction.REQUEST, op, "request.body", null, head.pointer(),
                    null, "present", Map.of("required", String.valueOf(head.required())));
            return;
        }
        if (head == null) {
            out.add(ChangeType.REQUEST_BODY_REMOVED, Direction.REQUEST, op, "request.body", base.pointer(), null,
                    "present", null, Map.of());
            return;
        }
        if (base.required() != head.required()) {
            out.add(ChangeType.REQUEST_BODY_REQUIRED_CHANGED, Direction.REQUEST, op, "request.body",
                    base.pointer(), head.pointer(), String.valueOf(base.required()), String.valueOf(head.required()),
                    Map.of("nowRequired", String.valueOf(head.required())));
        }
        compareContent(op, "request.body", Direction.REQUEST, base.content(), head.content(), out);
    }

    // ---------------------------------------------------------------- responses

    private void compareResponses(String op, SortedMap<String, Response> base, SortedMap<String, Response> head, Collector out) {
        for (Map.Entry<String, Response> e : base.entrySet()) {
            Response b = e.getValue();
            Response h = head.get(e.getKey());
            String location = "response " + e.getKey();
            if (h == null) {
                out.add(ChangeType.RESPONSE_STATUS_REMOVED, Direction.RESPONSE, op, location, b.pointer(), null,
                        e.getKey(), null, Map.of("success", String.valueOf(b.isSuccess())));
                continue;
            }
            compareContent(op, location, Direction.RESPONSE, b.content(), h.content(), out);
            compareHeaders(op, location, b.headers(), h.headers(), out);
        }
        for (Map.Entry<String, Response> e : head.entrySet()) {
            if (!base.containsKey(e.getKey())) {
                out.add(ChangeType.RESPONSE_STATUS_ADDED, Direction.RESPONSE, op, "response " + e.getKey(), null,
                        e.getValue().pointer(), null, e.getKey(), Map.of("success", String.valueOf(e.getValue().isSuccess())));
            }
        }
    }

    private void compareHeaders(String op, String responseLocation, SortedMap<String, Header> base,
                                SortedMap<String, Header> head, Collector out) {
        for (Map.Entry<String, Header> e : base.entrySet()) {
            Header b = e.getValue();
            Header h = head.get(e.getKey());
            String location = responseLocation + " header " + e.getKey();
            if (h == null) {
                out.add(ChangeType.RESPONSE_HEADER_REMOVED, Direction.RESPONSE, op, location, b.pointer(), null,
                        e.getKey(), null, Map.of("wasRequired", String.valueOf(b.required())));
                continue;
            }
            if (b.required() != h.required()) {
                out.add(ChangeType.RESPONSE_HEADER_REQUIRED_CHANGED, Direction.RESPONSE, op, location, b.pointer(),
                        h.pointer(), String.valueOf(b.required()), String.valueOf(h.required()),
                        Map.of("nowRequired", String.valueOf(h.required())));
            }
            compareSchema(op, location, Direction.RESPONSE, b.schema(), h.schema(), out, new LinkedHashSet<>());
        }
        for (Map.Entry<String, Header> e : head.entrySet()) {
            if (!base.containsKey(e.getKey())) {
                out.add(ChangeType.RESPONSE_HEADER_ADDED, Direction.RESPONSE, op, responseLocation + " header " + e.getKey(),
                        null, e.getValue().pointer(), null, e.getKey(), Map.of());
            }
        }
    }

    private void compareContent(String op, String location, Direction direction,
                                SortedMap<String, MediaType> base, SortedMap<String, MediaType> head, Collector out) {
        for (Map.Entry<String, MediaType> e : base.entrySet()) {
            MediaType h = head.get(e.getKey());
            String mediaLocation = location + "[" + e.getKey() + "]";
            if (h == null) {
                out.add(ChangeType.MEDIA_TYPE_REMOVED, direction, op, mediaLocation, e.getValue().pointer(), null,
                        e.getKey(), null, Map.of());
            } else {
                compareSchema(op, mediaLocation, direction, e.getValue().schema(), h.schema(), out, new LinkedHashSet<>());
            }
        }
        for (Map.Entry<String, MediaType> e : head.entrySet()) {
            if (!base.containsKey(e.getKey())) {
                out.add(ChangeType.MEDIA_TYPE_ADDED, direction, op, location + "[" + e.getKey() + "]", null,
                        e.getValue().pointer(), null, e.getKey(), Map.of());
            }
        }
    }

    // ---------------------------------------------------------------- schemas

    private void compareSchema(String op, String location, Direction dir, SchemaNode base, SchemaNode head,
                               Collector out, Set<String> visitedRefs) {
        if (base == null || head == null) {
            if (base != head) {
                out.add(ChangeType.TYPE_CHANGED, dir, op, location, pointer(base), pointer(head),
                        base == null ? "<no schema>" : describeTypes(base), head == null ? "<no schema>" : describeTypes(head),
                        Map.of("widened", String.valueOf(head == null)));
            }
            return;
        }
        if (base.circularRef() || head.circularRef()) {
            if (!Objects.equals(base.refName(), head.refName())) {
                out.add(ChangeType.TYPE_CHANGED, dir, op, location, base.pointer(), head.pointer(),
                        String.valueOf(base.refName()), String.valueOf(head.refName()), Map.of("widened", "false"));
            }
            return;
        }
        // Guard against re-walking the same recursive structure in one branch.
        String visitKey = base.pointer() + "->" + head.pointer();
        if (!visitedRefs.add(visitKey)) {
            return;
        }

        compareTypes(op, location, dir, base, head, out);
        compareEnum(op, location, dir, base, head, out);
        compareConstraints(op, location, dir, base, head, out);

        if (!base.isDeprecated() && head.isDeprecated()) {
            out.add(ChangeType.PROPERTY_DEPRECATED, dir, op, location, base.pointer(), head.pointer(), "false", "true", Map.of());
        }
        if (!Objects.equals(base.additionalProperties(), head.additionalProperties())) {
            out.add(ChangeType.ADDITIONAL_PROPERTIES_CHANGED, dir, op, location, base.pointer(), head.pointer(),
                    String.valueOf(base.additionalProperties()), String.valueOf(head.additionalProperties()),
                    Map.of("narrowed", String.valueOf("false".equals(head.additionalProperties()))));
        }
        compareVariants(op, location, dir, base, head, out, visitedRefs);
        compareProperties(op, location, dir, base, head, out, visitedRefs);

        if (base.items() != null || head.items() != null) {
            compareSchema(op, location + "[]", dir, base.items(), head.items(), out, visitedRefs);
        }
        visitedRefs.remove(visitKey);
    }

    private void compareTypes(String op, String location, Direction dir, SchemaNode base, SchemaNode head, Collector out) {
        SortedSet<String> bt = base.nonNullTypes();
        SortedSet<String> ht = head.nonNullTypes();
        if (!bt.equals(ht)) {
            out.add(ChangeType.TYPE_CHANGED, dir, op, location, base.pointer(), head.pointer(),
                    describe(bt), describe(ht), Map.of("widened", String.valueOf(isWidening(bt, ht))));
        } else if (!Objects.equals(base.format(), head.format())) {
            out.add(ChangeType.FORMAT_CHANGED, dir, op, location, base.pointer(), head.pointer(),
                    String.valueOf(base.format()), String.valueOf(head.format()), Map.of());
        }
        if (base.isNullable() != head.isNullable()) {
            out.add(ChangeType.NULLABLE_CHANGED, dir, op, location, base.pointer(), head.pointer(),
                    String.valueOf(base.isNullable()), String.valueOf(head.isNullable()),
                    Map.of("nowNullable", String.valueOf(head.isNullable())));
        }
    }

    /** Head accepts every value base accepted. An empty type set means "any type". */
    static boolean isWidening(SortedSet<String> base, SortedSet<String> head) {
        if (head.isEmpty()) {
            return true;
        }
        if (base.isEmpty()) {
            return false;
        }
        for (String type : base) {
            boolean covered = head.contains(type) || ("integer".equals(type) && head.contains("number"));
            if (!covered) {
                return false;
            }
        }
        return true;
    }

    private void compareEnum(String op, String location, Direction dir, SchemaNode base, SchemaNode head, Collector out) {
        List<String> be = base.enumValues();
        List<String> he = head.enumValues();
        if (be == null && he == null) {
            return;
        }
        if (be == null) {
            out.add(ChangeType.ENUM_CONSTRAINT_ADDED, dir, op, location, base.pointer(), head.pointer(), null, he.toString(), Map.of());
            return;
        }
        if (he == null) {
            out.add(ChangeType.ENUM_CONSTRAINT_REMOVED, dir, op, location, base.pointer(), head.pointer(), be.toString(), null, Map.of());
            return;
        }
        for (String value : new TreeSet<>(be)) {
            if (!he.contains(value)) {
                out.add(ChangeType.ENUM_VALUE_REMOVED, dir, op, location, base.pointer() + "/enum", head.pointer() + "/enum",
                        value, null, Map.of());
            }
        }
        for (String value : new TreeSet<>(he)) {
            if (!be.contains(value)) {
                out.add(ChangeType.ENUM_VALUE_ADDED, dir, op, location, base.pointer() + "/enum", head.pointer() + "/enum",
                        null, value, Map.of());
            }
        }
    }

    // ---------------------------------------------------------------- constraints

    private void compareConstraints(String op, String location, Direction dir, SchemaNode base, SchemaNode head,
                                    Collector out) {
        Constraints b = base.constraints();
        Constraints h = head.constraints();
        if (b.equals(h)) {
            return;
        }
        lowerBound(op, location, dir, base, head, "minimum", b.minimum(), h.minimum(), out);
        upperBound(op, location, dir, base, head, "maximum", b.maximum(), h.maximum(), out);
        lowerInt(op, location, dir, base, head, "minLength", b.minLength(), h.minLength(), out);
        upperInt(op, location, dir, base, head, "maxLength", b.maxLength(), h.maxLength(), out);
        lowerInt(op, location, dir, base, head, "minItems", b.minItems(), h.minItems(), out);
        upperInt(op, location, dir, base, head, "maxItems", b.maxItems(), h.maxItems(), out);
        lowerInt(op, location, dir, base, head, "minProperties", b.minProperties(), h.minProperties(), out);
        upperInt(op, location, dir, base, head, "maxProperties", b.maxProperties(), h.maxProperties(), out);
        if (!Objects.equals(b.pattern(), h.pattern())) {
            String effect = b.pattern() == null ? NARROWED : h.pattern() == null ? WIDENED : CHANGED;
            constraint(op, location, dir, base, head, "pattern", b.pattern(), h.pattern(), effect, out);
        }
        if (!Objects.equals(b.uniqueItems(), h.uniqueItems())) {
            constraint(op, location, dir, base, head, "uniqueItems", String.valueOf(b.uniqueItems() != null),
                    String.valueOf(h.uniqueItems() != null), h.uniqueItems() != null ? NARROWED : WIDENED, out);
        }
    }

    private void lowerBound(String op, String loc, Direction dir, SchemaNode bn, SchemaNode hn, String name,
                            Constraints.Bound b, Constraints.Bound h, Collector out) {
        if (Objects.equals(b, h)) {
            return;
        }
        String effect = b == null ? NARROWED : h == null ? WIDENED : h.isTighterLowerThan(b) ? NARROWED : WIDENED;
        constraint(op, loc, dir, bn, hn, name, str(b), str(h), effect, out);
    }

    private void upperBound(String op, String loc, Direction dir, SchemaNode bn, SchemaNode hn, String name,
                            Constraints.Bound b, Constraints.Bound h, Collector out) {
        if (Objects.equals(b, h)) {
            return;
        }
        String effect = b == null ? NARROWED : h == null ? WIDENED : h.isTighterUpperThan(b) ? NARROWED : WIDENED;
        constraint(op, loc, dir, bn, hn, name, str(b), str(h), effect, out);
    }

    private void lowerInt(String op, String loc, Direction dir, SchemaNode bn, SchemaNode hn, String name,
                          Integer b, Integer h, Collector out) {
        if (Objects.equals(b, h)) {
            return;
        }
        String effect = b == null ? NARROWED : h == null ? WIDENED : h > b ? NARROWED : WIDENED;
        constraint(op, loc, dir, bn, hn, name, str(b), str(h), effect, out);
    }

    private void upperInt(String op, String loc, Direction dir, SchemaNode bn, SchemaNode hn, String name,
                          Integer b, Integer h, Collector out) {
        if (Objects.equals(b, h)) {
            return;
        }
        String effect = b == null ? NARROWED : h == null ? WIDENED : h < b ? NARROWED : WIDENED;
        constraint(op, loc, dir, bn, hn, name, str(b), str(h), effect, out);
    }

    private void constraint(String op, String loc, Direction dir, SchemaNode bn, SchemaNode hn, String name,
                            String baseValue, String headValue, String effect, Collector out) {
        out.add(ChangeType.CONSTRAINT_CHANGED, dir, op, loc + " (" + name + ")", bn.pointer() + "/" + name,
                hn.pointer() + "/" + name, baseValue, headValue, Map.of("constraint", name, "effect", effect));
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }

    // ---------------------------------------------------------------- oneOf / anyOf / not

    private void compareVariants(String op, String location, Direction dir, SchemaNode base, SchemaNode head,
                                 Collector out, Set<String> visitedRefs) {
        if (base.variants().equals(head.variants())) {
            return;
        }
        Set<String> keywords = new TreeSet<>(base.variants().keySet());
        keywords.addAll(head.variants().keySet());
        for (String keyword : keywords) {
            List<SchemaNode> b = base.variants().get(keyword);
            List<SchemaNode> h = head.variants().get(keyword);
            if (Objects.equals(b, h)) {
                continue;
            }
            if (b == null || h == null || "not".equals(keyword)) {
                out.add(ChangeType.COMPOSITION_CHANGED, dir, op, location, base.pointer(), head.pointer(),
                        keyword + (b == null ? " absent" : "[" + b.size() + "]"),
                        keyword + (h == null ? " absent" : "[" + h.size() + "]"), Map.of("keyword", keyword));
                continue;
            }
            matchVariants(op, location, dir, keyword, b, h, out, visitedRefs);
        }
    }

    /**
     * Members are matched by component name ($ref); inline members are matched by position only
     * when both sides have the same number of inline members, otherwise reported as UNKNOWN.
     */
    private void matchVariants(String op, String location, Direction dir, String keyword, List<SchemaNode> base,
                               List<SchemaNode> head, Collector out, Set<String> visitedRefs) {
        Map<String, SchemaNode> baseRefs = byRef(base);
        Map<String, SchemaNode> headRefs = byRef(head);
        for (Map.Entry<String, SchemaNode> e : baseRefs.entrySet()) {
            SchemaNode h = headRefs.get(e.getKey());
            String memberLocation = location + "<" + keyword + ":" + e.getKey() + ">";
            if (h == null) {
                out.add(ChangeType.VARIANT_REMOVED, dir, op, memberLocation, e.getValue().pointer(), null,
                        e.getKey(), null, Map.of("keyword", keyword));
            } else {
                compareSchema(op, memberLocation, dir, e.getValue(), h, out, visitedRefs);
            }
        }
        for (Map.Entry<String, SchemaNode> e : headRefs.entrySet()) {
            if (!baseRefs.containsKey(e.getKey())) {
                out.add(ChangeType.VARIANT_ADDED, dir, op, location + "<" + keyword + ":" + e.getKey() + ">", null,
                        e.getValue().pointer(), null, e.getKey(), Map.of("keyword", keyword));
            }
        }
        List<SchemaNode> baseInline = base.stream().filter(n -> n.refName() == null).toList();
        List<SchemaNode> headInline = head.stream().filter(n -> n.refName() == null).toList();
        if (baseInline.size() == headInline.size()) {
            for (int i = 0; i < baseInline.size(); i++) {
                compareSchema(op, location + "<" + keyword + "#" + i + ">", dir, baseInline.get(i), headInline.get(i),
                        out, visitedRefs);
            }
        } else {
            out.add(ChangeType.COMPOSITION_CHANGED, dir, op, location, null, null,
                    keyword + " inline members: " + baseInline.size(), keyword + " inline members: " + headInline.size(),
                    Map.of("keyword", keyword));
        }
    }

    private static Map<String, SchemaNode> byRef(List<SchemaNode> members) {
        Map<String, SchemaNode> result = new LinkedHashMap<>();
        members.stream().filter(n -> n.refName() != null).forEach(n -> result.putIfAbsent(n.refName(), n));
        return new TreeMap<>(result);
    }

    // ---------------------------------------------------------------- properties

    private void compareProperties(String op, String location, Direction dir, SchemaNode base, SchemaNode head,
                                   Collector out, Set<String> visitedRefs) {
        for (Map.Entry<String, SchemaNode> e : base.properties().entrySet()) {
            String name = e.getKey();
            SchemaNode bp = e.getValue();
            SchemaNode hp = head.properties().get(name);
            String propLocation = location + "." + name;
            boolean baseRequired = base.required().contains(name);
            if (hp == null) {
                if (!invisible(dir, bp)) {
                    out.add(ChangeType.PROPERTY_REMOVED, dir, op, propLocation, bp.pointer(), null, name, null,
                            Map.of("wasRequired", String.valueOf(baseRequired)));
                }
                continue;
            }
            boolean bInvisible = invisible(dir, bp);
            boolean hInvisible = invisible(dir, hp);
            if (bInvisible != hInvisible) {
                out.add(ChangeType.READ_WRITE_ONLY_CHANGED, dir, op, propLocation, bp.pointer(), hp.pointer(),
                        accessMode(bp), accessMode(hp), Map.of("nowVisible", String.valueOf(!hInvisible)));
                continue;
            }
            if (bInvisible) {
                continue; // not part of this side of the exchange in either version
            }
            boolean headRequired = head.required().contains(name);
            if (baseRequired != headRequired) {
                out.add(ChangeType.PROPERTY_REQUIRED_CHANGED, dir, op, propLocation, bp.pointer(), hp.pointer(),
                        String.valueOf(baseRequired), String.valueOf(headRequired),
                        Map.of("nowRequired", String.valueOf(headRequired)));
            }
            compareSchema(op, propLocation, dir, bp, hp, out, visitedRefs);
        }
        for (Map.Entry<String, SchemaNode> e : head.properties().entrySet()) {
            String name = e.getKey();
            if (!base.properties().containsKey(name) && !invisible(dir, e.getValue())) {
                out.add(ChangeType.PROPERTY_ADDED, dir, op, location + "." + name, null, e.getValue().pointer(), null, name,
                        Map.of("required", String.valueOf(head.required().contains(name))));
            }
        }
    }

    /** readOnly properties are not sent in requests; writeOnly properties are not returned in responses. */
    private static boolean invisible(Direction dir, SchemaNode node) {
        return (dir == Direction.REQUEST && node.isReadOnly()) || (dir == Direction.RESPONSE && node.isWriteOnly());
    }

    private static String accessMode(SchemaNode node) {
        return node.isReadOnly() ? "readOnly" : node.isWriteOnly() ? "writeOnly" : "readWrite";
    }

    // ---------------------------------------------------------------- security

    private void compareSecurity(String op, Operation base, Operation head, Collector out) {
        Set<String> b = securitySet(base.security());
        Set<String> h = securitySet(head.security());
        if (b.equals(h)) {
            return;
        }
        boolean baseRequiresAuth = requiresAuth(base.security());
        boolean headRequiresAuth = requiresAuth(head.security());
        String kind;
        if (!baseRequiresAuth && headRequiresAuth) {
            kind = "authNewlyRequired";
        } else if (baseRequiresAuth && !headRequiresAuth) {
            kind = "authRemoved";
        } else if (h.containsAll(b)) {
            kind = "alternativesAdded"; // more ways to authenticate: weaker or equal
        } else {
            kind = "requirementsChanged";
        }
        out.add(ChangeType.SECURITY_REQUIREMENT_CHANGED, Direction.OPERATION, op, "security",
                base.pointer() + "/security", head.pointer() + "/security",
                b.toString(), h.toString(), Map.of("kind", kind));
    }

    private void compareSecuritySchemes(SortedMap<String, SecurityScheme> base, SortedMap<String, SecurityScheme> head,
                                        Collector out) {
        for (Map.Entry<String, SecurityScheme> e : base.entrySet()) {
            SecurityScheme b = e.getValue();
            SecurityScheme h = head.get(e.getKey());
            String location = "securityScheme " + e.getKey();
            if (h == null) {
                out.add(ChangeType.SECURITY_SCHEME_REMOVED, Direction.OPERATION, GLOBAL, location, b.pointer(), null,
                        e.getKey(), null, Map.of());
                continue;
            }
            if (!b.definition().equals(h.definition())) {
                out.add(ChangeType.SECURITY_SCHEME_CHANGED, Direction.OPERATION, GLOBAL, location, b.pointer(), h.pointer(),
                        b.definition(), h.definition(), Map.of("aspect", "definition"));
            }
            compareFlows(location, b, h, out);
        }
        for (Map.Entry<String, SecurityScheme> e : head.entrySet()) {
            if (!base.containsKey(e.getKey())) {
                out.add(ChangeType.SECURITY_SCHEME_ADDED, Direction.OPERATION, GLOBAL, "securityScheme " + e.getKey(),
                        null, e.getValue().pointer(), null, e.getKey(), Map.of());
            }
        }
    }

    private void compareFlows(String location, SecurityScheme b, SecurityScheme h, Collector out) {
        for (Map.Entry<String, SecurityScheme.OAuthFlow> f : b.flows().entrySet()) {
            SecurityScheme.OAuthFlow hf = h.flows().get(f.getKey());
            String flowLocation = location + " flow " + f.getKey();
            String pointer = b.pointer() + "/flows/" + f.getKey();
            String headPointer = h.pointer() + "/flows/" + f.getKey();
            if (hf == null) {
                out.add(ChangeType.SECURITY_SCHEME_CHANGED, Direction.OPERATION, GLOBAL, flowLocation, pointer, null,
                        f.getKey(), null, Map.of("aspect", "flowRemoved"));
                continue;
            }
            SecurityScheme.OAuthFlow bf = f.getValue();
            if (!Objects.equals(bf.tokenUrl(), hf.tokenUrl()) || !Objects.equals(bf.authorizationUrl(), hf.authorizationUrl())) {
                out.add(ChangeType.SECURITY_SCHEME_CHANGED, Direction.OPERATION, GLOBAL, flowLocation, pointer, headPointer,
                        bf.authorizationUrl() + " " + bf.tokenUrl(), hf.authorizationUrl() + " " + hf.tokenUrl(),
                        Map.of("aspect", "definition"));
            }
            diffSet(bf.scopes(), hf.scopes(), scope -> out.add(ChangeType.SECURITY_SCHEME_CHANGED, Direction.OPERATION,
                    GLOBAL, flowLocation + " scope " + scope, pointer + "/scopes", headPointer + "/scopes", scope, null,
                    Map.of("aspect", "scopeRemoved")), scope -> out.add(ChangeType.SECURITY_SCHEME_CHANGED,
                    Direction.OPERATION, GLOBAL, flowLocation + " scope " + scope, pointer + "/scopes",
                    headPointer + "/scopes", null, scope, Map.of("aspect", "scopeAdded")));
        }
        for (String flow : h.flows().keySet()) {
            if (!b.flows().containsKey(flow)) {
                out.add(ChangeType.SECURITY_SCHEME_CHANGED, Direction.OPERATION, GLOBAL, location + " flow " + flow, null,
                        h.pointer() + "/flows/" + flow, null, flow, Map.of("aspect", "flowAdded"));
            }
        }
    }

    private static void diffSet(Set<String> base, Set<String> head, java.util.function.Consumer<String> removed,
                                java.util.function.Consumer<String> added) {
        base.stream().filter(v -> !head.contains(v)).forEach(removed);
        head.stream().filter(v -> !base.contains(v)).forEach(added);
    }

    private static Set<String> securitySet(List<SecurityRequirement> requirements) {
        TreeSet<String> result = new TreeSet<>();
        if (requirements != null) {
            requirements.forEach(r -> result.add(r.toString()));
        }
        return result;
    }

    private static boolean requiresAuth(List<SecurityRequirement> requirements) {
        return requirements != null && !requirements.isEmpty()
                && requirements.stream().noneMatch(SecurityRequirement::isAnonymous);
    }

    // ---------------------------------------------------------------- helpers

    private static String pointer(SchemaNode node) {
        return node == null ? null : node.pointer();
    }

    private static String describeTypes(SchemaNode node) {
        return describe(node.nonNullTypes());
    }

    private static String describe(SortedSet<String> types) {
        return types.isEmpty() ? "any" : String.join("|", types);
    }

    @SuppressWarnings("unused")
    private static <T> Map<String, T> index(List<T> items, Function<T, String> key) {
        Map<String, T> result = new TreeMap<>();
        items.forEach(i -> result.put(key.apply(i), i));
        return result;
    }

    /** Collects changes, dropping exact duplicates while keeping first-seen order. */
    private static final class Collector {
        private final List<ContractChange> changes = new ArrayList<>();
        private final Map<String, Boolean> seen = new HashMap<>();

        void add(ChangeType type, Direction direction, String operation, String location, String basePointer,
                 String headPointer, String baseValue, String headValue, Map<String, String> attributes) {
            ContractChange change = new ContractChange(type, direction, operation, location, basePointer, headPointer,
                    baseValue, headValue, attributes);
            if (seen.putIfAbsent(change.identity(), Boolean.TRUE) == null) {
                changes.add(change);
            }
        }

        List<ContractChange> changes() {
            return List.copyOf(changes);
        }
    }
}
