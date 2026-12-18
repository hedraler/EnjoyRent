#!/bin/sh
set -eu
umask 077
case "$REDIS_PASSWORD" in ''|*[!A-Za-z0-9_-]*) echo "Use a URL-safe Redis password" >&2; exit 2;; esac
case "$REDIS_BIND_HOST" in ''|*[!0-9.]*) echo "Use the node's numeric IPv4 address" >&2; exit 2;; esac
case "$REDIS_MAXMEMORY" in ''|*[!0-9mMgGbB]*) exit 2;; esac
case "$REDIS_SENTINEL_MASTER" in ''|*[!A-Za-z0-9_.-]*) echo "Invalid master name" >&2; exit 2;; esac
REDIS_ANNOUNCE_HOST=${REDIS_ANNOUNCE_HOST:-$REDIS_BIND_HOST}
case "$REDIS_ANNOUNCE_HOST" in ''|*[!0-9.]*) exit 2;; esac
cd /data
# Each node retains its own writable configuration. Sentinel rewrites roles and epochs there.
if [ ! -f node.conf ]; then
  {
    printf 'port %s\nbind %s\nprotected-mode yes\nrequirepass %s\n' "$2" "$REDIS_BIND_HOST" "$REDIS_PASSWORD"
    if [ "$1" = "sentinel" ]; then
      printf 'sentinel monitor %s %s 17379 2\n' "$REDIS_SENTINEL_MASTER" "$REDIS_ANNOUNCE_HOST"
      printf 'sentinel auth-pass %s %s\n' "$REDIS_SENTINEL_MASTER" "$REDIS_PASSWORD"
      printf 'sentinel announce-ip %s\nsentinel announce-port %s\n' "$REDIS_ANNOUNCE_HOST" "$2"
      printf 'sentinel down-after-milliseconds %s 3000\nsentinel failover-timeout %s 30000\nsentinel parallel-syncs %s 1\n' \
        "$REDIS_SENTINEL_MASTER" "$REDIS_SENTINEL_MASTER" "$REDIS_SENTINEL_MASTER"
    else
      printf 'masterauth %s\nreplica-announce-ip %s\nreplica-announce-port %s\n' "$REDIS_PASSWORD" "$REDIS_ANNOUNCE_HOST" "$2"
      printf 'appendonly yes\nmaxmemory %s\nmaxmemory-policy noeviction\n' "$REDIS_MAXMEMORY"
      if [ "$2" != 17379 ]; then printf 'replicaof %s 17379\n' "$REDIS_ANNOUNCE_HOST"; fi
    fi
  } > node.conf.tmp
  mv node.conf.tmp node.conf
fi
if [ "$1" = "sentinel" ]; then exec redis-server /data/node.conf --sentinel; fi
# Local Redisson waits for durable writes on the primary and replicas. Keep
# Sentinel-managed roles in node.conf and override only the fsync policy.
if [ "${REDIS_AOF_FSYNC:-}" = always ]; then
  exec redis-server /data/node.conf --appendfsync always
fi
exec redis-server /data/node.conf
