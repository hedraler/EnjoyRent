"""Protect the stable owner identity HMAC key shared by both local Java services."""
from __future__ import annotations

import hashlib
import hmac
import os
from pathlib import Path
import secrets

from common import ROOT, DatabaseError, admin, connect
from demo import demo_identity, key

DEFAULT = ".local/keys/owner-identity.key"
RESTORE = "Restore the matching local owner identity key before restarting."
DEMO_SAMPLE = """
    SELECT h.applicant_user_id, v.identity_hash
    FROM owner_housing_application h
    JOIN owner_application a ON a.id=h.identity_application_id AND a.applicant_user_id=h.applicant_user_id
    JOIN verified_owner v ON v.id=a.verified_owner_id
    JOIN app_user u ON u.id=a.applicant_user_id
    WHERE h.request_id=%s AND u.username='demo_owner' AND a.status='APPROVED'
"""


def check_databases(cfg: dict, test: bool, secret: bytes | None) -> None:
    """Check only the configured pair. Uninitialized sibling schemas have no owners."""
    # Both database names are validated by common.config. An empty or missing application
    # table in a nonempty schema must fail the preflight, never silently imply zero owners.
    inventory = admin(f"""
        SELECT @@server_uuid,
          (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='{cfg["MYSQL_DATABASE"]}'),
          (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='{cfg["MYSQL_TEST_DATABASE"]}')
    """).split("\t")
    if len(inventory) != 3 or not inventory[0] or not all(n.isdecimal() for n in inventory[1:]):
        raise DatabaseError("Cannot verify the local MySQL database inventory.")
    for browser in (False, True):
        if int(inventory[1 + browser]) == 0:
            if browser == test:
                raise DatabaseError("Initialize the selected local schema before starting the backend.")
            continue
        with connect(cfg, browser) as db, db.cursor() as cur:
            cur.execute("START TRANSACTION READ ONLY")
            cur.execute("SELECT @@server_uuid, EXISTS(SELECT 1 FROM verified_owner)")
            server_id, populated = cur.fetchone()
            if server_id != inventory[0] or populated not in (0, 1):
                raise DatabaseError("Cannot verify that the Windows port serves the local Compose database.")
            if not populated:
                continue
            if secret is None:
                raise DatabaseError("Existing verified owners prevent key generation. " + RESTORE)
            # Match the Java OwnerIdentityHasher against our own fictional seed only.
            cur.execute(DEMO_SAMPLE, (key("housing/1"),))
            sample = cur.fetchone()
            if sample:
                message = ("CN_ID:" + demo_identity(sample[0])).encode()
                if not hmac.compare_digest(sample[1], hmac.digest(secret, message, "sha256").hex()):
                    raise DatabaseError("Owner identity key does not match the demo database. " + RESTORE)


def create_once(path: Path, data: bytes) -> None:
    """Never replace a file created while the database checks were running."""
    path.parent.mkdir(parents=True, exist_ok=True)
    try:
        with path.open("xb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
    except FileExistsError:
        raise DatabaseError("A concurrent key setup was detected. Repeat the preflight.") from None


def ensure(cfg: dict, test: bool = False) -> None:
    configured = cfg.get("OWNER_IDENTITY_KEY_FILE")
    if not configured:
        raise DatabaseError("Missing OWNER_IDENTITY_KEY_FILE. " + RESTORE)
    path = ROOT / configured
    pin = ROOT / ".local/windows-dev/owner-identity.sha256"
    secret = None
    if os.path.lexists(path):
        if not path.is_file() or path.stat().st_size != 32:
            raise DatabaseError("The owner identity key must contain exactly 32 bytes. " + RESTORE)
        secret = path.read_bytes()
        if len(secret) != 32:
            raise DatabaseError("The owner identity key changed during preflight. " + RESTORE)
    elif configured != DEFAULT or path.resolve() != path:
        raise DatabaseError("Cannot create a key outside the default local directory. " + RESTORE)

    pinned = os.path.lexists(pin)
    if pinned:
        if secret is None or not pin.is_file() or pin.stat().st_size != 32 or not hmac.compare_digest(
                pin.read_bytes(), hashlib.sha256(secret).digest()):
            raise DatabaseError("Owner identity key does not match the saved local fingerprint. " + RESTORE)
    # A database restored from a different installation may disagree with both local files.
    check_databases(cfg, test, secret)
    if pinned:
        return
    if secret is None:
        secret = secrets.token_bytes(32)
        create_once(path, secret)
    # The ignored local fingerprint guards subsequent restarts, including non-demo databases.
    # It cannot recover a lost key and is never printed.
    create_once(pin, hashlib.sha256(secret).digest())
