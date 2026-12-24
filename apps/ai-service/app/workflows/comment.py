"""Deterministic Markdown for the pull request comment. Repository and model text is rendered inert."""

import re

MARKER = "<!-- api-contract-guardian:review -->"
MAX_FINDINGS = 10
MAX_SCENARIOS = 15
MAX_CHARS = 20_000
_ZWSP = "\u200b"
_LABEL = {"BREAKING": "Breaking", "POTENTIALLY_BREAKING": "Potentially breaking", "UNKNOWN": "Unknown"}


def plain(text: object, limit: int = 400) -> str:
    """One line of text with no Markdown, HTML, links, mentions or issue references."""
    value = re.sub(r"[\x00-\x1f\x7f-\x9f\u200b-\u200f\u202a-\u202e\u2066-\u2069\s]+", " ", str(text or "")).strip()
    if len(value) > limit:
        value = value[: limit - 1] + "…"
    value = re.sub(r"([\\`*_\[\]<>|~!])", r"\\\1", value)
    value = value.replace("@", "@" + _ZWSP).replace("#", "#" + _ZWSP).replace("://", ":" + _ZWSP + "//")
    return re.sub(r"(?i)\bwww\.", "www" + _ZWSP + ".", value)


def compose(state: dict) -> str:
    counts = state["analysis"].get("summary", {})
    lines = [
        MARKER,
        "### API contract review",
        "",
        f"**{counts.get('breaking', 0)}** breaking, **{counts.get('potentiallyBreaking', 0)}** potentially breaking "
        f"in `{re.sub(r'[`\s]', '', str(state['analysis'].get('specPath', '')))}`.",
    ]
    consumers = state.get("impact", {}).get("consumers", [])
    if consumers:
        names = ", ".join(plain(c.get("name"), 80) for c in consumers[:10])
        more = f" and {len(consumers) - 10} more" if len(consumers) > 10 else ""
        lines += ["", f"Registered consumers affected: {names}{more}."]
    explanations = {e["fingerprint"]: e for e in state.get("explanations", [])}
    seen: set[str] = set()
    items = []
    for f in state.get("findings", []):
        if f["rootCauseKey"] not in seen:
            seen.add(f["rootCauseKey"])
            items.append(f)
    if items:
        lines += ["", "#### Findings"]
    for f in items[:MAX_FINDINGS]:
        lines.append(f"- **{_LABEL.get(f['compatibility'], 'Other')}:** {plain(f['title'])} "
                     f"({plain(f.get('operation'), 200)}, {f['ruleId']})")
        explanation = explanations.get(f["fingerprint"])
        if explanation:
            source = "AI-generated" if explanation["generatedBy"] == "MODEL" else "from the rule"
            lines.append(f"  {plain(explanation['consumerImpact'], 600)} _({source})_")
    if len(items) > MAX_FINDINGS:
        lines.append(f"- {len(items) - MAX_FINDINGS} more in the full report.")
    scenarios = state.get("test_plan", {}).get("scenarios", [])
    if scenarios:
        lines += ["", "#### Suggested tests (not run)"]
        lines += [f"- [ ] {plain(s['title'], 200)}" for s in scenarios[:MAX_SCENARIOS]]
        if len(scenarios) > MAX_SCENARIOS:
            lines.append(f"- {len(scenarios) - MAX_SCENARIOS} more in the full plan.")
    lines += ["", "_Classifications come from deterministic rules. A maintainer approved this comment._"]
    return "\n".join(lines)[:MAX_CHARS]
