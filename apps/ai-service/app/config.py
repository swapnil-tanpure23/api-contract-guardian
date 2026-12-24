"""Typed configuration, validated at startup."""

from functools import lru_cache
from typing import Literal

from pydantic import Field, SecretStr, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    app_env: str = "local"
    ai_provider: Literal["none", "openai"] = "none"
    ai_api_key: SecretStr | None = None
    ai_model: str | None = None
    # Embeddings are optional: the backend's built-in hashing embedder is used when this is unset.
    ai_embedding_model: str | None = None
    # Shared secret the backend sends as X-Internal-Token. Required on every /v1 call when set.
    ai_service_token: SecretStr | None = None
    ai_base_url: str = "https://api.openai.com/v1"
    ai_timeout_seconds: float = Field(default=20.0, gt=0, le=120)
    ai_max_retries: int = Field(default=1, ge=0, le=3)
    # Agent workflows (ADR 0010): unavailable until the internal token is set.
    backend_url: str = "http://localhost:8080"
    backend_internal_token: SecretStr | None = None
    contract_mcp_url: str = "http://localhost:8100/mcp"
    tool_timeout_seconds: float = Field(default=35.0, gt=0, le=120)
    # Keep below the backend's AGENT_RUN_TIMEOUT so this service reports the timeout itself.
    workflow_timeout_seconds: float = Field(default=270.0, gt=0, le=1800)
    max_findings_per_request: int = Field(default=100, ge=1, le=500)

    @model_validator(mode="after")
    def _provider_requirements(self) -> "Settings":
        if self.ai_provider == "openai" and (self.ai_api_key is None or not self.ai_model):
            raise ValueError("AI_PROVIDER=openai requires AI_API_KEY and AI_MODEL")
        if self.ai_embedding_model and self.ai_api_key is None:
            raise ValueError("AI_EMBEDDING_MODEL requires AI_API_KEY")
        if self.app_env not in ("local", "test") and self.ai_service_token is None:
            raise ValueError("AI_SERVICE_TOKEN is required outside local/test (APP_ENV)")
        return self


@lru_cache
def get_settings() -> Settings:
    return Settings()
