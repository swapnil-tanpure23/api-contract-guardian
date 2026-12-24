"""Configuration from environment variables, checked at startup."""

import json
import os
import socket
from collections.abc import Mapping
from dataclasses import dataclass, field


class ConfigError(Exception):
    pass


@dataclass(frozen=True)
class Config:
    backend_url: str
    token: str
    runner_id: str
    allowed_hosts: tuple[str, ...]
    allow_private: bool
    allow_unisolated: bool
    poll_seconds: float
    # Origin -> headers, e.g. {"https://staging.example.com": {"Authorization": "Bearer ..."}}
    target_headers: Mapping[str, Mapping[str, str]] = field(default_factory=dict, repr=False)

    @staticmethod
    def load(env: Mapping[str, str] = os.environ) -> "Config":
        token = env.get("TEST_RUNNER_TOKEN", "").strip()
        if not token:
            raise ConfigError("TEST_RUNNER_TOKEN is required")
        backend = env.get("BACKEND_URL", "http://localhost:8080").rstrip("/")
        if not backend.startswith(("http://", "https://")):
            raise ConfigError("BACKEND_URL must be an http(s) URL")
        try:
            headers = json.loads(env.get("RUNNER_TARGET_HEADERS") or "{}")
            poll = float(env.get("RUNNER_POLL_SECONDS") or 2)
        except ValueError:
            raise ConfigError("RUNNER_TARGET_HEADERS must be JSON and RUNNER_POLL_SECONDS a number") from None
        if not isinstance(headers, dict) or not all(
            isinstance(v, dict) and all(isinstance(x, str) for x in v.values()) for v in headers.values()
        ):
            raise ConfigError("RUNNER_TARGET_HEADERS must map an origin to an object of headers")
        return Config(
            backend_url=backend,
            token=token,
            runner_id=(env.get("RUNNER_ID") or socket.gethostname())[:100],
            allowed_hosts=tuple(h.strip().lower() for h in env.get("RUNNER_ALLOWED_HOSTS", "").split(",") if h.strip()),
            allow_private=_flag(env, "RUNNER_ALLOW_PRIVATE_ADDRESSES"),
            allow_unisolated=_flag(env, "RUNNER_ALLOW_UNISOLATED"),
            poll_seconds=max(0.1, poll),
            target_headers={k.rstrip("/").lower(): v for k, v in headers.items()},
        )


def _flag(env: Mapping[str, str], name: str) -> bool:
    return env.get(name, "").strip().lower() == "true"
