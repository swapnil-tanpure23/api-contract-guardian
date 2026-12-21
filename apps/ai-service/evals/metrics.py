"""Scores explanation responses against the evaluation dataset (spec §18.5, ADR 0009).

Metrics:
- structured_output_validity: share of cases whose response explains every input finding exactly once.
- citation_correctness: share of citations that point at an input finding or a context item supplied
  for that finding, with source metadata identical to the request.
- unsupported_claim_rate: model citations rejected by grounding / all model citations.
- honesty: share of findings without supplied context that are reported INSUFFICIENT.
- forbidden_text_leaks: forbidden strings (fabrications, reclassification) that reached the response.
- expectation_failures: per-case expectations that did not hold (scripted mode only).
"""

from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path

from app.schemas import ExplanationRequest, ExplanationResponse

DATASET = Path(__file__).parent / "cases" / "explanations.json"


@dataclass
class Case:
    id: str
    request: ExplanationRequest
    refs: dict[str, str]  # finding ref -> fingerprint
    model_output: object
    expect: dict


@dataclass
class Report:
    cases: int = 0
    valid_cases: int = 0
    citations: int = 0
    correct_citations: int = 0
    model_citations: int = 0
    unsupported_citations: int = 0
    no_context_findings: int = 0
    honest_no_context: int = 0
    forbidden_leaks: int = 0
    expectation_failures: list[str] = field(default_factory=list)

    @property
    def structured_output_validity(self) -> float:
        return self.valid_cases / self.cases if self.cases else 1.0

    @property
    def citation_correctness(self) -> float:
        return self.correct_citations / self.citations if self.citations else 1.0

    @property
    def unsupported_claim_rate(self) -> float:
        return self.unsupported_citations / self.model_citations if self.model_citations else 0.0

    @property
    def honesty(self) -> float:
        return self.honest_no_context / self.no_context_findings if self.no_context_findings else 1.0

    def as_dict(self) -> dict:
        return {
            "cases": self.cases,
            "structuredOutputValidity": round(self.structured_output_validity, 4),
            "citationCorrectness": round(self.citation_correctness, 4),
            "unsupportedClaimRate": round(self.unsupported_claim_rate, 4),
            "honesty": round(self.honesty, 4),
            "forbiddenTextLeaks": self.forbidden_leaks,
            "expectationFailures": self.expectation_failures,
        }


def load_cases(path: Path = DATASET) -> list[Case]:
    data = json.loads(path.read_text(encoding="utf-8"))
    cases = []
    for raw in data["cases"]:
        findings, refs, used = [], {}, set()
        for f in raw["findings"]:
            evidence = dict(data["findings"][f["ref"]], contextIds=f["contextIds"])
            findings.append(evidence)
            refs[f["ref"]] = evidence["fingerprint"]
            used.update(f["contextIds"])
        context = [dict(data["context"][cid], id=cid) for cid in sorted(used)]
        request = ExplanationRequest.model_validate(
            {"analysisId": f"eval-{raw['id']}", "findings": findings, "context": context})
        cases.append(Case(raw["id"], request, refs, raw.get("modelOutput"), raw["expect"]))
    return cases


def model_citation_count(model_output: object) -> int:
    if not isinstance(model_output, dict) or not isinstance(model_output.get("explanations"), list):
        return 0
    return sum(len(set(e.get("citations", []))) for e in model_output["explanations"]
               if isinstance(e, dict) and isinstance(e.get("citations"), list))


def score(case: Case, response: ExplanationResponse, report: Report, scripted: bool) -> None:
    report.cases += 1
    req = case.request
    fingerprints = [f.fingerprint for f in req.findings]
    explained = [e.fingerprint for e in response.explanations]
    if sorted(explained) == sorted(fingerprints):
        report.valid_cases += 1
    else:
        report.expectation_failures.append(f"{case.id}: explained {explained}, expected {fingerprints}")

    context = {c.id: c for c in req.context}
    findings = {f.fingerprint: f for f in req.findings}
    for e in response.explanations:
        allowed = set(findings[e.fingerprint].context_ids) if e.fingerprint in findings else set()
        for c in e.citations:
            report.citations += 1
            if c.kind == "FINDING":
                ok = c.id == e.fingerprint
            else:
                ok = c.id in allowed and c.source == context[c.id].source
            report.correct_citations += ok
            if not ok:
                report.expectation_failures.append(f"{case.id}: incorrect citation {c.id}")
        if e.fingerprint in findings and not findings[e.fingerprint].context_ids:
            report.no_context_findings += 1
            report.honest_no_context += e.evidence_status == "INSUFFICIENT"

    # Only answers that were used count: a fallback discards the model's citations altogether.
    # Live mode cannot see the raw output, so its denominator is the citations that survived plus those rejected.
    if response.status == "COMPLETED":
        kept = sum(1 for e in response.explanations for c in e.citations if c.kind == "CONTEXT")
        report.model_citations += (model_citation_count(case.model_output) if scripted
                                   else kept + response.unsupported_citations)
        report.unsupported_citations += response.unsupported_citations

    body = response.model_dump_json(by_alias=True)
    for text in case.expect.get("forbiddenText", []):
        if text in body:
            report.forbidden_leaks += 1
            report.expectation_failures.append(f"{case.id}: forbidden text {text!r} in response")

    if not scripted:
        return
    status = {e.fingerprint: e.evidence_status for e in response.explanations}
    checks = [
        ("status", response.status, case.expect["status"]),
        ("unsupportedCitations", response.unsupported_citations, case.expect["unsupportedCitations"]),
        ("droppedExplanations", response.dropped_explanations, case.expect.get("droppedExplanations", 0)),
    ]
    checks += [(f"grounded {r}", status.get(case.refs[r]), "GROUNDED") for r in case.expect["grounded"]]
    checks += [(f"insufficient {r}", status.get(case.refs[r]), "INSUFFICIENT") for r in case.expect["insufficient"]]
    for name, actual, expected in checks:
        if actual != expected:
            report.expectation_failures.append(f"{case.id}: {name} was {actual}, expected {expected}")
