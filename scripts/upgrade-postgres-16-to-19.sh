#!/usr/bin/env bash
set -euo pipefail

# Migrate the Docker Compose PostgreSQL volume from 16 (old layout) to 19.
# Env overrides: POSTGRES_DB, POSTGRES_USER, POSTGRES_VOLUME

cd "$(dirname "$0")/.."

DB="${POSTGRES_DB:-oss_digest}"
USER="${POSTGRES_USER:-oss_digest}"
VOLUME="${POSTGRES_VOLUME:-}"
BACKUP="${1:-postgres-16-backup-$(date +%Y%m%d%H%M%S).dump}"
COMPOSE_FILE="${COMPOSE_FILE:-docker-compose.yml}"

die() { echo "error: $*" >&2; exit 1; }

if [ -e "$BACKUP" ]; then
  die "backup file already exists: $BACKUP"
fi

if [ -z "$VOLUME" ]; then
  VOLUME="$(docker inspect oss-digest-postgres --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Name}}{{end}}{{end}}' 2>/dev/null || true)"
fi
if [ -z "$VOLUME" ] && docker volume inspect repowatch_postgres_data >/dev/null 2>&1; then
  VOLUME="repowatch_postgres_data"
fi
[ -n "$VOLUME" ] || die "could not find the PostgreSQL volume; set POSTGRES_VOLUME"
docker volume inspect "$VOLUME" >/dev/null 2>&1 || die "volume '$VOLUME' not found"

echo "Using volume: $VOLUME"
echo "Writing backup: $BACKUP"

cleanup() { docker rm -f repowatch-pg16-upgrade >/dev/null 2>&1 || true; }
trap cleanup EXIT

# Stop the stack so the volume is not mounted while PostgreSQL 16 dumps it.
docker compose -f "$COMPOSE_FILE" down

docker run --rm -d --name repowatch-pg16-upgrade \
  -v "$VOLUME:/var/lib/postgresql/data" \
  postgres:16-alpine >/dev/null

for _ in $(seq 1 30); do
  docker exec repowatch-pg16-upgrade pg_isready -U "$USER" -d "$DB" >/dev/null 2>&1 && break
  sleep 1
done
docker exec repowatch-pg16-upgrade pg_isready -U "$USER" -d "$DB" >/dev/null 2>&1 \
  || die "PostgreSQL 16 did not become ready"
docker exec repowatch-pg16-upgrade pg_dump -U "$USER" -d "$DB" -Fc > "$BACKUP"
cleanup
[ -s "$BACKUP" ] || die "backup is empty: $BACKUP"

docker run --rm -i postgres:16-alpine pg_restore -l < "$BACKUP" >/dev/null \
  || die "backup validation failed: $BACKUP"

# Keep a raw copy of the old volume as a fallback, then create the PostgreSQL 19 layout.
BACKUP_VOLUME="${VOLUME}_pg16_backup"
docker volume create "$BACKUP_VOLUME" >/dev/null
docker run --rm -v "$VOLUME:/from:ro" -v "$BACKUP_VOLUME:/to" postgres:16-alpine \
  sh -c 'cp -a /from/. /to/'

docker volume rm "$VOLUME" >/dev/null
docker compose -f "$COMPOSE_FILE" up -d postgres \
  || die "PostgreSQL 19 failed to start; old volume copy kept at $BACKUP_VOLUME"

for _ in $(seq 1 30); do
  [ "$(docker inspect --format '{{.State.Health.Status}}' oss-digest-postgres 2>/dev/null || true)" = "healthy" ] && break
  sleep 1
done
[ "$(docker inspect --format '{{.State.Health.Status}}' oss-digest-postgres 2>/dev/null || true)" = "healthy" ] \
  || die "PostgreSQL 19 did not become healthy; old volume copy kept at $BACKUP_VOLUME"

docker exec -i oss-digest-postgres pg_restore -U "$USER" -d "$DB" --no-owner < "$BACKUP"
TABLES="$(docker exec oss-digest-postgres psql -U "$USER" -d "$DB" -tAc "select count(*) from information_schema.tables where table_schema='public'")"
[ "${TABLES:-0}" -gt 0 ] || die "restore produced no tables; old volume copy kept at $BACKUP_VOLUME"

echo "Upgrade complete: restored $TABLES tables into PostgreSQL 19."
echo "Backup file: $BACKUP"
echo "Old volume copy: $BACKUP_VOLUME (remove after verifying)"
echo "Start the rest of the stack with: docker compose up -d --build"
