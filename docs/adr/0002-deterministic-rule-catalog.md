# ADR 0002: Deterministic diff + declarative, versioned rule catalog

- Status: accepted
- Date: 2026-12-20

## Context
Compatibility classification is the product's core and must be reproducible, testable without
an LLM, and configurable by policy (spec §2, §11).

## Decision
- Normalize documents into a canonical model (`NormalizedContract`) that drops formatting and
  metadata; compare models, never text.
- The diff engine emits *unclassified* `ContractChange`s carrying a `Direction`
  (REQUEST / RESPONSE / OPERATION) and attributes.
- Classification is done by `CompatibilityRule` strategies. Built-in rules are declarative
  records (`DeclarativeRule`) in `RuleCatalog`, ordered, first match wins, each with stable ID,
  default classification, client impact, assumptions and remediation.
- A catch-all rule classifies unmatched changes as UNKNOWN.
- The catalog has a version (`RuleCatalog.VERSION`) stored on every analysis; the logical
  analysis identity includes rule-set and policy version.

## Consequences
- Adding a rule is data + one test row; ordering mistakes are caught by the matrix test
  asserting the fallback never fires for known cases.
- Rule wording changes do not need a version bump; classification changes do.
