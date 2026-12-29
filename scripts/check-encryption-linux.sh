#!/usr/bin/env bash
# READ-ONLY report of whether the filesystems holding Prism data sit on dm-crypt/LUKS (or an encrypted cloud volume
# you have separately verified). Changes nothing, prints no keys.
#
# "Encrypted at rest" may only be claimed if every path below reports ENCRYPTED, or if the cloud provider's
# volume encryption has been confirmed in the provider console/API for the attached volumes.
#
# Usage: ./scripts/check-encryption-linux.sh /var/lib/postgresql /srv/prism-data /srv/prism-backups
set -uo pipefail

[ "$#" -ge 1 ] || { echo "usage: $0 <path> [path...]" >&2; exit 2; }
command -v lsblk >/dev/null || { echo "lsblk not available" >&2; exit 2; }
command -v findmnt >/dev/null || { echo "findmnt not available" >&2; exit 2; }

status=0

for path in "$@"; do
  if [ ! -e "$path" ]; then
    printf '%-40s NOT FOUND\n' "$path"
    status=1
    continue
  fi

  source_dev="$(findmnt -no SOURCE --target "$path" 2>/dev/null || true)"
  if [ -z "$source_dev" ]; then
    printf '%-40s UNKNOWN (could not resolve backing device)\n' "$path"
    status=1
    continue
  fi

  # Walk the device stack (partition -> crypt -> lvm ...) looking for a "crypt" layer.
  types="$(lsblk -no TYPE -s "$source_dev" 2>/dev/null | tr '\n' ' ')"
  if echo "$types" | grep -qw crypt; then
    printf '%-40s ENCRYPTED   (%s; layers: %s)\n' "$path" "$source_dev" "$types"
  else
    printf '%-40s NOT ENCRYPTED  (%s; layers: %s)\n' "$path" "$source_dev" "${types:-unknown}"
    status=1
  fi
done

if [ "$status" -ne 0 ]; then
  echo
  echo "NOT every path is on a verified encrypted device. Do not describe this deployment as encrypted at rest."
fi

exit "$status"
