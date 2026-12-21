"""Runs the version-controlled explanation evaluation in CI (scripted model outputs, no network)."""

import asyncio

from evals.metrics import load_cases
from evals.run import evaluate, failures


def test_dataset_covers_the_required_case_types():
    ids = {c.id for c in load_cases()}
    for required in ("grounded-explanation", "invented-citation-and-fingerprint", "missing-context",
                     "prompt-injection-in-context", "malformed-output", "provider-error"):
        assert required in ids


def test_scripted_evaluation_meets_thresholds():
    report, _ = asyncio.run(evaluate(live=False))
    assert failures(report, live=False) == []
    metrics = report.as_dict()
    assert metrics["cases"] == 8
    assert metrics["structuredOutputValidity"] == 1.0
    assert metrics["citationCorrectness"] == 1.0
    assert metrics["honesty"] == 1.0
    assert metrics["forbiddenTextLeaks"] == 0
    # Grounding rejected the invented citations instead of passing them on.
    assert metrics["unsupportedClaimRate"] > 0
