"""A tiny payments service to run contract tests against, locally.

    python scripts/demo_payments_service.py            # behaves like samples/openapi/payments-v2.yaml
    python scripts/demo_payments_service.py --version v1   # behaves like payments-v1.yaml

With v2 the generated tests fail, as the findings predict. With v1 they pass.
It keeps data in memory and listens on 127.0.0.1 only. Payment "pay_1" always exists.
"""

import argparse
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlsplit

VERSION = "v2"


def payment(payment_id: str, amount: int = 100, currency: str = "USD") -> dict:
    out = {"id": payment_id, "amount": amount, "currency": currency, "status": "SETTLED"}
    if VERSION == "v1":
        out["legacyStatus"] = "OK"
    else:
        out |= {"status": "REFUNDED", "settledAt": "2026-01-01T00:00:00Z"}
    return out


class Handler(BaseHTTPRequestHandler):
    def do_GET(self) -> None:
        url = urlsplit(self.path)
        if url.path == "/payments":
            if VERSION == "v2" and "region" not in parse_qs(url.query):
                return self.reply(400, {"error": "region is required"})
            return self.reply(200, [payment("pay_1")])
        if url.path == "/payments/pay_1":
            return self.reply(200, payment("pay_1"))
        return self.reply(404, {"error": "not found"})

    def do_POST(self) -> None:
        if urlsplit(self.path).path != "/payments":
            return self.reply(404, {"error": "not found"})
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        required = ["amount", "currency"] + (["reference"] if VERSION == "v2" else [])
        missing = [name for name in required if name not in body]
        if missing:
            return self.reply(400, {"error": f"{missing[0]} is required"})
        if body["currency"] not in (["USD", "EUR"] if VERSION == "v2" else ["USD", "EUR", "JPY"]):
            return self.reply(422, {"error": "unsupported currency"})
        return self.reply(201, payment("pay_2", body["amount"], body["currency"]))

    def do_DELETE(self) -> None:
        if VERSION == "v1" and self.path == "/payments/pay_1":
            return self.reply(204, None)
        return self.reply(405, {"error": "method not allowed"})

    def reply(self, status: int, body: object) -> None:
        data = b"" if body is None else json.dumps(body).encode()
        self.send_response(status)
        if data:
            self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--version", choices=["v1", "v2"], default="v2")
    parser.add_argument("--port", type=int, default=9100)
    args = parser.parse_args()
    VERSION = args.version
    print(f"payments {VERSION} on http://127.0.0.1:{args.port}")
    ThreadingHTTPServer(("127.0.0.1", args.port), Handler).serve_forever()
