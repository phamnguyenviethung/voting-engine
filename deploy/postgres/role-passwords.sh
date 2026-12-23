#!/bin/sh
# Runs once, when a production volume is created, after 01-init.sql: sets the password of every role named by a
# ROLE_PASSWORD_<role> variable, so the development passwords of 01-init.sql are never usable.
set -eu
for variable in $(env | sed -n 's/^\(ROLE_PASSWORD_[a-z_]*\)=.*/\1/p'); do
  role=${variable#ROLE_PASSWORD_}
  password=$(printenv "$variable")
  psql -v ON_ERROR_STOP=1 -q -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v role="$role" -v password="$password" <<'SQL'
ALTER ROLE :"role" PASSWORD :'password';
SQL
done
