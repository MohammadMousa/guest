#!/usr/bin/env bash
# Saves the whole database to backups/guest-<time>.sql.gz, readable only by you.
# The file holds guests' personal data and password hashes: store and delete it with care.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
mkdir -p backups
file="backups/guest-$(date +%Y%m%d-%H%M%S).sql.gz"
# Written under a temporary name, so a failed dump never looks like a backup.
trap 'rm -f "$file.partial"' EXIT
docker compose exec -T mysql sh -c \
  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --single-transaction --routines --no-tablespaces guest' \
  | gzip > "$file.partial"
gzip -dc "$file.partial" | tail -n 1 | grep -q '^-- Dump completed' || { echo "The dump is incomplete." >&2; exit 1; }
mv "$file.partial" "$file"
echo "Saved $file"
