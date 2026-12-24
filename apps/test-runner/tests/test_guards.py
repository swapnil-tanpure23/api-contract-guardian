import pytest

from test_runner.config import Config, ConfigError
from test_runner.egress import Target, TargetNotAllowed, address_allowed, host_allowed
from test_runner.isolation import evaluate


def test_hosts_match_exactly_or_by_subdomain_and_port():
    allowed = ["api.example.com", "*.staging.example.com", "local.test:8080"]
    assert host_allowed("api.example.com", 443, "https", allowed)
    assert host_allowed("a.staging.example.com", 443, "https", allowed)
    assert host_allowed("local.test", 8080, "http", allowed)
    for host, port in [("staging.example.com", 443), ("evilstaging.example.com", 443),
                       ("api.example.com.evil.test", 443),
                       ("api.example.com", 8443), ("local.test", 80)]:
        assert not host_allowed(host, port, "https", allowed), host
    assert not host_allowed("api.example.com", 443, "https", [])


@pytest.mark.parametrize("address", ["127.0.0.1", "10.0.0.5", "192.168.1.1", "::1", "fd00::1", "::ffff:127.0.0.1"])
def test_private_addresses_need_the_operators_consent(address):
    assert not address_allowed(address, allow_private=False)
    assert address_allowed(address, allow_private=True)


@pytest.mark.parametrize("address", ["169.254.169.254", "fe80::1", "0.0.0.0", "::", "224.0.0.1",
                                     "::ffff:169.254.169.254"])
def test_metadata_and_special_addresses_are_never_allowed(address):
    assert not address_allowed(address, allow_private=True)


def test_a_target_is_refused_if_any_of_its_addresses_is_private():
    def resolver(*_):
        return ["93.184.216.34", "10.0.0.1"]

    with pytest.raises(TargetNotAllowed):
        Target("https://api.example.com", ["api.example.com"], False, resolver)
    pinned = Target("https://api.example.com/v1/", ["api.example.com"], False, lambda *_: ["93.184.216.34"])
    assert (pinned.address, pinned.port, pinned.prefix) == ("93.184.216.34", 443, "/v1")


@pytest.mark.parametrize("url", ["ftp://api.example.com", "https://u@api.example.com", "https://api.example.com/?a=1"])
def test_only_plain_base_urls(url):
    with pytest.raises(TargetNotAllowed):
        Target(url, ["api.example.com"], False, lambda *_: ["93.184.216.34"])


SAFE = ("Uid:\t10002\t10002\nCapPrm:\t0000000000000000\n"
        "CapEff:\t0000000000000000\nCapBnd:\t0000000000000000\nNoNewPrivs:\t1\n")
LIMITS = {"memory.max": "805306368\n", "cpu.max": "100000 100000\n", "pids.max": "64\n"}


def test_isolation_needs_every_limit():
    assert evaluate(SAFE, True, LIMITS) == []
    assert evaluate(SAFE.replace("10002", "0"), True, LIMITS) == ["running as root"]
    assert evaluate(SAFE.replace("CapBnd:\t0000000000000000", "CapBnd:\t00000000a80425fb"), True, LIMITS) == [
        "Linux capabilities are not dropped"]
    assert evaluate(SAFE.replace("NoNewPrivs:\t1", "NoNewPrivs:\t0"), True, LIMITS) == ["no-new-privileges is not set"]
    assert evaluate(SAFE, False, LIMITS) == ["the root filesystem is writable"]
    assert evaluate(SAFE, True, LIMITS | {"cpu.max": "max 100000"}) == ["no limit in cpu.max"]
    assert len(evaluate("", False, dict.fromkeys(LIMITS, ""))) == 7


def test_configuration_is_checked():
    with pytest.raises(ConfigError):
        Config.load({})
    with pytest.raises(ConfigError):
        Config.load({"TEST_RUNNER_TOKEN": "t", "RUNNER_TARGET_HEADERS": "[1]"})
    config = Config.load({"TEST_RUNNER_TOKEN": "t", "RUNNER_ALLOWED_HOSTS": " A.test, b.test "})
    assert config.allowed_hosts == ("a.test", "b.test")
    assert not config.allow_private and not config.allow_unisolated
