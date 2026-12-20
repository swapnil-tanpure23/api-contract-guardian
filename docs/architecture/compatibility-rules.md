# Compatibility rules (rule set `2026.12.0`)

Generated from `RuleCatalog.java`. Rules are evaluated in this order; the **first match wins**.
A change no rule matches is reported by `CG-GEN-000` as **UNKNOWN** — never silently treated as safe.

Every rule is exercised by `CompatibilityRuleMatrixTest` or `ContractAnalyzerFixtureTest`.
Changing a classification requires bumping `RuleCatalog.VERSION`; stored analyses keep the version
they ran with, so results stay reproducible.

Organizations can override a rule's classification by rule ID (`CompatibilityContext.overrides`);
the finding then records `classificationSource = POLICY_OVERRIDE`.

## Normalization assumptions

- Formatting, key order, comments, descriptions, examples and `info` metadata are ignored.
- Operations are matched by normalized path template + method; renaming a path parameter
  (`/payments/{id}` → `/payments/{paymentId}`) is the same operation.
- Header parameter names are case-insensitive. Path parameters are always required.
- OpenAPI 3.0 `nullable: true` and 3.1 `type: [T, "null"]` normalize identically.
- `allOf` members are **flattened** (properties, required, types merged). `oneOf`/`anyOf`/`not`
  changes are reported as UNKNOWN (`CG-SCH-010`) — not yet evaluated semantically.
- `readOnly` properties are ignored on the request side; `writeOnly` on the response side.
- Only local `#/components/...` references are resolved; any other `$ref` is rejected.

## Direction matters

The same structural change has opposite meaning depending on the side of the exchange:
narrowing what a server **accepts** (request) breaks clients; narrowing what it **returns**
(response) usually does not, and widening a response may break strict clients.

Note on spec §11.4: the spec lists "add a request enum value" as POTENTIALLY_BREAKING with the
rationale "strict client validation may reject it". That rationale applies to values the server
*returns*, so this rule set classifies **response** enum additions as POTENTIALLY_BREAKING
(`CG-RES-014`) and **request** enum additions as NON_BREAKING (`CG-REQ-016`). Override per policy
if your organization prefers the stricter reading.

## Rules

