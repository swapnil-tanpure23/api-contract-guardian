"""Entrypoint: ``python -m contract_server`` serves MCP over streamable HTTP at /mcp."""

import uvicorn
from mcp.server.transport_security import TransportSecuritySettings
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse
from starlette.routing import Route

from contract_server.config import Settings
from contract_server.gateway import Gateway
from contract_server.server import build_server


async def health(_: Request) -> JSONResponse:
    return JSONResponse({"status": "UP"})


def build_app(settings: Settings, gateway: Gateway | None = None) -> Starlette:
    gateway = gateway or Gateway(settings.backend_url, settings.backend_internal_token.get_secret_value(),
                                 settings.gateway_timeout_seconds)
    hosts = [f"127.0.0.1:{settings.mcp_port}", f"localhost:{settings.mcp_port}", *settings.mcp_allowed_hosts]
    # Stateless: each request carries its own capability, so no session can outlive or mix runs.
    app = build_server(gateway).streamable_http_app(
        stateless_http=True,
        json_response=True,
        host=settings.mcp_host,
        transport_security=TransportSecuritySettings(allowed_hosts=hosts),
    )
    app.router.routes.append(Route("/health", health))
    return app


def main() -> None:
    settings = Settings()
    uvicorn.run(build_app(settings), host=settings.mcp_host, port=settings.mcp_port, log_level="info")


if __name__ == "__main__":
    main()
