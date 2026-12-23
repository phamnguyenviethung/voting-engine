#!/bin/sh
# Replaces the content of the five Votee databases with one backup: restore.sh <UTC time>, a directory of /backups.
# Every service must be stopped first; `make prod-restore` does that.
set -eu
directory=/backups/${1:?which backup? See the directories in /backups}
for context in voting campaign credit identity payment; do
  test -s "$directory/$context.dump" || { echo "missing $directory/$context.dump" >&2; exit 1; }
done
umask 077
for context in voting campaign credit identity payment; do
  # Dropping the schemas first also removes what a later migration added, so the migration history fits the tables.
  schemas=$context
  if [ "$context" = voting ]; then schemas="voting, ranking, integrity"; fi
  pg_restore -f /tmp/restore.sql "$directory/$context.dump"
  psql -h "postgres-$context" -d votee -q -v ON_ERROR_STOP=1 --single-transaction \
    -c "DROP SCHEMA $schemas CASCADE" -f /tmp/restore.sql >/dev/null
  rm /tmp/restore.sql
  echo "restored $context"
done
