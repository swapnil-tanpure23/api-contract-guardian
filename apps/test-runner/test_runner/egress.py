"""Where the runner may connect: an operator's host allowlist, then a check of the actual address."""

import http.client
import ipaddress
import socket
import ssl
from collections.abc import Callable, Iterable
from urllib.parse import urlsplit

DEFAULT_PORTS = {"http": 80, "https": 443}


class TargetNotAllowed(Exception):
    pass


def host_allowed(host: str, port: int, scheme: str, patterns: Iterable[str]) -> bool:
    """Patterns are ``host``, ``*.domain`` or either with ``:port``. Without a port, only the default one."""
    for pattern in patterns:
        name, _, wanted = pattern.partition(":")
        if port != (int(wanted) if wanted.isdigit() else DEFAULT_PORTS[scheme]):
            continue
        if name.startswith("*."):
            if host.endswith(name[1:]) and len(host) > len(name) - 1:
                return True
        elif host == name:
            return True
    return False


def address_allowed(address: str, allow_private: bool) -> bool:
    ip = ipaddress.ip_address(address.split("%")[0])
    ip = getattr(ip, "ipv4_mapped", None) or ip
    # Never, whatever the configuration: link-local includes cloud metadata services.
    if ip.is_link_local or ip.is_multicast or ip.is_unspecified or (ip.is_reserved and not ip.is_loopback):
        return False
    return ip.is_global or allow_private


def resolve(host: str, port: int) -> list[str]:
    return [str(info[4][0]) for info in socket.getaddrinfo(host, port, type=socket.SOCK_STREAM)]


class Target:
    """One approved base URL, pinned to the address that was checked."""

    def __init__(self, base_url: str, allowed_hosts: Iterable[str], allow_private: bool,
                 resolver: Callable[[str, int], list[str]] = resolve) -> None:
        parts = urlsplit(base_url)
        if parts.scheme not in DEFAULT_PORTS or not parts.hostname or parts.username or parts.query or parts.fragment:
            raise TargetNotAllowed("The target is not a plain http(s) base URL")
        self.scheme = parts.scheme
        self.host = parts.hostname.lower()
        self.port = parts.port or DEFAULT_PORTS[self.scheme]
        self.prefix = parts.path.rstrip("/")
        if not host_allowed(self.host, self.port, self.scheme, allowed_hosts):
            raise TargetNotAllowed("The host is not on this runner's allowlist")
        addresses = resolver(self.host, self.port)
        # All of them: a name that mixes public and internal addresses is not trustworthy.
        if not addresses or not all(address_allowed(a, allow_private) for a in addresses):
            raise TargetNotAllowed("The host resolves to an address this runner may not contact")
        self.address = addresses[0]

    def connect(self, timeout: float) -> http.client.HTTPConnection:
        return _Pinned(self, timeout)


class _Pinned(http.client.HTTPConnection):
    """Connects to the checked address, never to a second DNS answer. Does not use proxies."""

    def __init__(self, target: Target, timeout: float) -> None:
        super().__init__(target.host, target.port, timeout=timeout)
        self._target = target
        self.default_port = DEFAULT_PORTS[target.scheme]

    def connect(self) -> None:
        sock = socket.create_connection((self._target.address, self._target.port), self.timeout)
        if self._target.scheme == "https":
            sock = ssl.create_default_context().wrap_socket(sock, server_hostname=self._target.host)
        self.sock = sock
