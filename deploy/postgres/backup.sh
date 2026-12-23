#!/bin/sh
# Dumps the five Votee databases to /backups/<UTC time>/<context>.dump (pg_restore format).
#   backup.sh         one backup now
#   backup.sh daily   one backup now, then one every 24 hours; a failed one is logged and retried after an hour
set -eu
umask 077   # the dumps hold account data and token signing keys

backup() {
  name=$(date -u +%Y%m%dT%H%M%SZ)
  partial=/backups/.partial-$name
  mkdir "$partial" || return 1
  for context in voting campaign credit identity payment; do
    if ! pg_dump -h "postgres-$context" -d votee -Fc -f "$partial/$context.dump"; then
      rm -rf "$partial"
      echo "backup $name failed at $context" >&2
      return 1
    fi
  done
  mv "$partial" "/backups/$name"   # only complete backups get their final name
  echo "backup $name done"
  # Old backups go only after a new one succeeded.
  find /backups -mindepth 1 -maxdepth 1 -type d -name '[0-9]*T*Z' -mtime "+$((BACKUP_KEEP_DAYS - 1))" -exec rm -rf {} +
}

if [ "${1:-}" != daily ]; then
  backup
  exit
fi
trap 'exit 0' TERM INT
while true; do
  if backup; then pause=86400; else pause=3600; fi
  sleep "$pause" &
  wait $!
done
