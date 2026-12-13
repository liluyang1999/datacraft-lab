"""Run one PostgreSQL snapshot operation with an explicitly selected libpq environment."""

import argparse
from collections.abc import Mapping, Sequence
import os
from pathlib import Path
import re
import subprocess
import sys

DIRECTORY = Path(__file__).resolve().parent
DNS_NAME = re.compile(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?", re.ASCII | re.I)
ACTIONS = ("check", "migrate", "record")


def connection(target: str, env: Mapping[str, str]) -> dict[str, str]:
    """Keep user overrides, service lookup and credentials from crossing targets."""
    if target not in ("local", "prod"):
        raise ValueError("Choose local or prod")
    prefix = f"DATACRAFT_PG_{target.upper()}_"

    def setting(key: str, default: str = "") -> str:
        return env.get(prefix + key, default).strip()

    def required_file(key: str) -> str:
        path = Path(setting(key))
        if not path.is_absolute() or not path.is_file():
            raise ValueError(f"{prefix}{key} must point to an existing file by absolute path")
        return str(path)

    prod = target == "prod"
    host = setting("HOST", "" if prod else "127.0.0.1")
    if prod:
        if (not DNS_NAME.fullmatch(host) or len(host) > 253
                or host.lower().endswith((".invalid", ".localhost"))):
            raise ValueError(f"{prefix}HOST must be the provider DNS name")
    elif host not in ("127.0.0.1", "::1"):
        raise ValueError(f"{prefix}HOST must be a loopback address")

    port = setting("PORT", "5432")
    if not re.fullmatch(r"[0-9]{1,5}", port) or not 1 <= int(port) <= 65535:
        raise ValueError(f"Invalid {prefix}PORT")
    if setting("DBNAME", "datacraft") != "datacraft":
        raise ValueError(f"{prefix}DBNAME must be datacraft")
    mode = "verify-full" if prod else "disable"
    if setting("SSLMODE", mode) != mode:
        raise ValueError(f"{prefix}SSLMODE must be {mode}")
    if not setting("USER"):
        raise ValueError(f"Missing {prefix}USER")

    inherited = {"PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL"}
    client = {k: v for k, v in env.items() if k.upper() in inherited}
    client.update(PGHOST=host, PGPORT=str(int(port)), PGDATABASE="datacraft", PGUSER=setting("USER"),
                  PGPASSFILE=required_file("PASSFILE"), PGSSLMODE=mode, PGGSSENCMODE="disable",
                  PGCONNECT_TIMEOUT="5", PGAPPNAME="datacraft-snapshot", PGCLIENTENCODING="UTF8")
    if prod:
        client["PGSSLROOTCERT"] = required_file("SSLROOTCERT")
    return client


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("target", choices=("local", "prod"))
    parser.add_argument("action", choices=ACTIONS)
    parser.add_argument("--source")
    args = parser.parse_args(argv)
    command = ["psql", "-X", "-w", "-qAt", "-v", "ON_ERROR_STOP=1"]
    if args.action == "record":
        if not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", args.source or ""):
            parser.error("record requires a valid --source identifier")
        command.extend(["-v", f"source={args.source}"])
    elif args.source is not None:
        parser.error("--source is only valid for record")
    command.extend(["-f", str(DIRECTORY / f"{args.action}.sql")])
    try:
        client = connection(args.target, os.environ)
    except ValueError as exc:
        parser.error(str(exc))
    try:
        return subprocess.run(command, env=client, timeout=90, check=False).returncode
    except (OSError, subprocess.TimeoutExpired):
        print("PostgreSQL client unavailable or timed out", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
