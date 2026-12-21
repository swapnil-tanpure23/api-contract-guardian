package com.example.apiguardian.analysis.domain.rules;

import static com.example.apiguardian.analysis.domain.ChangeType.*;
import static com.example.apiguardian.analysis.domain.Compatibility.*;
import static com.example.apiguardian.analysis.domain.Direction.*;

import com.example.apiguardian.analysis.domain.ChangeType;
import com.example.apiguardian.analysis.domain.Compatibility;
import com.example.apiguardian.analysis.domain.CompatibilityRule;
import com.example.apiguardian.analysis.domain.ContractChange;
import com.example.apiguardian.analysis.domain.Direction;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * The built-in, versioned compatibility rule set. Order matters: first match wins.
 *
 * <p>Every rule here is covered by {@code RuleCatalogTest} and documented in
 * {@code docs/architecture/compatibility-rules.md}. Changing a classification requires bumping
 * {@link #VERSION} so stored analyses remain reproducible.
 */
public final class RuleCatalog {

    public static final String VERSION = "2026.12.1";

    /** Catch-all so a change is never silently dropped (spec principle: fail safely). */
    public static final String FALLBACK_RULE_ID = "CG-GEN-000";

    private static final Predicate<ContractChange> REQUIRED = c -> c.flag("required");
    private static final Predicate<ContractChange> NOT_REQUIRED = REQUIRED.negate();
    private static final Predicate<ContractChange> NOW_REQUIRED = c -> c.flag("nowRequired");
    private static final Predicate<ContractChange> NOW_OPTIONAL = NOW_REQUIRED.negate();
    private static final Predicate<ContractChange> WIDENED = c -> c.flag("widened");
    private static final Predicate<ContractChange> NOW_NULLABLE = c -> c.flag("nowNullable");
    private static final Predicate<ContractChange> NARROWED = c -> c.flag("narrowed");
    private static final Predicate<ContractChange> SUCCESS = c -> c.flag("success");
    private static final Predicate<ContractChange> NOW_VISIBLE = c -> c.flag("nowVisible");
    private static final Predicate<ContractChange> WAS_REQUIRED = c -> c.flag("wasRequired");
    private static final Predicate<ContractChange> NARROWS = effect("NARROWED");
    private static final Predicate<ContractChange> WIDENS = effect("WIDENED");
    private static final Predicate<ContractChange> ONE_OF = c -> "oneOf".equals(c.attribute("keyword"));

    private static Predicate<ContractChange> effect(String effect) {
        return c -> effect.equals(c.attribute("effect"));
    }

    private static Predicate<ContractChange> aspect(String... aspects) {
        List<String> values = List.of(aspects);
        return c -> values.contains(c.attribute("aspect"));
    }

    private static final String TOLERANT_READER =
            "Consumers are tolerant readers that ignore unknown fields and values they do not use.";

    private RuleCatalog() {
    }

    public static List<CompatibilityRule> builtIn() {
        List<CompatibilityRule> r = new ArrayList<>();

        // ------------------------------------------------------------ operations
        r.add(rule("CG-OP-001", OPERATION_REMOVED, null, null, BREAKING,
                "Operation removed",
                "Existing clients calling this operation will receive 404/405 errors.",
                List.of(),
                "Keep the operation and mark it deprecated with a sunset date, or release as a new major version."));
        r.add(rule("CG-OP-002", OPERATION_ADDED, null, null, NON_BREAKING,
                "Operation added",
                "No impact on existing clients.",
                List.of(), "None required."));
        r.add(rule("CG-OP-003", OPERATION_ID_CHANGED, null, null, POTENTIALLY_BREAKING,
                "Operation ID changed",
                "Generated SDKs usually derive method names from operationId; regenerated clients may not compile.",
                List.of("Some consumers use code generated from this contract."),
                "Keep the original operationId unless a major release is planned."));
        r.add(rule("CG-OP-004", OPERATION_DEPRECATED, null, null, INFORMATIONAL,
                "Operation deprecated",
                "No immediate impact; consumers should plan migration.",
                List.of(), "Publish a sunset date and migration guide."));
        r.add(rule("CG-OP-005", OPERATION_MOVED, null, null, BREAKING,
                "Operation moved to a different path or method",
                "Clients calling the old path/method will receive 404/405 errors; the operationId is unchanged, "
                        + "so this looks like a rename.",
                List.of("Matched by identical operationId in base and head."),
                "Keep the old route as a deprecated alias, or redirect, until consumers migrate."));

        // ------------------------------------------------------------ parameters
        r.add(rule("CG-PARAM-001", PARAMETER_ADDED, REQUEST, REQUIRED, BREAKING,
                "Required parameter added",
                "Existing requests omit this parameter and will be rejected.",
                List.of(), "Make the parameter optional with a server-side default."));
        r.add(rule("CG-PARAM-002", PARAMETER_ADDED, REQUEST, NOT_REQUIRED, NON_BREAKING,
                "Optional parameter added",
                "Existing requests remain valid.",
                List.of("The server applies a behavior-preserving default when the parameter is absent."),
                "None required."));
        r.add(rule("CG-PARAM-003", PARAMETER_REMOVED, REQUEST, null, POTENTIALLY_BREAKING,
                "Parameter removed",
                "Clients that still send the parameter may be rejected or have it silently ignored.",
                List.of("Behavior depends on whether the server rejects unknown parameters."),
                "Keep accepting and ignoring the parameter during a deprecation period."));
        r.add(rule("CG-PARAM-004", PARAMETER_REQUIRED_CHANGED, REQUEST, NOW_REQUIRED, BREAKING,
                "Parameter became required",
                "Existing requests that omit this parameter will be rejected.",
                List.of(), "Keep the parameter optional with a default value."));
        r.add(rule("CG-PARAM-005", PARAMETER_REQUIRED_CHANGED, REQUEST, NOW_OPTIONAL, NON_BREAKING,
                "Parameter became optional",
                "Existing requests remain valid.",
                List.of(), "None required."));
        r.add(rule("CG-PARAM-006", PARAMETER_SERIALIZATION_CHANGED, REQUEST, null, BREAKING,
                "Parameter serialization changed",
                "Existing clients encode the parameter in the old style, which the server may no longer parse.",
                List.of(), "Keep the original style/explode settings."));
        r.add(rule("CG-PARAM-007", PARAMETER_DEPRECATED, REQUEST, null, INFORMATIONAL,
                "Parameter deprecated",
                "No immediate impact; clients should stop sending it.", List.of(), "Publish a removal date."));

        // ------------------------------------------------------------ request body
        r.add(rule("CG-REQ-001", REQUEST_BODY_ADDED, REQUEST, REQUIRED, BREAKING,
                "Required request body added",
                "Existing requests have no body and will be rejected.",
                List.of(), "Make the request body optional."));
        r.add(rule("CG-REQ-002", REQUEST_BODY_ADDED, REQUEST, NOT_REQUIRED, NON_BREAKING,
                "Optional request body added",
                "Existing requests remain valid.",
                List.of(), "None required."));
        r.add(rule("CG-REQ-003", REQUEST_BODY_REMOVED, REQUEST, null, POTENTIALLY_BREAKING,
                "Request body removed",
                "Clients still sending a body may be rejected or have data ignored.",
                List.of(), "Continue accepting the body during a deprecation period."));
        r.add(rule("CG-REQ-004", REQUEST_BODY_REQUIRED_CHANGED, REQUEST, NOW_REQUIRED, BREAKING,
                "Request body became required",
                "Existing requests without a body will be rejected.",
                List.of(), "Keep the body optional."));
        r.add(rule("CG-REQ-005", REQUEST_BODY_REQUIRED_CHANGED, REQUEST, NOW_OPTIONAL, NON_BREAKING,
                "Request body became optional",
                "Existing requests remain valid.", List.of(), "None required."));
        r.add(rule("CG-REQ-006", MEDIA_TYPE_REMOVED, REQUEST, null, BREAKING,
                "Request media type removed",
                "Clients sending this content type will receive 415 errors.",
                List.of(), "Continue accepting the media type."));
        r.add(rule("CG-REQ-007", MEDIA_TYPE_ADDED, REQUEST, null, NON_BREAKING,
                "Request media type added",
                "Existing clients are unaffected.", List.of(), "None required."));

        // ------------------------------------------------------------ request schema
        r.add(rule("CG-REQ-010", PROPERTY_ADDED, REQUEST, REQUIRED, BREAKING,
                "Required request property added",
                "Existing requests omit this property and will fail validation.",
                List.of(), "Add the property as optional with a server-side default."));
        r.add(rule("CG-REQ-011", PROPERTY_ADDED, REQUEST, NOT_REQUIRED, NON_BREAKING,
                "Optional request property added",
                "Existing requests remain valid.",
                List.of("The server applies a behavior-preserving default when the property is absent."),
                "None required."));
        r.add(rule("CG-REQ-012", PROPERTY_REMOVED, REQUEST, null, POTENTIALLY_BREAKING,
                "Request property removed",
                "Clients still sending the property may be rejected if unknown properties are disallowed.",
                List.of("Behavior depends on additionalProperties handling in the server."),
                "Keep accepting the property during a deprecation period."));
        r.add(rule("CG-REQ-013", PROPERTY_REQUIRED_CHANGED, REQUEST, NOW_REQUIRED, BREAKING,
                "Request property became required",
                "Existing requests that omit this property will fail validation.",
                List.of(), "Keep the property optional and apply a default, or release a new major version."));
        r.add(rule("CG-REQ-014", PROPERTY_REQUIRED_CHANGED, REQUEST, NOW_OPTIONAL, NON_BREAKING,
                "Request property became optional",
                "Existing requests remain valid.", List.of(), "None required."));
        r.add(rule("CG-REQ-015", ENUM_VALUE_REMOVED, REQUEST, null, BREAKING,
                "Request enum value removed",
                "Clients sending this value will be rejected.",
                List.of(), "Continue accepting the value; deprecate it first."));
        r.add(rule("CG-REQ-016", ENUM_VALUE_ADDED, REQUEST, null, NON_BREAKING,
                "Request enum value added",
                "The server accepts more values; existing requests remain valid.",
                List.of(), "None required."));
        r.add(rule("CG-REQ-017", ENUM_CONSTRAINT_ADDED, REQUEST, null, BREAKING,
                "Request enum constraint added",
                "Values previously accepted may now be rejected.", List.of(), "Avoid narrowing accepted input."));
        r.add(rule("CG-REQ-018", ENUM_CONSTRAINT_REMOVED, REQUEST, null, NON_BREAKING,
                "Request enum constraint removed",
                "The server accepts more values.", List.of(), "None required."));
        r.add(rule("CG-REQ-019", TYPE_CHANGED, REQUEST, WIDENED, NON_BREAKING,
                "Request type widened",
                "Every previously valid value is still accepted.", List.of(), "None required."));
        r.add(rule("CG-REQ-020", TYPE_CHANGED, REQUEST, null, BREAKING,
                "Request type changed",
                "Values sent by existing clients may no longer validate.",
                List.of(), "Introduce a new property instead of changing the type."));
        r.add(rule("CG-REQ-021", NULLABLE_CHANGED, REQUEST, NOW_NULLABLE, NON_BREAKING,
                "Request value became nullable",
                "The server accepts more values.", List.of(), "None required."));
        r.add(rule("CG-REQ-022", NULLABLE_CHANGED, REQUEST, null, BREAKING,
                "Request value no longer nullable",
                "Clients sending null will be rejected.", List.of(), "Keep accepting null."));
        r.add(rule("CG-REQ-023", ADDITIONAL_PROPERTIES_CHANGED, REQUEST, NARROWED, BREAKING,
                "Request additional properties disallowed",
                "Clients sending extra properties will be rejected.", List.of(), "Keep additionalProperties permissive."));
        r.add(rule("CG-REQ-024", ADDITIONAL_PROPERTIES_CHANGED, REQUEST, null, NON_BREAKING,
                "Request additional properties relaxed",
                "The server accepts more payloads.", List.of(), "None required."));
        r.add(rule("CG-REQ-025", CONSTRAINT_CHANGED, REQUEST, NARROWS, BREAKING,
                "Request constraint tightened",
                "Values that existing clients send may now fail validation (e.g. a shorter maxLength or higher minimum).",
                List.of(), "Keep the original limit, or validate leniently and warn during a migration period."));
        r.add(rule("CG-REQ-026", CONSTRAINT_CHANGED, REQUEST, WIDENS, NON_BREAKING,
                "Request constraint relaxed",
                "The server accepts more values; existing requests remain valid.", List.of(), "None required."));
        r.add(rule("CG-REQ-027", CONSTRAINT_CHANGED, REQUEST, null, POTENTIALLY_BREAKING,
                "Request pattern changed",
                "Values accepted by the old pattern may be rejected by the new one.",
                List.of("Regular expression containment is not evaluated."),
                "Test previously valid example values against the new pattern."));
        r.add(rule("CG-REQ-028", VARIANT_REMOVED, REQUEST, null, BREAKING,
                "Request schema variant removed",
                "Clients sending payloads of the removed shape will be rejected.",
                List.of(), "Keep accepting the variant during a deprecation period."));
        r.add(rule("CG-REQ-029", VARIANT_ADDED, REQUEST, ONE_OF, POTENTIALLY_BREAKING,
                "Request oneOf variant added",
                "Existing payloads that also match the new variant will fail oneOf (exactly-one) validation.",
                List.of(), "Ensure variants are mutually exclusive, e.g. with a discriminator."));
        r.add(rule("CG-REQ-030", VARIANT_ADDED, REQUEST, null, NON_BREAKING,
                "Request anyOf variant added",
                "The server accepts more payload shapes.", List.of(), "None required."));

        // ------------------------------------------------------------ responses
        r.add(rule("CG-RES-001", RESPONSE_STATUS_ADDED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response status code added",
                "Clients that do not handle the new status code may fail.",
                List.of("Clients handle unknown status codes by their class (2xx/4xx/5xx)."),
                "Document the new status and confirm consumers handle it."));
        r.add(rule("CG-RES-002", RESPONSE_STATUS_REMOVED, RESPONSE, SUCCESS, BREAKING,
                "Success response removed",
                "Clients expecting this success response will see a different outcome.",
                List.of(), "Keep returning the documented success status."));
        r.add(rule("CG-RES-003", RESPONSE_STATUS_REMOVED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response status code removed",
                "Error-handling code for this status becomes dead; behavior for those cases changed.",
                List.of(), "Confirm the replacement status is handled by consumers."));
        r.add(rule("CG-RES-004", MEDIA_TYPE_REMOVED, RESPONSE, null, BREAKING,
                "Response media type removed",
                "Clients requesting this media type will receive 406 errors or unparseable content.",
                List.of(), "Keep producing the media type."));
        r.add(rule("CG-RES-005", MEDIA_TYPE_ADDED, RESPONSE, null, NON_BREAKING,
                "Response media type added",
                "Existing clients are unaffected.", List.of(), "None required."));

        r.add(rule("CG-RES-006", RESPONSE_HEADER_REMOVED, RESPONSE, WAS_REQUIRED, BREAKING,
                "Required response header removed",
                "Clients relying on this always-present header will no longer receive it.",
                List.of(), "Keep sending the header and mark it deprecated."));
        r.add(rule("CG-RES-007", RESPONSE_HEADER_REMOVED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response header removed",
                "Clients reading this header will no longer receive it.",
                List.of(), "Confirm no consumer reads the header."));
        r.add(rule("CG-RES-008", RESPONSE_HEADER_ADDED, RESPONSE, null, NON_BREAKING,
                "Response header added",
                "Existing clients are unaffected.", List.of(), "None required."));
        r.add(rule("CG-RES-009", RESPONSE_HEADER_REQUIRED_CHANGED, RESPONSE, NOW_REQUIRED, NON_BREAKING,
                "Response header now always present",
                "Existing clients are unaffected.", List.of(), "None required."));
        r.add(rule("CG-RES-030", RESPONSE_HEADER_REQUIRED_CHANGED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response header no longer always present",
                "Clients assuming the header is always present may fail.", List.of(), "Keep sending the header."));

        // ------------------------------------------------------------ response schema
        r.add(rule("CG-RES-010", PROPERTY_REMOVED, RESPONSE, null, BREAKING,
                "Response property removed",
                "Consumers reading this property will receive nothing and may fail.",
                List.of(), "Keep the property and mark it deprecated before removal."));
        r.add(rule("CG-RES-011", PROPERTY_ADDED, RESPONSE, null, NON_BREAKING,
                "Response property added",
                "Tolerant clients ignore the new property; strict deserializers may fail.",
                List.of(TOLERANT_READER), "Confirm consumers do not use strict deserialization."));
        r.add(rule("CG-RES-012", PROPERTY_REQUIRED_CHANGED, RESPONSE, NOW_OPTIONAL, POTENTIALLY_BREAKING,
                "Response property became optional",
                "Consumers assuming the property is always present may fail when it is absent.",
                List.of(), "Keep the property always present, or communicate the change."));
        r.add(rule("CG-RES-013", PROPERTY_REQUIRED_CHANGED, RESPONSE, NOW_REQUIRED, NON_BREAKING,
                "Response property became required",
                "The property is now always present; existing clients are unaffected.",
                List.of(), "None required."));
        r.add(rule("CG-RES-014", ENUM_VALUE_ADDED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response enum value added",
                "Clients with exhaustive switches or strict enum deserialization may fail on the new value.",
                List.of(), "Confirm consumers handle unknown enum values."));
        r.add(rule("CG-RES-015", ENUM_VALUE_REMOVED, RESPONSE, null, NON_BREAKING,
                "Response enum value removed",
                "The server returns fewer values; client handling for that value becomes unused.",
                List.of(TOLERANT_READER), "None required."));
        r.add(rule("CG-RES-016", ENUM_CONSTRAINT_ADDED, RESPONSE, null, NON_BREAKING,
                "Response enum constraint added",
                "The server returns a subset of previous values.", List.of(), "None required."));
        r.add(rule("CG-RES-017", ENUM_CONSTRAINT_REMOVED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response enum constraint removed",
                "Clients may receive values they do not handle.", List.of(), "Confirm consumers accept arbitrary values."));
        r.add(rule("CG-RES-018", TYPE_CHANGED, RESPONSE, null, BREAKING,
                "Response type changed",
                "Consumers deserializing the old type may fail.",
                List.of(), "Introduce a new property instead of changing the type."));
        r.add(rule("CG-RES-019", NULLABLE_CHANGED, RESPONSE, NOW_NULLABLE, POTENTIALLY_BREAKING,
                "Response value became nullable",
                "Consumers not expecting null may fail.", List.of(), "Avoid returning null for existing fields."));
        r.add(rule("CG-RES-020", NULLABLE_CHANGED, RESPONSE, null, NON_BREAKING,
                "Response value no longer nullable",
                "The server returns a subset of previous values.", List.of(), "None required."));
        r.add(rule("CG-RES-021", ADDITIONAL_PROPERTIES_CHANGED, RESPONSE, NARROWED, NON_BREAKING,
                "Response additional properties disallowed",
                "The server returns fewer shapes.", List.of(), "None required."));
        r.add(rule("CG-RES-022", ADDITIONAL_PROPERTIES_CHANGED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response additional properties allowed",
                "Clients may receive unexpected properties.", List.of(TOLERANT_READER), "Confirm consumers are tolerant readers."));
        r.add(rule("CG-RES-023", CONSTRAINT_CHANGED, RESPONSE, NARROWS, NON_BREAKING,
                "Response constraint tightened",
                "The server returns a subset of previous values.", List.of(), "None required."));
        r.add(rule("CG-RES-024", CONSTRAINT_CHANGED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response constraint relaxed or changed",
                "Clients may receive values outside the range they were built for (e.g. longer strings, larger numbers).",
                List.of(), "Confirm consumer storage and validation accept the wider range."));
        r.add(rule("CG-RES-025", VARIANT_ADDED, RESPONSE, null, POTENTIALLY_BREAKING,
                "Response schema variant added",
                "Clients may receive a payload shape they do not know how to handle.",
                List.of(), "Confirm consumers handle unknown variants (e.g. via a discriminator default)."));
        r.add(rule("CG-RES-026", VARIANT_REMOVED, RESPONSE, null, NON_BREAKING,
                "Response schema variant removed",
                "The server returns fewer shapes.", List.of(TOLERANT_READER), "None required."));

        // ------------------------------------------------------------ either direction
        r.add(rule("CG-SCH-001", FORMAT_CHANGED, null, null, POTENTIALLY_BREAKING,
                "Format changed",
                "Values may be produced or validated differently (e.g. date vs date-time).",
                List.of(), "Keep the original format or add a new property."));
        r.add(rule("CG-SCH-002", READ_WRITE_ONLY_CHANGED, null, NOW_VISIBLE, NON_BREAKING,
                "Property now visible on this side of the exchange",
                "Behaves like an added property.", List.of(TOLERANT_READER), "None required."));
        r.add(rule("CG-SCH-003", READ_WRITE_ONLY_CHANGED, null, null, POTENTIALLY_BREAKING,
                "Property no longer visible on this side of the exchange",
                "Behaves like a removed property (readOnly/writeOnly changed).", List.of(),
                "Confirm no consumer depends on the property in this direction."));
        r.add(rule("CG-SCH-004", PROPERTY_DEPRECATED, null, null, INFORMATIONAL,
                "Property deprecated",
                "No immediate impact; consumers should plan migration.", List.of(), "Publish a removal date."));
        r.add(rule("CG-SCH-010", COMPOSITION_CHANGED, null, null, UNKNOWN,
                "Schema composition changed",
                "oneOf/anyOf/not changes require case-by-case analysis; not classified automatically.",
                List.of("Composition semantics are not evaluated by this rule set version."),
                "Review manually and add a consumer contract test."));

        // ------------------------------------------------------------ security
        r.add(rule("CG-SEC-001", SECURITY_REQUIREMENT_CHANGED, OPERATION, c -> "authNewlyRequired".equals(c.attribute("kind")), BREAKING,
                "Authentication now required",
                "Anonymous clients will receive 401 errors.", List.of(), "Coordinate credential rollout with consumers first."));
        r.add(rule("CG-SEC-002", SECURITY_REQUIREMENT_CHANGED, OPERATION, c -> "authRemoved".equals(c.attribute("kind")), POTENTIALLY_BREAKING,
                "Authentication requirement removed (security weakened)",
                "Clients are unaffected, but the operation is now reachable without credentials.",
                List.of(), "Requires security approval under the default governance policy."));
        r.add(rule("CG-SEC-003", SECURITY_REQUIREMENT_CHANGED, OPERATION, c -> "alternativesAdded".equals(c.attribute("kind")), POTENTIALLY_BREAKING,
                "Additional authentication alternatives allowed",
                "Existing clients are unaffected; the set of accepted credentials widened.",
                List.of(), "Confirm the new scheme is intended to grant equivalent access."));
        r.add(rule("CG-SEC-004", SECURITY_REQUIREMENT_CHANGED, OPERATION, null, BREAKING,
                "Security requirements changed",
                "Existing credentials or scopes may no longer be accepted.",
                List.of(), "Keep accepting existing schemes and scopes during migration."));

        r.add(rule("CG-SEC-005", SECURITY_SCHEME_CHANGED, OPERATION, aspect("definition", "flowRemoved", "scopeRemoved"), BREAKING,
                "Security scheme changed incompatibly",
                "Existing credentials may stop working (different header/name, scheme, token URL, flow or scope).",
                List.of(), "Add a new scheme alongside the old one and migrate consumers."));
        r.add(rule("CG-SEC-006", SECURITY_SCHEME_CHANGED, OPERATION, null, NON_BREAKING,
                "Security scheme extended",
                "A new flow or scope was added; existing credentials keep working.", List.of(), "None required."));
        r.add(rule("CG-SEC-007", SECURITY_SCHEME_REMOVED, OPERATION, null, POTENTIALLY_BREAKING,
                "Security scheme removed",
                "Operations that referenced this scheme no longer accept its credentials.",
                List.of("Operation-level effects are reported separately as security requirement changes."),
                "Confirm no operation or consumer still relies on the scheme."));
        r.add(rule("CG-SEC-008", SECURITY_SCHEME_ADDED, OPERATION, null, NON_BREAKING,
                "Security scheme added",
                "Existing clients are unaffected until an operation requires it.", List.of(), "None required."));

        return List.copyOf(r);
    }

    /** Applied when no rule matched. Never classifies a change as safe. */
    public static CompatibilityRule fallback() {
        return new FallbackRule();
    }

    private static DeclarativeRule rule(String id, ChangeType type, Direction direction,
                                        Predicate<ContractChange> condition, Compatibility compatibility,
                                        String title, String impact, List<String> assumptions, String remediation) {
        return new DeclarativeRule(id, type, direction, condition, compatibility, title, impact, assumptions, remediation);
    }
}
