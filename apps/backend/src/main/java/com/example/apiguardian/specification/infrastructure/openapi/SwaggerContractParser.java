package com.example.apiguardian.specification.infrastructure.openapi;

import com.example.apiguardian.specification.domain.Constraints;
import com.example.apiguardian.specification.domain.ContractParser;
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
import com.example.apiguardian.specification.domain.SpecificationValidationException;
import com.example.apiguardian.specification.domain.ValidationIssue;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Adapter: swagger-parser based implementation of {@link ContractParser}.
 *
 * <p>Safety properties:
 * <ul>
 *   <li>Reference resolution is done here, not by swagger-parser, and only local
 *       {@code #/components/...} references are followed. Any other {@code $ref} is rejected, so
 *       parsing never performs network or filesystem I/O (SSRF / path traversal protection).</li>
 *   <li>Circular schema references are detected and represented as back-reference nodes.</li>
 *   <li>Input size, nesting depth and total node count are bounded.</li>
 * </ul>
 */
public class SwaggerContractParser implements ContractParser {

    private static final List<String> SUPPORTED_PREFIXES = List.of("3.0.", "3.1.");
    private static final String SCHEMA_PREFIX = "#/components/schemas/";
    private static final String PARAMETER_PREFIX = "#/components/parameters/";
    private static final String REQUEST_BODY_PREFIX = "#/components/requestBodies/";
    private static final String RESPONSE_PREFIX = "#/components/responses/";
    private static final String HEADER_PREFIX = "#/components/headers/";

    private final ParserLimits limits;

    public SwaggerContractParser(ParserLimits limits) {
        this.limits = Objects.requireNonNull(limits);
    }

    @Override
    public ParsedContract parse(String content) {
        if (content == null || content.isBlank()) {
            throw SpecificationValidationException.of("SPEC_EMPTY", "Specification document is empty", null);
        }
        if (content.length() > limits.maxDocumentChars()) {
            throw SpecificationValidationException.of("SPEC_TOO_LARGE",
                    "Specification exceeds the maximum size of " + limits.maxDocumentChars() + " characters", null);
        }

        ParseOptions options = new ParseOptions();
        options.setResolve(false);
        options.setResolveFully(false);
        options.setValidateExternalRefs(false);
        SwaggerParseResult result = new OpenAPIV3Parser().readContents(content, null, options);
        OpenAPI api = result.getOpenAPI();

        List<ValidationIssue> warnings = new ArrayList<>();
        List<String> messages = result.getMessages() == null ? List.of() : result.getMessages();
        if (api == null || api.getOpenapi() == null) {
            List<ValidationIssue> issues = messages.stream()
                    .map(m -> new ValidationIssue("SPEC_MALFORMED", m, null))
                    .toList();
            throw new SpecificationValidationException(issues.isEmpty()
                    ? List.of(new ValidationIssue("SPEC_MALFORMED", "Document is not a parseable OpenAPI 3.x document", null))
                    : issues);
        }
        String version = api.getOpenapi();
        if (SUPPORTED_PREFIXES.stream().noneMatch(version::startsWith)) {
            throw SpecificationValidationException.of("SPEC_UNSUPPORTED_VERSION",
                    "OpenAPI version " + version + " is not supported; supported versions are 3.0.x and 3.1.x", "/openapi");
        }
        // A wrongly typed element is dropped by swagger-parser. Continuing would make the dropped
        // part look deleted and produce false "removed" findings, so it is fatal, not a warning.
        List<ValidationIssue> structural = messages.stream()
                .filter(m -> m.contains("is not of type"))
                .map(m -> new ValidationIssue("SPEC_INVALID_STRUCTURE", m, null))
                .toList();
        if (!structural.isEmpty()) {
            throw new SpecificationValidationException(structural);
        }
        messages.forEach(m -> warnings.add(new ValidationIssue("SPEC_WARNING", m, null)));

        return new ParsedContract(version, new Normalizer(api, version, limits).normalize(), List.copyOf(warnings));
    }

    /** Per-document normalization state. Not thread-safe; one instance per parse. */
    private static final class Normalizer {

        private final OpenAPI api;
        private final String version;
        private final ParserLimits limits;
        private final Components components;
        private int nodeCount;

        Normalizer(OpenAPI api, String version, ParserLimits limits) {
            this.api = api;
            this.version = version;
            this.limits = limits;
            this.components = api.getComponents() == null ? new Components() : api.getComponents();
        }

        NormalizedContract normalize() {
            TreeMap<OperationKey, Operation> operations = new TreeMap<>();
            List<SecurityRequirement> globalSecurity = security(api.getSecurity());

            if (api.getPaths() != null) {
                for (Map.Entry<String, PathItem> pathEntry : new TreeMap<>(api.getPaths()).entrySet()) {
                    String path = pathEntry.getKey();
                    PathItem item = pathEntry.getValue();
                    String pathPointer = "/paths/" + escape(path);
                    if (item.get$ref() != null) {
                        throw unsupportedRef(item.get$ref(), pathPointer);
                    }
                    for (Map.Entry<PathItem.HttpMethod, io.swagger.v3.oas.models.Operation> opEntry
                            : item.readOperationsMap().entrySet()) {
                        String method = opEntry.getKey().name();
                        OperationKey key = OperationKey.of(path, method);
                        if (operations.containsKey(key)) {
                            throw SpecificationValidationException.of("SPEC_AMBIGUOUS_PATH",
                                    "Paths " + operations.get(key).rawPath() + " and " + path
                                            + " are equivalent templates for " + method, pathPointer);
                        }
                        String opPointer = pathPointer + "/" + method.toLowerCase(java.util.Locale.ROOT);
                        operations.put(key, operation(path, method, opPointer, item, opEntry.getValue(), globalSecurity));
                    }
                }
            }

            TreeMap<String, SecurityScheme> schemes = new TreeMap<>();
            if (components.getSecuritySchemes() != null) {
                components.getSecuritySchemes().forEach((name, s) -> schemes.put(name, securityScheme(name, s)));
            }
            return new NormalizedContract(version, operations, schemes);
        }

        private static SecurityScheme securityScheme(String name, io.swagger.v3.oas.models.security.SecurityScheme s) {
            TreeMap<String, SecurityScheme.OAuthFlow> flows = new TreeMap<>();
            if (s.getFlows() != null) {
                putFlow(flows, "implicit", s.getFlows().getImplicit());
                putFlow(flows, "password", s.getFlows().getPassword());
                putFlow(flows, "clientCredentials", s.getFlows().getClientCredentials());
                putFlow(flows, "authorizationCode", s.getFlows().getAuthorizationCode());
            }
            return new SecurityScheme(name,
                    s.getType() == null ? null : s.getType().toString(),
                    s.getScheme() == null ? null : s.getScheme().toLowerCase(java.util.Locale.ROOT),
                    s.getIn() == null ? null : s.getIn().toString(),
                    s.getName(),
                    s.getOpenIdConnectUrl(),
                    flows,
                    "/components/securitySchemes/" + escape(name));
        }

        private static void putFlow(Map<String, SecurityScheme.OAuthFlow> target, String name,
                                    io.swagger.v3.oas.models.security.OAuthFlow flow) {
            if (flow != null) {
                target.put(name, new SecurityScheme.OAuthFlow(flow.getAuthorizationUrl(), flow.getTokenUrl(),
                        flow.getScopes() == null ? new TreeSet<>() : new TreeSet<>(flow.getScopes().keySet())));
            }
        }

        private Operation operation(String path, String method, String pointer, PathItem item,
                                    io.swagger.v3.oas.models.Operation op, List<SecurityRequirement> globalSecurity) {
            // Path-level parameters apply unless overridden by an operation-level parameter with the same key.
            LinkedHashMap<ParameterKey, Parameter> params = new LinkedHashMap<>();
            addParameters(params, item.getParameters(), "/paths/" + escape(path) + "/parameters");
            addParameters(params, op.getParameters(), pointer + "/parameters");

            RequestBody body = op.getRequestBody() == null ? null : requestBody(op.getRequestBody(), pointer + "/requestBody");

            TreeMap<String, Response> responses = new TreeMap<>();
            if (op.getResponses() != null) {
                op.getResponses().forEach((status, response) -> {
                    String responsePointer = pointer + "/responses/" + escape(status);
                    responses.put(status, response(status, response, responsePointer));
                });
            }

            List<SecurityRequirement> effectiveSecurity = op.getSecurity() != null ? security(op.getSecurity()) : globalSecurity;

            return new Operation(path, method, op.getOperationId(), pointer,
                    op.getTags() == null ? new TreeSet<>() : new TreeSet<>(op.getTags()),
                    new TreeMap<>(params), body, responses, effectiveSecurity,
                    Boolean.TRUE.equals(op.getDeprecated()));
        }

        private void addParameters(Map<ParameterKey, Parameter> target,
                                   List<io.swagger.v3.oas.models.parameters.Parameter> source, String basePointer) {
            if (source == null) {
                return;
            }
            for (int i = 0; i < source.size(); i++) {
                io.swagger.v3.oas.models.parameters.Parameter p = source.get(i);
                String pointer = basePointer + "/" + i;
                if (p.get$ref() != null) {
                    String name = componentName(p.get$ref(), PARAMETER_PREFIX, pointer);
                    pointer = "/components/parameters/" + escape(name);
                    p = components.getParameters() == null ? null : components.getParameters().get(name);
                    if (p == null) {
                        throw danglingRef(PARAMETER_PREFIX + name, pointer);
                    }
                }
                if (p.getName() == null || p.getIn() == null) {
                    throw SpecificationValidationException.of("SPEC_INVALID_PARAMETER",
                            "Parameter must declare 'name' and 'in'", pointer);
                }
                ParameterKey key = new ParameterKey(p.getIn(), p.getName());
                SchemaNode schema = p.getSchema() == null ? null : schema(p.getSchema(), pointer + "/schema", new ArrayDeque<>(), 0);
                boolean required = Boolean.TRUE.equals(p.getRequired()) || "path".equals(key.location());
                target.put(key, new Parameter(key, required, Boolean.TRUE.equals(p.getDeprecated()),
                        p.getStyle() == null ? null : p.getStyle().toString(), p.getExplode(), schema, pointer));
            }
        }

        private RequestBody requestBody(io.swagger.v3.oas.models.parameters.RequestBody body, String pointer) {
            if (body.get$ref() != null) {
                String name = componentName(body.get$ref(), REQUEST_BODY_PREFIX, pointer);
                pointer = "/components/requestBodies/" + escape(name);
                body = components.getRequestBodies() == null ? null : components.getRequestBodies().get(name);
                if (body == null) {
                    throw danglingRef(REQUEST_BODY_PREFIX + name, pointer);
                }
            }
            return new RequestBody(Boolean.TRUE.equals(body.getRequired()), content(body.getContent(), pointer + "/content"), pointer);
        }

        private Response response(String status, ApiResponse response, String pointer) {
            if (response.get$ref() != null) {
                String name = componentName(response.get$ref(), RESPONSE_PREFIX, pointer);
                pointer = "/components/responses/" + escape(name);
                response = components.getResponses() == null ? null : components.getResponses().get(name);
                if (response == null) {
                    throw danglingRef(RESPONSE_PREFIX + name, pointer);
                }
            }
            return new Response(status, content(response.getContent(), pointer + "/content"),
                    headers(response.getHeaders(), pointer + "/headers"), pointer);
        }

        private SortedMap<String, Header> headers(Map<String, io.swagger.v3.oas.models.headers.Header> source, String basePointer) {
            TreeMap<String, Header> result = new TreeMap<>();
            if (source == null) {
                return result;
            }
            source.forEach((rawName, h) -> {
                String pointer = basePointer + "/" + escape(rawName);
                if (h.get$ref() != null) {
                    String name = componentName(h.get$ref(), HEADER_PREFIX, pointer);
                    pointer = "/components/headers/" + escape(name);
                    h = components.getHeaders() == null ? null : components.getHeaders().get(name);
                    if (h == null) {
                        throw danglingRef(HEADER_PREFIX + name, pointer);
                    }
                }
                String name = rawName.toLowerCase(java.util.Locale.ROOT);
                SchemaNode schema = h.getSchema() == null ? null : schema(h.getSchema(), pointer + "/schema", new ArrayDeque<>(), 0);
                result.put(name, new Header(name, Boolean.TRUE.equals(h.getRequired()), Boolean.TRUE.equals(h.getDeprecated()),
                        schema, pointer));
            });
            return result;
        }

        private SortedMap<String, MediaType> content(Content content, String pointer) {
            TreeMap<String, MediaType> result = new TreeMap<>();
            if (content == null) {
                return result;
            }
            content.forEach((name, media) -> {
                String mediaPointer = pointer + "/" + escape(name);
                SchemaNode schema = media.getSchema() == null ? null
                        : schema(media.getSchema(), mediaPointer + "/schema", new ArrayDeque<>(), 0);
                result.put(name.toLowerCase(java.util.Locale.ROOT), new MediaType(name, schema, mediaPointer));
            });
            return result;
        }

        @SuppressWarnings("rawtypes")
        private SchemaNode schema(Schema schema, String pointer, Deque<String> refStack, int depth) {
            if (++nodeCount > limits.maxSchemaNodes()) {
                throw SpecificationValidationException.of("SPEC_TOO_COMPLEX",
                        "Specification expands to more than " + limits.maxSchemaNodes() + " schema nodes", pointer);
            }
            if (depth > limits.maxSchemaDepth()) {
                throw SpecificationValidationException.of("SPEC_TOO_DEEP",
                        "Schema nesting exceeds " + limits.maxSchemaDepth() + " levels", pointer);
            }

            String refName = null;
            if (schema.get$ref() != null) {
                refName = componentName(schema.get$ref(), SCHEMA_PREFIX, pointer);
                String targetPointer = "/components/schemas/" + escape(refName);
                if (refStack.contains(refName)) {
                    return SchemaNode.circular(refName, targetPointer);
                }
                Schema target = components.getSchemas() == null ? null : components.getSchemas().get(refName);
                if (target == null) {
                    throw danglingRef(SCHEMA_PREFIX + refName, pointer);
                }
                refStack.push(refName);
                try {
                    SchemaNode resolved = schema(target, targetPointer, refStack, depth + 1);
                    return resolved.withRef(refName);
                } finally {
                    refStack.pop();
                }
            }

            TreeSet<String> types = new TreeSet<>();
            if (schema.getTypes() != null) {
                for (Object t : schema.getTypes()) {
                    types.add(String.valueOf(t));
                }
            }
            if (schema.getType() != null) {
                types.add(schema.getType());
            }
            if (Boolean.TRUE.equals(schema.getNullable())) {
                types.add("null");
            }

            TreeMap<String, SchemaNode> properties = new TreeMap<>();
            TreeSet<String> required = new TreeSet<>();
            if (schema.getProperties() != null) {
                Map<String, Schema> props = schema.getProperties();
                for (Map.Entry<String, Schema> e : new TreeMap<>(props).entrySet()) {
                    properties.put(e.getKey(), schema(e.getValue(), pointer + "/properties/" + escape(e.getKey()), refStack, depth + 1));
                }
            }
            if (schema.getRequired() != null) {
                required.addAll(schema.getRequired());
            }

            String format = schema.getFormat();
            List<String> enumValues = schema.getEnum() == null ? null
                    : ((List<?>) schema.getEnum()).stream().map(String::valueOf).toList();
            SchemaNode items = schema.getItems() == null ? null
                    : schema(schema.getItems(), pointer + "/items", refStack, depth + 1);

            Constraints constraints = constraints(schema);

            // allOf is flattened into the node: properties, required, types and constraints are merged.
            // This is a documented normalization assumption (see docs/architecture/compatibility-rules.md).
            TreeMap<String, List<SchemaNode>> variants = new TreeMap<>();
            List<Schema> allOf = schema.getAllOf();
            if (allOf != null) {
                for (int i = 0; i < allOf.size(); i++) {
                    SchemaNode member = schema(allOf.get(i), pointer + "/allOf/" + i, refStack, depth + 1);
                    member.properties().forEach(properties::putIfAbsent);
                    required.addAll(member.required());
                    types.addAll(member.types());
                    if (format == null) {
                        format = member.format();
                    }
                    if (constraints.equals(Constraints.NONE)) {
                        constraints = member.constraints();
                    }
                    member.variants().forEach((k, v) -> variants.merge(k, v, (a, b) -> {
                        List<SchemaNode> merged = new ArrayList<>(a);
                        merged.addAll(b);
                        return merged;
                    }));
                }
            }
            addVariants(variants, "oneOf", schema.getOneOf(), pointer, refStack, depth);
            addVariants(variants, "anyOf", schema.getAnyOf(), pointer, refStack, depth);
            if (schema.getNot() != null) {
                variants.put("not", List.of(schema(schema.getNot(), pointer + "/not", refStack, depth + 1)));
            }

            String additional = null;
            Object ap = schema.getAdditionalProperties();
            if (ap instanceof Boolean b) {
                additional = b.toString();
            } else if (ap instanceof Schema) {
                additional = "schema";
            }

            return new SchemaNode(types, format, properties, required, enumValues, items, constraints,
                    schema.getReadOnly(), schema.getWriteOnly(), schema.getDeprecated(), additional, variants,
                    refName, pointer, false);
        }

        @SuppressWarnings("rawtypes")
        private void addVariants(Map<String, List<SchemaNode>> target, String keyword, List<Schema> members,
                                 String pointer, Deque<String> refStack, int depth) {
            if (members == null) {
                return;
            }
            List<SchemaNode> nodes = new ArrayList<>(members.size());
            for (int i = 0; i < members.size(); i++) {
                nodes.add(schema(members.get(i), pointer + "/" + keyword + "/" + i, refStack, depth + 1));
            }
            target.put(keyword, nodes);
        }

        @SuppressWarnings("rawtypes")
        private static Constraints constraints(Schema schema) {
            // OpenAPI 3.0: exclusiveMinimum is a boolean modifier; 3.1: it is the bound itself.
            Constraints.Bound min = Constraints.Bound.of(schema.getMinimum(), Boolean.TRUE.equals(schema.getExclusiveMinimum()));
            if (schema.getExclusiveMinimumValue() != null) {
                min = Constraints.Bound.of(schema.getExclusiveMinimumValue(), true);
            }
            Constraints.Bound max = Constraints.Bound.of(schema.getMaximum(), Boolean.TRUE.equals(schema.getExclusiveMaximum()));
            if (schema.getExclusiveMaximumValue() != null) {
                max = Constraints.Bound.of(schema.getExclusiveMaximumValue(), true);
            }
            return new Constraints(min, max, schema.getMinLength(), schema.getMaxLength(), schema.getPattern(),
                    schema.getMinItems(), schema.getMaxItems(),
                    Boolean.TRUE.equals(schema.getUniqueItems()) ? Boolean.TRUE : null,
                    schema.getMinProperties(), schema.getMaxProperties());
        }

        private static List<SecurityRequirement> security(List<io.swagger.v3.oas.models.security.SecurityRequirement> source) {
            if (source == null) {
                return null;
            }
            List<SecurityRequirement> result = new ArrayList<>();
            for (var requirement : source) {
                TreeMap<String, java.util.SortedSet<String>> schemes = new TreeMap<>();
                requirement.forEach((name, scopes) -> schemes.put(name, new TreeSet<>(scopes == null ? List.of() : scopes)));
                result.add(new SecurityRequirement(schemes));
            }
            return result;
        }

        private static String componentName(String ref, String expectedPrefix, String pointer) {
            if (!ref.startsWith("#/")) {
                throw unsupportedRef(ref, pointer);
            }
            if (!ref.startsWith(expectedPrefix)) {
                throw SpecificationValidationException.of("SPEC_UNSUPPORTED_REF",
                        "Reference " + ref + " must point into " + expectedPrefix, pointer);
            }
            String name = ref.substring(expectedPrefix.length());
            return name.replace("~1", "/").replace("~0", "~");
        }

        private static SpecificationValidationException unsupportedRef(String ref, String pointer) {
            return SpecificationValidationException.of("SPEC_REMOTE_REF_NOT_ALLOWED",
                    "External reference '" + ref + "' is not allowed; only local #/components references are resolved",
                    pointer);
        }

        private static SpecificationValidationException danglingRef(String ref, String pointer) {
            return SpecificationValidationException.of("SPEC_UNRESOLVED_REF", "Reference " + ref + " does not resolve", pointer);
        }
    }

    /** RFC 6901 escaping for a single reference token. */
    static String escape(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }
}
