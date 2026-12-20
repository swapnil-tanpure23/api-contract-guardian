"""FastAPI entrypoint for the AI service."""

import logging
import uuid
from collections.abc import Awaitable, Callable

from fastapi import Depends, FastAPI, HTTPException, Request, Response

from app.config import Settings, get_settings
from app.explainer import Explainer
from app.providers import DisabledProvider, LlmProvider, OpenAIProvider
from app.schemas import ExplanationRequest, ExplanationResponse

logging.basicConfig(level=logging.INFO, format='{"level":"%(levelname)s","logger":"%(name)s","msg":"%(message)s"}')

app = FastAPI(title="API Contract Guardian - AI Service", version="0.1.0")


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


_provider: LlmProvider | None = None


def get_explainer(settings: Settings = Depends(get_settings)) -> Explainer:  # noqa: B008
    global _provider
    if _provider is None:
        _provider = build_provider(settings)
    return Explainer(_provider)


@app.middleware("http")
async def correlation_id(request: Request, call_next: Callable[[Request], Awaitable[Response]]) -> Response:
    incoming = request.headers.get("X-Correlation-Id", "")
    cid = incoming if 8 <= len(incoming) <= 64 and incoming.replace("-", "").isalnum() else str(uuid.uuid4())
    response = await call_next(request)
    response.headers["X-Correlation-Id"] = cid
    return response


@app.get("/health")
async def health(settings: Settings = Depends(get_settings)) -> dict:  # noqa: B008
    return {"status": "UP", "provider": settings.ai_provider}


@app.post("/v1/explanations", response_model=ExplanationResponse, response_model_by_alias=True)
async def explain(
    request: ExplanationRequest,
    explainer: Explainer = Depends(get_explainer),  # noqa: B008
    settings: Settings = Depends(get_settings),  # noqa: B008
) -> ExplanationResponse:
    if len(request.findings) > settings.max_findings_per_request:
        raise HTTPException(status_code=422, detail=f"at most {settings.max_findings_per_request} findings per request")
    return await explainer.explain(request)
