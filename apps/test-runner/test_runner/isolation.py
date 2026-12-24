"""Checks that the container limits this runner depends on are really in place."""

import os
import sys
from pathlib import Path


def problems(root: Path = Path("/")) -> list[str]:
    """What is missing for safe execution; empty when the runner is isolated."""
    if sys.platform != "linux":
        return ["not running in a Linux container"]
    read_only = bool(os.statvfs(root).f_flag & os.ST_RDONLY)
    return evaluate(_read(root / "proc/self/status"), read_only, {
        name: _read(root / "sys/fs/cgroup" / name) for name in ("memory.max", "cpu.max", "pids.max")
    })


def evaluate(status: str, read_only_root: bool, limits: dict[str, str]) -> list[str]:
    fields = dict(line.split(":", 1) for line in status.splitlines() if ":" in line)
    out = []
    if (fields.get("Uid", "0").split() or ["0"])[0] == "0":
        out.append("running as root")
    # Bounding, not only effective: nothing this process starts may gain a capability either.
    if any(int(fields.get(name, "1").strip(), 16) != 0 for name in ("CapEff", "CapPrm", "CapBnd")):
        out.append("Linux capabilities are not dropped")
    if fields.get("NoNewPrivs", "").strip() != "1":
        out.append("no-new-privileges is not set")
    if not read_only_root:
        out.append("the root filesystem is writable")
    for name, value in limits.items():
        if not value.strip() or value.split()[0] == "max":
            out.append(f"no limit in {name}")
    return out


def _read(path: Path) -> str:
    try:
        return path.read_text()
    except OSError:
        return ""
