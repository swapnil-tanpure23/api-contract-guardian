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
    ai_base_url: str = "https://api.openai.com/v1"
    ai_timeout_seconds: float = Field(default=20.0, gt=0, le=120)
    ai_max_retries: int = Field(default=1, ge=0, le=3)
    max_findings_per_request: int = Field(default=100, ge=1, le=500)

    @model_validator(mode="after")
    def _provider_requirements(self) -> "Settings":
        if self.ai_provider == "openai" and (self.ai_api_key is None or not self.ai_model):
            raise ValueError("AI_PROVIDER=openai requires AI_API_KEY and AI_MODEL")
        return self


@lru_cache
def get_settings() -> Settings:
    return Settings()
