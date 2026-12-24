"""CONTRACT_REVIEW: load evidence -> explain -> plan tests -> compose -> publish (approval) -> finalize."""

import logging
from typing import Any, Literal, TypedDict

from langgraph.checkpoint.base import BaseCheckpointSaver
from langgraph.graph import END, START, StateGraph
from langgraph.graph.state import CompiledStateGraph
from langgraph.types import interrupt
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from app.explainer import Explainer
from app.prompts import PLAN_TESTS, PROMPT_VERSION, build_plan_message
from app.providers import LlmProvider, ProviderError
from app.redaction import redact
from app.schemas import ExplanationRequest
from app.workflows.comment import compose
from app.workflows.tools import ToolCaller, ToolCallError

log = logging.getLogger(__name__)

MAX_FINDINGS = 500
PAGE = 100
MAX_PLAN_FINDINGS = 50
RISKY = ["BREAKING", "POTENTIALLY_BREAKING", "UNKNOWN"]
PROMPT_VERSIONS = f"{PROMPT_VERSION}+{PLAN_TESTS.version}"


class ReviewState(TypedDict, total=False):
    """Plain JSON values only. Never holds the capability, tokens or raw documents."""

    publish: bool
    analysis: dict[str, Any]
    findings: list[dict[str, Any]]
    impact: dict[str, Any]
    pull_request: dict[str, Any]
    explanations: list[dict[str, Any]]
    test_plan: dict[str, Any]
    comment_body: str
    comment: dict[str, Any]
    summary: str


class PlannedScenario(BaseModel):
    """Exactly what the model may propose; status and source are set by code."""

    model_config = ConfigDict(extra="forbid")

    title: str = Field(min_length=1, max_length=200)
    operation: str = Field(max_length=300)
    kind: Literal["BACKWARD_COMPATIBLE_REQUEST", "CONSUMER_DESERIALIZATION", "CONTRACT_EXAMPLE", "NEGATIVE",
                  "REGRESSION"]
    priority: Literal["HIGH", "MEDIUM", "LOW"]
    findings: list[str] = Field(min_length=1, max_length=50)
    steps: list[str] = Field(min_length=1, max_length=12)
    expected: str = Field(min_length=1, max_length=1000)


class PlannedScenarios(BaseModel):
    model_config = ConfigDict(extra="forbid")

    scenarios: list[PlannedScenario] = Field(max_length=10)


