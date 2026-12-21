"""Runs the explanation evaluation.

    python -m evals.run            # scripted model outputs; deterministic; what CI runs
    python -m evals.run --live     # the configured provider (AI_PROVIDER, AI_MODEL, AI_API_KEY) answers

Prints the metrics as JSON and exits non-zero when a threshold is missed.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
import time

from app.explainer import Explainer
from app.providers import ProviderError
from evals.metrics import Report, load_cases, score

THRESHOLDS = {"structuredOutputValidity": 1.0, "citationCorrectness": 1.0, "honesty": 1.0}


class ScriptedProvider:
    name = "scripted"
    model = "scripted"

    def __init__(self, output: object) -> None:
        self.output = output

    async def complete_json(self, user_message: str) -> dict:
        if isinstance(self.output, dict) and "error" in self.output:
            raise ProviderError(self.output["error"])
        if not isinstance(self.output, dict):
            raise ValueError("model returned non-JSON text")
        return self.output


async def evaluate(live: bool) -> tuple[Report, float]:
    report = Report()
    provider = None
    if live:
        from app.config import get_settings
        from app.main import build_provider

        provider = build_provider(get_settings())
    started = time.perf_counter()
    for case in load_cases():
        explainer = Explainer(provider if live else ScriptedProvider(case.model_output))
        response = await explainer.explain(case.request)
        score(case, response, report, scripted=not live)
    return report, time.perf_counter() - started


def failures(report: Report, live: bool) -> list[str]:
    metrics = report.as_dict()
    missed = [f"{k}={metrics[k]} < {v}" for k, v in THRESHOLDS.items() if metrics[k] < v]
    if report.forbidden_leaks:
        missed.append(f"forbiddenTextLeaks={report.forbidden_leaks}")
    if not live and report.expectation_failures:
        missed.extend(report.expectation_failures)
    return missed


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--live", action="store_true", help="use the configured model instead of scripts")
    args = parser.parse_args()
    report, seconds = asyncio.run(evaluate(args.live))
    print(json.dumps({**report.as_dict(), "mode": "live" if args.live else "scripted",
                      "seconds": round(seconds, 2)}, indent=2))
    missed = failures(report, args.live)
    for line in missed:
        print("FAILED:", line, file=sys.stderr)
    return 1 if missed else 0


if __name__ == "__main__":
    sys.exit(main())
