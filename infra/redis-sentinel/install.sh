#!/usr/bin/env bash
# 同机部署的后端通过回环地址连接六个 Redis 进程。多主机部署直接提供外部哨兵地址。
set -Eeuo pipefail
umask 077
[[ $EUID == 0 ]] || { echo 'Run as root on the backend host.' >&2; exit 1; }
[[ $# == 0 || ( $# == 1 && $1 == --renew ) ]] || { echo 'Usage: install.sh [--renew]' >&2; exit 2; }
src=$(cd -- "$(dirname -- "$0")/.." && pwd)
cfg=/etc/enjoy-rent
base=/srv/enjoy-rent/redis-sentinel
project=enjoy-rent-ecs-redis
nodes=127.0.0.1:27379,127.0.0.1:27380,127.0.0.1:27381
permit=$cfg/cache-primary.properties
getent group enjoy-rent >/dev/null || groupadd --system enjoy-rent
install -d -o root -g enjoy-rent -m 0750 "$cfg"
install -d -m 0750 "$base" "$base/redis-sentinel"
install -m 0644 "$src/compose.redis-sentinel.yml" "$base/compose.yml"
install -m 0644 "$src/redis-sentinel/launch.sh" "$base/redis-sentinel/launch.sh"
unset DOCKER_CONTEXT REDIS_SENTINEL_PASSWORD REDIS_PASSWORD REDIS_BIND_HOST REDIS_SENTINEL_MASTER
export DOCKER_HOST=unix:///var/run/docker.sock
docker info >/dev/null
first=false
if [[ ! -f $cfg/redis.env ]]; then
  if [[ -e $permit ]] || docker volume inspect "$project"_data-a >/dev/null 2>&1; then
    echo "Restore $cfg/redis.env from backup before using existing Redis volumes." >&2
    exit 1
  fi
  first=true
  ( set -C
    printf 'REDIS_PASSWORD=%s\nREDIS_BIND_HOST=127.0.0.1\nREDIS_SENTINEL_MASTER=enjoy-cache\nREDIS_SENTINEL_NODES=%s\nCACHE_MASTER_PERMIT_FILE=%s\n' \
      "$(openssl rand -hex 32)" "$nodes" "$permit" > "$cfg/redis.env"
  )
fi
chmod 0600 "$cfg/redis.env"
export REDIS_PASSWORD
REDIS_PASSWORD=$(sed -n 's/^REDIS_PASSWORD=//p' "$cfg/redis.env")
[[ -n $REDIS_PASSWORD ]] || { echo 'Missing REDIS_PASSWORD' >&2; exit 1; }
dc=(docker compose -p "$project" --env-file "$cfg/redis.env" -f "$base/compose.yml")
"${dc[@]}" config --quiet
"${dc[@]}" up -d --pull missing

# 先确认多数票和主节点身份，已有许可仅在显式恢复时轮换，避免每次部署都使登录失效。
candidate=$(mktemp "$cfg/.redis-permit.XXXXXXXX")
trap 'rm -f -- "$candidate"' EXIT
python3 "$src/scripts/Test-SentinelTopology.py" grant-deployment --endpoints "$nodes" --manifest "$candidate" >/dev/null
if [[ $first == false && $# == 0 ]]; then
  if [[ -r $permit ]] && cmp -s <(grep -E '^(runId|configEpoch)=' "$permit") <(grep -E '^(runId|configEpoch)=' "$candidate"); then
    echo 'Existing Redis grant retained.'
    exit 0
  fi
  echo 'Missing or stale grant. Verify the topology and rerun with --renew to authorize a new session namespace.' >&2
  exit 1
fi
chgrp enjoy-rent "$candidate"
chmod 0640 "$candidate"
mv -fT -- "$candidate" "$permit"
echo 'Redis Sentinel ready. New grant installed.'
