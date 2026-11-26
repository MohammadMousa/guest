#!/usr/bin/env bash
# REPLACES the whole database with a backup. Everything recorded after the backup is lost.
# Usage: scripts/restore.sh backups/guest-YYYYMMDD-HHMMSS.sql.gz
set -euo pipefail
file="$(realpath "${1:?usage: scripts/restore.sh <backup.sql.gz>}")"
cd "$(dirname "$0")/.."
gzip -dc "$file" | tail -n 1 | grep -q '^-- Dump completed' || { echo "Not a complete backup: $file" >&2; exit 1; }

echo "This REPLACES the database with: $file"
echo "A backup of the current database is made first."
read -r -p 'Type "restore" to continue: ' answer
[ "$answer" = "restore" ] || { echo "Nothing changed."; exit 1; }

scripts/backup.sh
docker compose stop api
sql() { docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot "$@"' sh "$@"; }
sql -e 'DROP DATABASE guest; CREATE DATABASE guest CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;'
gzip -dc "$file" | sql guest
docker compose start api
echo "Restored. Sign in and check recent records."
