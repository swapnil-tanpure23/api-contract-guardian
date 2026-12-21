"""Validated boundary models.

The request carries deterministic findings produced by the Java compatibility engine, plus context
the backend retrieved for them (ADR 0009). The response deliberately has no field for compatibility
or severity: the AI layer cannot reclassify findings. Citation source metadata is copied from the
request by code, never taken from the model.
"""

from enum import StrEnum

from pydantic import BaseModel, ConfigDict, Field


class Compatibility(StrEnum):
    BREAKING = "BREAKING"
    POTENTIALLY_BREAKING = "POTENTIALLY_BREAKING"
    NON_BREAKING = "NON_BREAKING"
    INFORMATIONAL = "INFORMATIONAL"
    UNKNOWN = "UNKNOWN"


CONTEXT_ID = r"^C[0-9]{1,4}$"


class FindingEvidence(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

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
    context_ids: list[str] = Field(default_factory=list, alias="contextIds", max_length=8)


class ContextKind(StrEnum):
    OPERATION = "OPERATION"
    SCHEMA = "SCHEMA"
    DOCUMENT = "DOCUMENT"


class ContextSource(BaseModel):
    """Where a context item comes from; echoed into citations verbatim."""

    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    repository: str | None = Field(default=None, max_length=200)
    commit_sha: str | None = Field(default=None, alias="commitSha", serialization_alias="commitSha", max_length=64)
    path: str | None = Field(default=None, max_length=512)
    pointer: str | None = Field(default=None, max_length=1000)
    line: int | None = Field(default=None, ge=1)
    document_title: str | None = Field(
        default=None, alias="documentTitle", serialization_alias="documentTitle", max_length=300
    )
    section: str | None = Field(default=None, max_length=300)


class ContextItem(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    id: str = Field(pattern=CONTEXT_ID)
    kind: ContextKind
    text: str = Field(max_length=4000)
    source: ContextSource


class ExplanationRequest(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    analysis_id: str = Field(alias="analysisId", max_length=64)
    repository: str | None = Field(default=None, max_length=200)
    head_commit: str | None = Field(default=None, alias="headCommit", pattern=r"^[0-9a-f]{7,40}$")
    findings: list[FindingEvidence] = Field(min_length=1)
    context: list[ContextItem] = Field(default_factory=list, max_length=80)


class CitationKind(StrEnum):
    FINDING = "FINDING"
    CONTEXT = "CONTEXT"


class Citation(BaseModel):
    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    kind: CitationKind
    id: str = Field(description="finding fingerprint or context ID")
    rule_id: str | None = Field(default=None, alias="ruleId", serialization_alias="ruleId")
    pointer: str | None = None
    source: ContextSource | None = None


class EvidenceStatus(StrEnum):
    GROUNDED = "GROUNDED"  # at least one retrieved source supports the explanation
    INSUFFICIENT = "INSUFFICIENT"  # only the finding itself; no indexed documentation found or usable


class GeneratedBy(StrEnum):
    MODEL = "MODEL"
    TEMPLATE = "TEMPLATE"  # deterministic, built from the finding's evidence only


class Explanation(BaseModel):
    """One explanation, always tied to exactly one input finding."""

    model_config = ConfigDict(extra="forbid", populate_by_name=True)

    fingerprint: str
    summary: str = Field(max_length=800)
    consumer_impact: str = Field(alias="consumerImpact", serialization_alias="consumerImpact", max_length=1200)
    suggested_tests: list[str] = Field(
        default_factory=list, alias="suggestedTests", serialization_alias="suggestedTests", max_length=5
    )
    evidence_status: EvidenceStatus = Field(
        default=EvidenceStatus.INSUFFICIENT, alias="evidenceStatus", serialization_alias="evidenceStatus"
    )
    generated_by: GeneratedBy = Field(default=GeneratedBy.MODEL, alias="generatedBy", serialization_alias="generatedBy")
    citations: list[Citation] = Field(default_factory=list)


class ModelExplanation(BaseModel):
    """Exactly what the model may say; validated strictly before anything is used."""

    model_config = ConfigDict(extra="forbid")

    fingerprint: str = Field(max_length=64)
    summary: str = Field(min_length=1, max_length=800)
    consumerImpact: str = Field(min_length=1, max_length=1200)  # noqa: N815 - wire name
    suggestedTests: list[str] = Field(max_length=5)  # noqa: N815
    citations: list[str] = Field(max_length=10)
    insufficientEvidence: bool  # noqa: N815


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
    unsupported_citations: int = Field(default=0, serialization_alias="unsupportedCitations")
    dropped_explanations: int = Field(default=0, serialization_alias="droppedExplanations")
    explanations: list[Explanation]


class EmbeddingRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    texts: list[str] = Field(min_length=1, max_length=128)


class EmbeddingResponse(BaseModel):
    model: str
    dimensions: int
    vectors: list[list[float]]