| Rule | Title | Change type | Direction | Condition | Default | Client impact |
|---|---|---|---|---|---|---|
| `CG-OP-001` | Operation removed | `OPERATION_REMOVED` | any | — | **BREAKING** | Existing clients calling this operation will receive 404/405 errors. |
| `CG-OP-002` | Operation added | `OPERATION_ADDED` | any | — | **NON_BREAKING** | No impact on existing clients. |
| `CG-OP-003` | Operation ID changed | `OPERATION_ID_CHANGED` | any | — | **POTENTIALLY_BREAKING** | Generated SDKs usually derive method names from operationId; regenerated clients may not compile. |
| `CG-OP-004` | Operation deprecated | `OPERATION_DEPRECATED` | any | — | **INFORMATIONAL** | No immediate impact; consumers should plan migration. |
| `CG-PARAM-001` | Required parameter added | `PARAMETER_ADDED` | REQUEST | required | **BREAKING** | Existing requests omit this parameter and will be rejected. |
| `CG-PARAM-002` | Optional parameter added | `PARAMETER_ADDED` | REQUEST | not required | **NON_BREAKING** | Existing requests remain valid. |
| `CG-PARAM-003` | Parameter removed | `PARAMETER_REMOVED` | REQUEST | — | **POTENTIALLY_BREAKING** | Clients that still send the parameter may be rejected or have it silently ignored. |
| `CG-PARAM-004` | Parameter became required | `PARAMETER_REQUIRED_CHANGED` | REQUEST | now required | **BREAKING** | Existing requests that omit this parameter will be rejected. |
| `CG-PARAM-005` | Parameter became optional | `PARAMETER_REQUIRED_CHANGED` | REQUEST | now optional | **NON_BREAKING** | Existing requests remain valid. |
| `CG-PARAM-006` | Parameter serialization changed | `PARAMETER_SERIALIZATION_CHANGED` | REQUEST | — | **BREAKING** | Existing clients encode the parameter in the old style, which the server may no longer parse. |
| `CG-REQ-001` | Required request body added | `REQUEST_BODY_ADDED` | REQUEST | required | **BREAKING** | Existing requests have no body and will be rejected. |
| `CG-REQ-002` | Optional request body added | `REQUEST_BODY_ADDED` | REQUEST | not required | **NON_BREAKING** | Existing requests remain valid. |
| `CG-REQ-003` | Request body removed | `REQUEST_BODY_REMOVED` | REQUEST | — | **POTENTIALLY_BREAKING** | Clients still sending a body may be rejected or have data ignored. |
| `CG-REQ-004` | Request body became required | `REQUEST_BODY_REQUIRED_CHANGED` | REQUEST | now required | **BREAKING** | Existing requests without a body will be rejected. |
| `CG-REQ-005` | Request body became optional | `REQUEST_BODY_REQUIRED_CHANGED` | REQUEST | now optional | **NON_BREAKING** | Existing requests remain valid. |
| `CG-REQ-006` | Request media type removed | `MEDIA_TYPE_REMOVED` | REQUEST | — | **BREAKING** | Clients sending this content type will receive 415 errors. |
| `CG-REQ-007` | Request media type added | `MEDIA_TYPE_ADDED` | REQUEST | — | **NON_BREAKING** | Existing clients are unaffected. |
| `CG-REQ-010` | Required request property added | `PROPERTY_ADDED` | REQUEST | required | **BREAKING** | Existing requests omit this property and will fail validation. |
| `CG-REQ-011` | Optional request property added | `PROPERTY_ADDED` | REQUEST | not required | **NON_BREAKING** | Existing requests remain valid. |
| `CG-REQ-012` | Request property removed | `PROPERTY_REMOVED` | REQUEST | — | **POTENTIALLY_BREAKING** | Clients still sending the property may be rejected if unknown properties are disallowed. |
| `CG-REQ-013` | Request property became required | `PROPERTY_REQUIRED_CHANGED` | REQUEST | now required | **BREAKING** | Existing requests that omit this property will fail validation. |
| `CG-REQ-014` | Request property became optional | `PROPERTY_REQUIRED_CHANGED` | REQUEST | now optional | **NON_BREAKING** | Existing requests remain valid. |
| `CG-REQ-015` | Request enum value removed | `ENUM_VALUE_REMOVED` | REQUEST | — | **BREAKING** | Clients sending this value will be rejected. |
| `CG-REQ-016` | Request enum value added | `ENUM_VALUE_ADDED` | REQUEST | — | **NON_BREAKING** | The server accepts more values; existing requests remain valid. |
| `CG-REQ-017` | Request enum constraint added | `ENUM_CONSTRAINT_ADDED` | REQUEST | — | **BREAKING** | Values previously accepted may now be rejected. |
| `CG-REQ-018` | Request enum constraint removed | `ENUM_CONSTRAINT_REMOVED` | REQUEST | — | **NON_BREAKING** | The server accepts more values. |
| `CG-REQ-019` | Request type widened | `TYPE_CHANGED` | REQUEST | widened | **NON_BREAKING** | Every previously valid value is still accepted. |
| `CG-REQ-020` | Request type changed | `TYPE_CHANGED` | REQUEST | — | **BREAKING** | Values sent by existing clients may no longer validate. |
| `CG-REQ-021` | Request value became nullable | `NULLABLE_CHANGED` | REQUEST | now nullable | **NON_BREAKING** | The server accepts more values. |
| `CG-REQ-022` | Request value no longer nullable | `NULLABLE_CHANGED` | REQUEST | — | **BREAKING** | Clients sending null will be rejected. |
| `CG-REQ-023` | Request additional properties disallowed | `ADDITIONAL_PROPERTIES_CHANGED` | REQUEST | narrowed | **BREAKING** | Clients sending extra properties will be rejected. |
| `CG-REQ-024` | Request additional properties relaxed | `ADDITIONAL_PROPERTIES_CHANGED` | REQUEST | — | **NON_BREAKING** | The server accepts more payloads. |
| `CG-RES-001` | Response status code added | `RESPONSE_STATUS_ADDED` | RESPONSE | — | **POTENTIALLY_BREAKING** | Clients that do not handle the new status code may fail. |
| `CG-RES-002` | Success response removed | `RESPONSE_STATUS_REMOVED` | RESPONSE | success | **BREAKING** | Clients expecting this success response will see a different outcome. |
| `CG-RES-003` | Response status code removed | `RESPONSE_STATUS_REMOVED` | RESPONSE | — | **POTENTIALLY_BREAKING** | Error-handling code for this status becomes dead; behavior for those cases changed. |
| `CG-RES-004` | Response media type removed | `MEDIA_TYPE_REMOVED` | RESPONSE | — | **BREAKING** | Clients requesting this media type will receive 406 errors or unparseable content. |
| `CG-RES-005` | Response media type added | `MEDIA_TYPE_ADDED` | RESPONSE | — | **NON_BREAKING** | Existing clients are unaffected. |
| `CG-RES-010` | Response property removed | `PROPERTY_REMOVED` | RESPONSE | — | **BREAKING** | Consumers reading this property will receive nothing and may fail. |
| `CG-RES-011` | Response property added | `PROPERTY_ADDED` | RESPONSE | — | **NON_BREAKING** | Tolerant clients ignore the new property; strict deserializers may fail. |
| `CG-RES-012` | Response property became optional | `PROPERTY_REQUIRED_CHANGED` | RESPONSE | now optional | **POTENTIALLY_BREAKING** | Consumers assuming the property is always present may fail when it is absent. |
| `CG-RES-013` | Response property became required | `PROPERTY_REQUIRED_CHANGED` | RESPONSE | now required | **NON_BREAKING** | The property is now always present; existing clients are unaffected. |
| `CG-RES-014` | Response enum value added | `ENUM_VALUE_ADDED` | RESPONSE | — | **POTENTIALLY_BREAKING** | Clients with exhaustive switches or strict enum deserialization may fail on the new value. |
| `CG-RES-015` | Response enum value removed | `ENUM_VALUE_REMOVED` | RESPONSE | — | **NON_BREAKING** | The server returns fewer values; client handling for that value becomes unused. |
| `CG-RES-016` | Response enum constraint added | `ENUM_CONSTRAINT_ADDED` | RESPONSE | — | **NON_BREAKING** | The server returns a subset of previous values. |
| `CG-RES-017` | Response enum constraint removed | `ENUM_CONSTRAINT_REMOVED` | RESPONSE | — | **POTENTIALLY_BREAKING** | Clients may receive values they do not handle. |
| `CG-RES-018` | Response type changed | `TYPE_CHANGED` | RESPONSE | — | **BREAKING** | Consumers deserializing the old type may fail. |
| `CG-RES-019` | Response value became nullable | `NULLABLE_CHANGED` | RESPONSE | now nullable | **POTENTIALLY_BREAKING** | Consumers not expecting null may fail. |
| `CG-RES-020` | Response value no longer nullable | `NULLABLE_CHANGED` | RESPONSE | — | **NON_BREAKING** | The server returns a subset of previous values. |
| `CG-RES-021` | Response additional properties disallowed | `ADDITIONAL_PROPERTIES_CHANGED` | RESPONSE | narrowed | **NON_BREAKING** | The server returns fewer shapes. |
| `CG-RES-022` | Response additional properties allowed | `ADDITIONAL_PROPERTIES_CHANGED` | RESPONSE | — | **POTENTIALLY_BREAKING** | Clients may receive unexpected properties. |
| `CG-SCH-001` | Format changed | `FORMAT_CHANGED` | any | — | **POTENTIALLY_BREAKING** | Values may be produced or validated differently (e.g. date vs date-time). |
| `CG-SCH-002` | Property now visible on this side of the exchange | `READ_WRITE_ONLY_CHANGED` | any | now visible | **NON_BREAKING** | Behaves like an added property. |
| `CG-SCH-003` | Property no longer visible on this side of the exchange | `READ_WRITE_ONLY_CHANGED` | any | — | **POTENTIALLY_BREAKING** | Behaves like a removed property (readOnly/writeOnly changed). |
| `CG-SCH-010` | Schema composition changed | `COMPOSITION_CHANGED` | any | — | **UNKNOWN** | oneOf/anyOf/not changes require case-by-case analysis; not classified automatically. |
| `CG-SEC-001` | Authentication now required | `SECURITY_REQUIREMENT_CHANGED` | OPERATION | kind=authNewlyRequired | **BREAKING** | Anonymous clients will receive 401 errors. |
| `CG-SEC-002` | Authentication requirement removed (security weakened) | `SECURITY_REQUIREMENT_CHANGED` | OPERATION | kind=authRemoved | **POTENTIALLY_BREAKING** | Clients are unaffected, but the operation is now reachable without credentials. |
| `CG-SEC-003` | Additional authentication alternatives allowed | `SECURITY_REQUIREMENT_CHANGED` | OPERATION | kind=alternativesAdded | **POTENTIALLY_BREAKING** | Existing clients are unaffected; the set of accepted credentials widened. |
| `CG-SEC-004` | Security requirements changed | `SECURITY_REQUIREMENT_CHANGED` | OPERATION | — | **BREAKING** | Existing credentials or scopes may no longer be accepted. |
| `CG-GEN-000` | Unclassified contract change | any | any | no other rule matched | **UNKNOWN** | Review manually. |
