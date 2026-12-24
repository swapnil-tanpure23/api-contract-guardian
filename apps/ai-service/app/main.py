"""FastAPI entrypoint for the AI service."""

import hmac
import logging
import uuid
from collections.abc import Awaitable, Callable

from fastapi import Depends, FastAPI, HTTPException, Request, Response
from fastapi.responses import JSONResponse

from app.config import Settings, get_settings
from app.explainer import Explainer
from app.providers import (
    DisabledProvider,
    EmbeddingProvider,
    LlmProvider,
    OpenAIEmbeddings,
    OpenAIProvider,
    ProviderError,
)
from app.redaction import redact
from app.schemas import EmbeddingRequest, EmbeddingResponse, ExplanationRequest, ExplanationResponse
from app.workflows.runner import WorkflowRunRequest, WorkflowRunResponse, WorkflowUnavailable, run_workflow

logging.basicConfig(level=logging.INFO, format='{"level":"%(levelname)s","logger":"%(name)s","msg":"%(message)s"}')

app = FastAPI(title="API Contract Guardian - AI Service", version="0.3.0")

MAX_EMBED_CHARS = 8000


def build_provider(settings: Settings) -> LlmProvider:
    if settings.ai_provider == "openai":
        assert settings.ai_api_key is not None and settings.ai_model  # guaranteed by Settings validation
        return OpenAIProvider(
            api_key=settings.ai_api_key.get_secret_value(),
            model=settings.ai_model,
            base_url=settings.ai_base_url,
            timeout_seconds=settings.ai_timeout_seconds,
            max_retries=settings.ai_max_retries,
        )
    return DisabledProvider()


def build_embeddings(settings: Settings) -> EmbeddingProvider | None:
    if not settings.ai_embedding_model:
        return None
    assert settings.ai_api_key is not None  # guaranteed by Settings validation
    return OpenAIEmbeddings(
        api_key=settings.ai_api_key.get_secret_value(),
        model=settings.ai_embedding_model,
        base_url=settings.ai_base_url,
        timeout_seconds=settings.ai_timeout_seconds,
        max_retries=settings.ai_max_retries,
    )


_provider: LlmProvider | None = None
_embeddings: EmbeddingProvider | None = None


def get_provider(settings: Settings = Depends(get_settings)) -> LlmProvider:  # noqa: B008
    global _provider
    if _provider is None:
        _provider = build_provider(settings)
    return _provider


def get_explainer(provider: LlmProvider = Depends(get_provider)) -> Explainer:  # noqa: B008
    return Explainer(provider)


def get_embeddings(settings: Settings = Depends(get_settings)) -> EmbeddingProvider | None:  # noqa: B008
    global _embeddings
    if _embeddings is None:
        _embeddings = build_embeddings(settings)
    return _embeddings


@app.middleware("http")
async def correlation_id(request: Request, call_next: Callable[[Request], Awaitable[Response]]) -> Response:
    incoming = request.headers.get("X-Correlation-Id", "")
    cid = incoming if 8 <= len(incoming) <= 64 and incoming.replace("-", "").isalnum() else str(uuid.uuid4())
    response = await call_next(request)
    response.headers["X-Correlation-Id"] = cid
    return response


@app.middleware("http")
async def internal_token(request: Request, call_next: Callable[[Request], Awaitable[Response]]) -> Response:
    """Service-to-service auth: every /v1 call must carry the shared token when one is configured."""
    token = get_settings().ai_service_token
    if token is not None and request.url.path.startswith("/v1/"):
        presented = request.headers.get("X-Internal-Token", "")
        if not hmac.compare_digest(presented.encode(), token.get_secret_value().encode()):
            return JSONResponse(status_code=401, content={"detail": "missing or invalid internal token"})
    return await call_next(request)


@app.get("/health")
async def health(settings: Settings = Depends(get_settings)) -> dict:  # noqa: B008
    return {"status": "UP", "provider": settings.ai_provider,
            "embeddingModel": settings.ai_embedding_model}


@app.post("/v1/explanations", response_model=ExplanationResponse, response_model_by_alias=True)
async def explain(
    request: ExplanationRequest,
    explainer: Explainer = Depends(get_explainer),  # noqa: B008
    settings: Settings = Depends(get_settings),  # noqa: B008
) -> ExplanationResponse:
    if len(request.findings) > settings.max_findings_per_request:
        raise HTTPException(status_code=422, detail=f"at most {settings.max_findings_per_request} findings per request")
    return await explainer.explain(request)


@app.post("/v1/workflows/runs", response_model=WorkflowRunResponse, response_model_by_alias=True)
async def run(
    request: WorkflowRunRequest,
    provider: LlmProvider = Depends(get_provider),  # noqa: B008
    settings: Settings = Depends(get_settings),  # noqa: B008
) -> WorkflowRunResponse:
    """Runs or resumes one workflow attempt. 503 means: retry, nothing completed is lost."""
    try:
        return await run_workflow(request, settings, provider)
    except WorkflowUnavailable as exc:
        raise HTTPException(status_code=503, detail=f"workflow interrupted: {exc}") from exc


@app.post("/v1/embeddings", response_model=EmbeddingResponse)
async def embed(
    request: EmbeddingRequest,
    embeddings: EmbeddingProvider | None = Depends(get_embeddings),  # noqa: B008
) -> EmbeddingResponse:
    if embeddings is None:
        raise HTTPException(status_code=503, detail="no embedding model configured (AI_EMBEDDING_MODEL)")
    if any(len(t) > MAX_EMBED_CHARS for t in request.texts):
        raise HTTPException(status_code=422, detail=f"each text must be at most {MAX_EMBED_CHARS} characters")
    try:
        vectors = await embeddings.embed([redact(t) or "" for t in request.texts])
    except ProviderError as exc:
        raise HTTPException(status_code=502, detail=f"embedding provider failed: {exc}") from exc
    return EmbeddingResponse(model=embeddings.model, dimensions=len(vectors[0]), vectors=vectors)
