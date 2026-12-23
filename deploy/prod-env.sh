#!/bin/sh
# Creates deploy/prod.env from the example, with a random value for every <generated>. Never overwrites it.
set -eu
umask 077
cd "$(dirname "$0")"
if [ -e prod.env ]; then
  echo "deploy/prod.env exists already; nothing changed" >&2
  exit 1
fi
while IFS= read -r line; do
  case $line in
    *"=<generated>") printf '%s=%s\n' "${line%%=*}" "$(openssl rand -hex 32)" ;;
    *) printf '%s\n' "$line" ;;
  esac
done < prod.env.example > prod.env
echo "created deploy/prod.env; fill in its empty values"
