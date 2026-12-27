"""PostgreSQL bucket moves. Use the existing 256-bucket map, never recalculate its route."""
from __future__ import annotations

import argparse
import hashlib
import json
import time

RELATIONS = {
    "user_post_view": ("promotion", "user_id", "user_id,post_id"),
    "user_property_view": ("promotion", "user_id", "user_id,property_id"),
    "social_notification": ("message", "recipient_user_id", "id"),
}


def bucket(user):
    if type(user) is not int or not 0 < user < 2**63:
        raise ValueError("Positive user id required")
    return hashlib.sha256(str(user).encode("ascii")).digest()[0]


def placements(source, tables):
    """Use the source's frozen routing map. Matching physical digests alone cannot detect an old split bucket."""
    if "shard_map" not in tables:
        return {}
    routes = {name: {} for name in RELATIONS if name + "_00" in tables}
    with source.cursor() as cursor:
        cursor.execute("SELECT relation_name,bucket,partition_id,epoch FROM shard_map")
        for name, slot, part, epoch in cursor:
            if (name not in routes or type(slot) is not int or slot not in range(256) or slot in routes[name]
                    or type(part) is not int or part not in range(4) or type(epoch) is not int or epoch < 0):
                raise RuntimeError("Unexpected source bucket route")
            routes[name][slot] = part
    if not routes or any(len(items) != 256 for items in routes.values()):
        raise RuntimeError("Incomplete source bucket map")
    mapping = {f"{name}_{part:02d}": (RELATIONS[name][1], items, part)
               for name, items in routes.items() for part in range(4)}
    if not mapping.keys() <= set(tables):
        raise RuntimeError("Missing physical partition")
    return mapping


def routing(db, name, slot, lock=False):
    if name not in RELATIONS or type(slot) is not int or not 0 <= slot < 256:
        raise ValueError("Invalid bucket")
    row = db.execute("SELECT partition_id,epoch FROM shard_map WHERE relation_name=%s AND bucket=%s"
                     + (" FOR UPDATE" if lock else ""), (name, slot)).fetchone()
    if not row or row[0] not in range(4):
        raise RuntimeError("Invalid routing map")
    return row


def digest(db, table, predicate, order, slot):
    hasher = hashlib.sha256()
    count = 0
    with db.cursor(name="check_shard") as cursor:
        cursor.execute(f"SELECT to_jsonb(t)::text FROM {table} t WHERE {predicate} ORDER BY {order}", (slot,))
        for (row,) in cursor:
            hasher.update(row.encode() + b"\n")
            count += 1
    return count, hasher.hexdigest()


def move(target, name, slot, destination, expected_epoch):
    if (name not in RELATIONS or RELATIONS[name][0] != target.service
            or type(destination) is not int or destination not in range(4)
            or type(expected_epoch) is not int or expected_epoch < 0):
        raise ValueError("Unexpected relation, destination or epoch")
    start = time.monotonic()
    _, key, order = RELATIONS[name]
    predicate = f"get_byte(sha256(convert_to({key}::text,'UTF8')),0)=%s"
    with target.connect() as db, db.transaction():
        # Application readers and writers retain FOR SHARE on this row until commit.
        current, epoch = routing(db, name, slot, True)
        if current == destination or epoch != expected_epoch:
            raise RuntimeError("Stale move or same destination")
        source, dest = f"{name}_{current:02d}", f"{name}_{destination:02d}"
        for part in range(4):
            if part != current and db.execute(
                f"SELECT 1 FROM {name}_{part:02d} WHERE {predicate} LIMIT 1", (slot,)
            ).fetchone():
                raise RuntimeError("Bucket is already split across partitions")
        count, checksum = digest(db, source, predicate, order, slot)
        if not count:
            raise RuntimeError("Expected a populated bucket")
        copied = db.execute(f"INSERT INTO {dest} SELECT * FROM {source} WHERE {predicate}", (slot,))
        if copied.rowcount != count or digest(db, dest, predicate, order, slot) != (count, checksum):
            raise RuntimeError("Content mismatch before switching")
        if db.execute("""UPDATE shard_map SET partition_id=%s,epoch=epoch+1
                         WHERE relation_name=%s AND bucket=%s AND epoch=%s AND partition_id=%s""",
                      (destination, name, slot, epoch, current)).rowcount != 1:
            raise RuntimeError("Stale map update")
        if db.execute(f"DELETE FROM {source} WHERE {predicate}", (slot,)).rowcount != count:
            raise RuntimeError("Source count changed")
    return dict(logical=name, bucket=slot, route=destination, prior=current, epoch=epoch+1,
                count=count, digest=checksum, ms=round((time.monotonic()-start)*1000, 3))


def main():
    from pg_migrate import ENVIRONMENTS, from_args
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env", required=True, choices=ENVIRONMENTS)
    parser.add_argument("--relation", required=True, choices=RELATIONS)
    parser.add_argument("--bucket", required=True, type=int)
    parser.add_argument("--to", type=int, choices=range(4))
    parser.add_argument("--expected-epoch", type=int)
    args = parser.parse_args()
    args.service = RELATIONS[args.relation][0]
    target = from_args(args)
    if args.to is None:
        with target.connect() as db:
            part, epoch = routing(db, args.relation, args.bucket)
        print(json.dumps({"route": part, "epoch": epoch}))
    else:
        if args.expected_epoch is None:
            parser.error("--to requires --expected-epoch")
        print(json.dumps(move(target, args.relation, args.bucket, args.to, args.expected_epoch)))


if __name__ == "__main__":
    main()
