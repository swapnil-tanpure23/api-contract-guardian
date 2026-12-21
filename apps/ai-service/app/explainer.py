"""Explanation use case: redact -> call provider -> validate -> ground -> fallback.

Grounding guarantees enforced here, not in the prompt (ADR 0009):
- every returned explanation references an input fingerprint (invented ones are dropped);
- a model citation is kept only if it names a context item supplied for that finding; anything
  else is dropped and counted as an unsupported citation;
- citation source metadata is copied from the request, never from the model;
- the finding itself is always cited, and an explanation with no usable context is INSUFFICIENT;
- any provider failure or invalid output yields deterministic template explanations with
  status FALLBACK, so callers always know whether a model was involved.
"""

import logging
from dataclasses import dataclass

from pydantic import ValidationError

from app.prompts import PROMPT_VERSION, build_user_message
from app.providers import LlmProvider, ProviderError
from app.redaction import redact
from app.schemas import (
    Citation,
    CitationKind,
    ContextItem,
    EvidenceStatus,
    Explanation,
    ExplanationRequest,
    ExplanationResponse,
    ExplanationStatus,
    FindingEvidence,
    GeneratedBy,
    ModelExplanation,
)

log = logging.getLogger(__name__)

_REDACTED_FIELDS = ("title", "description", "operation", "location", "base_value", "head_value",
                    "client_impact", "remediation")


@dataclass
class _Grounded:
    explanations: list[Explanation]
    unsupported_citations: int
    dropped: int


class Explainer:
    def __init__(self, provider: LlmProvider) -> None:
        self._provider = provider

    async def explain(self, request: ExplanationRequest) -> ExplanationResponse:
        context = {c.id: c.model_copy(update={"text": redact(c.text)}) for c in request.context}
        findings = [self._redacted(f, context) for f in request.findings]
        by_fingerprint = {f.fingerprint: f for f in findings}
        try:
            raw = await self._provider.complete_json(build_user_message(findings, list(context.values())))
            grounded = self._validate_and_ground(raw, by_fingerprint, context)
            explanations = grounded.explanations
            missing = set(by_fingerprint) - {e.fingerprint for e in explanations}
            explanations += [template_explanation(by_fingerprint[fp], context) for fp in sorted(missing)]
            return ExplanationResponse(
                analysis_id=request.analysis_id,
                status=ExplanationStatus.COMPLETED,
                provider=self._provider.name,
                model=self._provider.model,
                prompt_version=PROMPT_VERSION,
                unsupported_citations=grounded.unsupported_citations,
                dropped_explanations=grounded.dropped,
                explanations=self._ordered(explanations, findings),
            )
        except (ProviderError, ValidationError, TypeError, ValueError) as exc:
            log.warning("explanation fallback provider=%s reason=%s", self._provider.name, type(exc).__name__)
            return ExplanationResponse(
                analysis_id=request.analysis_id,
                status=ExplanationStatus.FALLBACK,
                provider=self._provider.name,
                model=self._provider.model,
                prompt_version=PROMPT_VERSION,
                fallback_reason=str(exc) if isinstance(exc, ProviderError) else "invalid model output",
                explanations=[template_explanation(f, context) for f in findings],
            )

    @staticmethod
    def _redacted(finding: FindingEvidence, context: dict[str, ContextItem]) -> FindingEvidence:
        updates: dict = {name: redact(getattr(finding, name)) for name in _REDACTED_FIELDS}
        # Links to context that was not supplied are removed before the model ever sees them.
        updates["context_ids"] = [cid for cid in dict.fromkeys(finding.context_ids) if cid in context]
        return finding.model_copy(update=updates)

    @staticmethod
    def _validate_and_ground(raw: dict, by_fingerprint: dict[str, FindingEvidence],
                             context: dict[str, ContextItem]) -> _Grounded:
        if not isinstance(raw, dict) or not isinstance(raw.get("explanations"), list):
            raise ValueError("model output missing 'explanations' list")
        grounded: dict[str, Explanation] = {}
        unsupported = 0
        dropped = 0
        for item in raw["explanations"]:
            candidate = ModelExplanation.model_validate(item)
            evidence = by_fingerprint.get(candidate.fingerprint)
            if evidence is None or candidate.fingerprint in grounded:
                dropped += 1
                log.warning("dropping explanation for unknown or duplicate fingerprint")
                continue
            allowed = set(evidence.context_ids)
            cited = [cid for cid in dict.fromkeys(candidate.citations) if cid in allowed]
            unsupported += len(set(candidate.citations)) - len(cited)
            status = (EvidenceStatus.GROUNDED if cited and not candidate.insufficientEvidence
                      else EvidenceStatus.INSUFFICIENT)
            grounded[candidate.fingerprint] = Explanation(
                fingerprint=candidate.fingerprint,
                summary=candidate.summary,
                consumerImpact=candidate.consumerImpact,
                suggestedTests=candidate.suggestedTests,
                evidenceStatus=status,
                citations=[finding_citation(evidence)] + [context_citation(context[cid]) for cid in cited],
            )
        return _Grounded(list(grounded.values()), unsupported, dropped)

    @staticmethod
    def _ordered(explanations: list[Explanation], findings: list[FindingEvidence]) -> list[Explanation]:
        position = {f.fingerprint: i for i, f in enumerate(findings)}
        return sorted(explanations, key=lambda e: position[e.fingerprint])


def finding_citation(finding: FindingEvidence) -> Citation:
    return Citation(kind=CitationKind.FINDING, id=finding.fingerprint, ruleId=finding.rule_id,
                    pointer=finding.head_pointer or finding.base_pointer)


def context_citation(item: ContextItem) -> Citation:
    return Citation(kind=CitationKind.CONTEXT, id=item.id, pointer=item.source.pointer, source=item.source)


def template_explanation(finding: FindingEvidence, context: dict[str, ContextItem] | None = None) -> Explanation:
    """Deterministic explanation built only from the evidence fields and the linked context."""
    linked = [context[cid] for cid in finding.context_ids if context and cid in context]
    where = " ".join(p for p in (finding.operation, finding.location) if p)
    summary = f"{finding.title} ({finding.compatibility.value})" + (f" in {where}." if where else ".")
    impact = finding.client_impact or "No client impact statement is available for this rule."
    if not linked:
        impact += " No indexed documentation describes this element, so nothing beyond the finding is known."
    tests = []
    if finding.compatibility in ("BREAKING", "POTENTIALLY_BREAKING") and finding.operation:
        tests.append(f"Verify that existing clients of {finding.operation} still succeed after this change "
                     f"({finding.rule_id}).")
    return Explanation(
        fingerprint=finding.fingerprint,
        summary=summary,
        consumerImpact=impact,
        suggestedTests=tests,
        # A template restates the finding; it only counts as grounded when a source was linked to it.
        evidenceStatus=EvidenceStatus.GROUNDED if linked else EvidenceStatus.INSUFFICIENT,
        generatedBy=GeneratedBy.TEMPLATE,
        citations=[finding_citation(finding)] + [context_citation(c) for c in linked],
    )
