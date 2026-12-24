import logging
import signal
import sys

from .config import Config, ConfigError
from .isolation import problems
from .supervisor import Supervisor

log = logging.getLogger("test_runner")


def main() -> int:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
    try:
        config = Config.load()
    except ConfigError as e:
        log.error("%s", e)
        return 2
    missing = problems()
    for problem in missing:
        log.warning("isolation: %s", problem)
    if missing and not config.allow_unisolated:
        log.error("refusing to run without isolation; see infrastructure/compose/test-runner.yml")
        return 3
    if not config.allowed_hosts:
        log.warning("RUNNER_ALLOWED_HOSTS is empty: every target will be refused")
    supervisor = Supervisor(config, "none" if missing else "container")
    for name in (signal.SIGINT, signal.SIGTERM):
        signal.signal(name, lambda *_: supervisor.stop.set())
    log.info("runner %s ready", config.runner_id)
    supervisor.serve()
    return 0


if __name__ == "__main__":
    sys.exit(main())
