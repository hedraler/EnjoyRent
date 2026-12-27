"""Offline failure drill. Provider rejection must not halt unrelated services or sessions."""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import sys


def main():
    agent = Path(__file__).resolve().parents[3] / "rent-agent"
    executable = agent / ".venv" / ("Scripts/python.exe" if os.name == "nt" else "bin/python")
    env = {k: v for k, v in os.environ.items() if k.upper() in {
        "PATH", "LANG", "HOME", "TEMP", "TMP", "SYSTEMROOT", "WINDIR", "USERPROFILE"
    }}
    env.update(PYTHON_DOTENV_DISABLED="1", RENT_SOURCE="demo", RENT_VECTORS="offline",
               RENT_PARSER="local", RENT_RERANK="0", RENT_AMAP_ACTIVE="0")
    return subprocess.run(
        [str(executable) if executable.is_file() else sys.executable, "-B", "-X", "utf8",
         "-m", "pytest", "-p", "no:cacheprovider", "-q", "tests/test_execution_budget.py",
         "tests/test_platform_cloud.py", "tests/test_platform_boundaries.py"],
        cwd=agent, env=env, check=False,
    ).returncode


if __name__ == "__main__":
    raise SystemExit(main())
