"""Explanation use case: redact -> call provider -> validate -> ground -> fallback.

Grounding guarantees enforced here, not in the prompt:
- every returned explanation references an input fingerprint (invented ones are dropped);
- citations are attached by this code from the input evidence, never taken from the model;
- any provider failure or invalid output yields deterministic template explanations with
  status FALLBACK, so callers always know whether a model was involved.
"""

import logging

from pydantic import ValidationError

from app.prompts import PROMPT_VERSION, build_user_message
from app.providers import LlmProvider, ProviderError
from app.redaction import redact
from app.schemas import (
    Citation,
    Explanation,
    ExplanationRequest,
    ExplanationResponse,
    ExplanationStatus,
    FindingEvidence,
)

log = logging.getLogger(__name__)

_REDACTED_FIELDS = ("title", "description", "operation", "location", "base_value", "head_value",
                    "client_impact", "remediation")


class Explainer:
    def __init__(self, provider: LlmProvider) -> None:
        self._provider = provider

    async def explain(self, request: ExplanationRequest) -> ExplanationResponse:
        findings = [self._redacted(f) for f in request.findings]
        by_fingerprint = {f.fingerprint: f for f in findings}
        try:
            raw = await self._provider.complete_json(build_user_message(findings))
            explanations = self._validate_and_ground(raw, by_fingerprint)
            missing = set(by_fingerprint) - {e.fingerprint for e in explanations}
            explanations += [template_explanation(by_fingerprint[fp]) for fp in sorted(missing)]
            return ExplanationResponse(
                analysis_id=request.analysis_id,
                status=ExplanationStatus.COMPLETED,
                provider=self._provider.name,
                model=self._provider.model,
                prompt_version=PROMPT_VERSION,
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
                explanations=[template_explanation(f) for f in findings],
            )

    @staticmethod
    def _redacted(finding: FindingEvidence) -> FindingEvidence:
        updates = {name: redact(getattr(finding, name)) for name in _REDACTED_FIELDS}
        return finding.model_copy(update=updates)

    @staticmethod
    def _validate_and_ground(raw: dict, by_fingerprint: dict[str, FindingEvidence]) -> list[Explanation]:
        if not isinstance(raw, dict) or not isinstance(raw.get("explanations"), list):
            raise ValueError("model output missing 'explanations' list")
        grounded: dict[str, Explanation] = {}
        for item in raw["explanations"]:
            candidate = Explanation.model_validate({**item, "citations": []})
            evidence = by_fingerprint.get(candidate.fingerprint)
            if evidence is None:
                log.warning("dropping explanation for unknown fingerprint")
                continue
            if candidate.fingerprint in grounded:
                continue
            grounded[candidate.fingerprint] = candidate.model_copy(update={"citations": [citation(evidence)]})
        return list(grounded.values())

    @staticmethod
    def _ordered(explanations: list[Explanation], findings: list[FindingEvidence]) -> list[Explanation]:
        position = {f.fingerprint: i for i, f in enumerate(findings)}
        return sorted(explanations, key=lambda e: position[e.fingerprint])


def citation(finding: FindingEvidence) -> Citation:
    return Citation(fingerprint=finding.fingerprint, ruleId=finding.rule_id,
                    pointer=finding.head_pointer or finding.base_pointer)


def template_explanation(finding: FindingEvidence) -> Explanation:
    """Deterministic explanation built only from the evidence fields."""
    where = " ".join(p for p in (finding.operation, finding.location) if p)
    summary = f"{finding.title} ({finding.compatibility.value})" + (f" in {where}." if where else ".")
    impact = finding.client_impact or "No client impact statement is available for this rule."
    tests = []
    if finding.compatibility in ("BREAKING", "POTENTIALLY_BREAKING") and finding.operation:
        tests.append(f"Verify that existing clients of {finding.operation} still succeed after this change "
                     f"({finding.rule_id}).")
    return Explanation(
        fingerprint=finding.fingerprint,
        summary=summary,
        consumerImpact=impact,
        suggestedTests=tests,
        citations=[citation(finding)],
    )
