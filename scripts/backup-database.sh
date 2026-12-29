#!/usr/bin/env bash
# Backs up the Prism Dashboard PostgreSQL database and VERIFIES the backup can be read back.
#
# Read-only against the database: it never drops, truncates or restores into the source.
# The backup contains PHI. Write it to an encrypted volume with restricted permissions.
# Credentials come from PGPASSWORD or ~/.pgpass, never from arguments.
#
# Usage: PGPASSWORD=... ./scripts/backup-database.sh /mnt/encrypted/prism-backups
set -euo pipefail

OUTPUT_DIR="${1:?usage: $0 <existing output directory>}"
DB="${PRISM_DB_NAME:-prism_dash}"
HOST="${PRISM_DB_HOST:-localhost}"
PORT="${PRISM_DB_PORT:-5432}"
USER_NAME="${PRISM_DB_USERNAME:-bms}"

[ -d "$OUTPUT_DIR" ] || { echo "Output directory does not exist: $OUTPUT_DIR" >&2; exit 1; }
command -v pg_dump >/dev/null && command -v pg_restore >/dev/null || { echo "pg_dump/pg_restore not on PATH" >&2; exit 1; }

umask 077
STAMP="$(date +%Y%m%d-%H%M%S)"
FILE="$OUTPUT_DIR/$DB-$STAMP.dump"

echo "Backing up '$DB' on $HOST:$PORT to $FILE"
pg_dump --host="$HOST" --port="$PORT" --username="$USER_NAME" --format=custom --no-password --file="$FILE" "$DB"

TOC="$(pg_restore --list "$FILE")" || { echo "Backup is unreadable" >&2; exit 1; }
for table in case_record audit_event patient_file; do
  echo "$TOC" | grep -q "TABLE DATA public $table " || { echo "Backup is missing data for table '$table'" >&2; exit 1; }
done

SIZE="$(wc -c < "$FILE")"
[ "$SIZE" -ge 1024 ] || { echo "Backup is suspiciously small ($SIZE bytes)" >&2; exit 1; }

( cd "$OUTPUT_DIR" && sha256sum "$(basename "$FILE")" > "$(basename "$FILE").sha256" )
echo "OK: $SIZE bytes, $(cut -d' ' -f1 "$FILE.sha256")"
echo
echo "Prove recovery by restoring into a DISPOSABLE database (never the source):"
echo "  createdb prism_restore_test && pg_restore --no-owner --dbname=prism_restore_test '$FILE'"
echo "  psql -d prism_restore_test -c 'select count(*) from case_record'; dropdb prism_restore_test"