class ContractReview:
    def __init__(self, tools: ToolCaller, provider: LlmProvider) -> None:
        self._tools = tools
        self._provider = provider

    def compile(self, saver: BaseCheckpointSaver) -> CompiledStateGraph:
        graph = StateGraph(ReviewState)
        graph.add_node("load_evidence", self.load_evidence, timeout=90)
        graph.add_node("explain", self.explain, timeout=150)
        graph.add_node("plan_tests", self.plan_tests, timeout=120)
        graph.add_node("compose_comment", self.compose_comment)
        graph.add_node("publish_comment", self.publish_comment, timeout=120)
        graph.add_node("finalize", self.finalize)
        graph.add_edge(START, "load_evidence")
        graph.add_edge("load_evidence", "explain")
        graph.add_edge("explain", "plan_tests")
        graph.add_conditional_edges("plan_tests", self._after_plan, ["compose_comment", "finalize"])
        graph.add_edge("compose_comment", "publish_comment")
        graph.add_edge("publish_comment", "finalize")
        graph.add_edge("finalize", END)
        return graph.compile(checkpointer=saver)

    async def load_evidence(self, state: ReviewState) -> ReviewState:
        analysis = await self._tools.call("get_analysis")
        findings: list[dict[str, Any]] = []
        while len(findings) < MAX_FINDINGS:
            page = await self._tools.call("get_findings", compatibility=RISKY, limit=PAGE, offset=len(findings))
            findings += page["items"]
            if not page["items"] or len(findings) >= page["total"]:
                break
        findings.sort(key=lambda f: RISKY.index(f["compatibility"]))
        impact = await self._tools.call("get_consumer_impact")
        pull_request = (await self._tools.call("get_pull_request"))["pullRequest"] if state.get("publish") else {}
        return {"analysis": analysis, "findings": findings, "impact": impact, "pull_request": pull_request}

    async def explain(self, state: ReviewState) -> ReviewState:
        """Reuses the explanation stage's output when it finished; otherwise explains the worst root causes."""
        existing = await self._tools.call("get_explanations")
        if existing["explanations"]:
            return {"explanations": [_slim(e) for e in existing["explanations"] if e.get("fingerprint")]}
        context = await self._tools.call("get_explanation_context", max_root_causes=10)
        if not context.get("findings"):
            return {"explanations": []}
        response = await Explainer(self._provider).explain(ExplanationRequest.model_validate(context))
        return {"explanations": [_slim(e.model_dump(by_alias=True, mode="json")) for e in response.explanations]}

    async def plan_tests(self, state: ReviewState) -> ReviewState:
        plan = await self._tools.call("generate_test_plan")
        if self._provider.model is None or not state["findings"]:
            return {"test_plan": plan}
        fields = ("fingerprint", "ruleId", "compatibility", "title", "operation", "location", "baseValue", "headValue")
        findings = [{k: redact(str(f[k])) if k != "fingerprint" else f[k] for k in fields if f.get(k)}
                    for f in state["findings"][:MAX_PLAN_FINDINGS]]
        message = build_plan_message(findings, [redact(s["title"]) or "" for s in plan["scenarios"]])
        try:
            proposed = PlannedScenarios.model_validate(await self._provider.complete_json(message, PLAN_TESTS))
        except (ProviderError, ValidationError) as exc:
            log.warning("test plan uses the baseline only reason=%s", type(exc).__name__)
            return {"test_plan": plan}
        known = {f["fingerprint"] for f in findings}
        extra = [{**s.model_dump(), "status": "PLANNED", "source": "AGENT"}
                 for s in proposed.scenarios if set(s.findings) <= known]
        return {"test_plan": {**plan, "scenarios": plan["scenarios"] + extra}}

    @staticmethod
    def _after_plan(state: ReviewState) -> str:
        return "compose_comment" if state.get("publish") and state.get("pull_request") else "finalize"

    async def compose_comment(self, state: ReviewState) -> ReviewState:
        return {"comment_body": compose(dict(state))}

    async def publish_comment(self, state: ReviewState) -> ReviewState:
        """Re-executed from the top on resume, so everything before the interrupt must be idempotent.

        The backend decides: an unapproved post is refused there whatever this code does.
        """
        request = await self._request_approval(state)
        while request["status"] == "PENDING":
            interrupt({"approvalId": request["approvalId"]})
            request = await self._request_approval(state)
        comment = {"approvalId": request["approvalId"], "payloadSha256": request["payloadSha256"]}
        if request["status"] in ("REJECTED", "EXPIRED"):
            return {"comment": {**comment, "status": request["status"]}}
        try:
            posted = await self._tools.call("post_pr_comment", approval_id=request["approvalId"])
        except ToolCallError as exc:
            if exc.code == "CAPABILITY_INVALID":
                raise
            # Not repeated: the backend knows whether a second attempt could post twice.
            in_doubt = exc.transient or exc.code == "EXECUTION_IN_DOUBT"
            return {"comment": {**comment, "status": "IN_DOUBT" if in_doubt else "FAILED"}}
        return {"comment": {**comment, "status": "POSTED", "commentId": posted["result"]["commentId"]}}

    async def _request_approval(self, state: ReviewState) -> dict[str, Any]:
        return await self._tools.call("request_pr_comment_approval", body=state["comment_body"])

    async def finalize(self, state: ReviewState) -> ReviewState:
        return {"summary": summarize(state)}


def summarize(state: ReviewState) -> str:
    counts = state["analysis"].get("summary", {})
    consumers = len(state["impact"].get("consumers", []))
    planned = len(state["test_plan"].get("scenarios", []))
    text = (f"{counts.get('breaking', 0)} breaking and {counts.get('potentiallyBreaking', 0)} potentially breaking "
            f"changes; {consumers} registered consumer{'' if consumers == 1 else 's'} affected; "
            f"{planned} test scenario{'' if planned == 1 else 's'} planned.")
    status = state.get("comment", {}).get("status")
    outcomes = {
        "POSTED": " The approved comment was posted.",
        "REJECTED": " The comment was rejected and not posted.",
        "EXPIRED": " The approval request expired and nothing was posted.",
        "FAILED": " The code host refused the comment; it was not posted.",
        "IN_DOUBT": " The code host did not confirm the comment. Check the pull request before posting again.",
    }
    return text + outcomes.get(status or "", "")


def _slim(explanation: dict[str, Any]) -> dict[str, Any]:
    return {k: explanation[k] for k in ("fingerprint", "summary", "consumerImpact", "evidenceStatus", "generatedBy")}
