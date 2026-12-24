"""Typed configuration, validated at startup."""

from pydantic import Field, SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    backend_url: str = "http://localhost:8080"
    # Must match the backend's BACKEND_INTERNAL_TOKEN. Identifies this service, authorizes nothing by itself.
    backend_internal_token: SecretStr
    # Longer than the backend's per-tool timeout, so the gateway's own answer wins.
    gateway_timeout_seconds: float = Field(default=30.0, gt=0, le=120)
    mcp_host: str = "127.0.0.1"
    mcp_port: int = Field(default=8100, ge=1, le=65535)
    # Host headers accepted besides localhost (DNS-rebinding protection), e.g. ["contract-mcp:8100"].
    mcp_allowed_hosts: list[str] = []
