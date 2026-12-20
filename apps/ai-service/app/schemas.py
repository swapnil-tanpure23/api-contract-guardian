"""Validated boundary models.

The request carries deterministic findings produced by the Java compatibility engine. The response
deliberately has no field for compatibility or severity: the AI layer cannot reclassify findings.
"""

from enum import StrEnum

from pydantic import BaseModel, ConfigDict, Field


class Compatibility(StrEnum):
    BREAKING = "BREAKING"
    POTENTIALLY_BREAKING = "POTENTIALLY_BREAKING"
    NON_BREAKING = "NON_BREAKING"
    INFORMATIONAL = "INFORMATIONAL"
    UNKNOWN = "UNKNOWN"


class FindingEvidence(BaseModel):
    model_config = ConfigDict(extra="forbid")

    fingerprint: str = Field(pattern=r"^[0-9a-f]{8,64}$")
    rule_id: str = Field(alias="ruleId", max_length=32)
    compatibility: Compatibility
    severity: str = Field(max_length=16)
    title: str = Field(max_length=200)
    description: str = Field(max_length=2000)
    operation: str | None = Field(default=None, max_length=300)
    location: str | None = Field(default=None, max_length=500)
    base_pointer: str | None = Field(default=None, alias="basePointer", max_length=500)
    head_pointer: str | None = Field(default=None, alias="headPointer", max_length=500)
    base_value: str | None = Field(default=None, alias="baseValue", max_length=500)
    head_value: str | None = Field(default=None, alias="headValue", max_length=500)
    client_impact: str | None = Field(default=None, alias="clientImpact", max_length=1000)
    remediation: str | None = Field(default=None, max_length=1000)


class ExplanationRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    analysis_id: str = Field(alias="analysisId", max_length=64)
    repository: str | None = Field(default=None, max_length=200)
    head_commit: str | None = Field(default=None, alias="headCommit", pattern=r"^[0-9a-f]{7,40}$")
    findings: list[FindingEvidence] = Field(min_length=1)


class Citation(BaseModel):
    model_config = ConfigDict(extra="forbid")

    fingerprint: str
    rule_id: str = Field(alias="ruleId", serialization_alias="ruleId")
    pointer: str | None = None


class Explanation(BaseModel):
    """One explanation, always tied to exactly one input finding."""

    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    fingerprint: str
    summary: str = Field(max_length=800)
    consumer_impact: str = Field(alias="consumerImpact", serialization_alias="consumerImpact", max_length=1200)
    suggested_tests: list[str] = Field(
        default_factory=list, alias="suggestedTests", serialization_alias="suggestedTests", max_length=5
    )
    citations: list[Citation] = Field(default_factory=list)


class ExplanationStatus(StrEnum):
    COMPLETED = "COMPLETED"
    FALLBACK = "FALLBACK"  # deterministic template used (provider disabled, failed, or output invalid)


class ExplanationResponse(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    analysis_id: str = Field(serialization_alias="analysisId")
    status: ExplanationStatus
    provider: str
    model: str | None = None
    prompt_version: str = Field(serialization_alias="promptVersion")
    fallback_reason: str | None = Field(default=None, serialization_alias="fallbackReason")
    explanations: list[Explanation]
