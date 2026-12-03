#!/usr/bin/env bash
set -euo pipefail
[[ $(hostname -s | tr '[:upper:]' '[:lower:]') == hvbustrk01-dev ]]
sum=$(tr -d '\r\n' < local.sha256)
printf '%s  local.dump\n' "$sum" | sha256sum -c -
dc=(docker compose -p vm --env-file /opt/bus-tracking/infra/vm/.env -f /opt/bus-tracking/infra/vm/compose.yaml)
pg=$("${dc[@]}" ps -q postgres)
[[ -n "$pg" && $(docker inspect -f '{{.Name}}' "$pg") == /vm-postgres-1 ]]
db=bus_tracking
[[ $(docker exec "$pg" printenv POSTGRES_DB) == "$db" ]]
role=$(docker exec "$pg" printenv POSTGRES_USER)
sql() { docker exec -i "$pg" psql -X -v ON_ERROR_STOP=1 -U "$role" "$@"; }
exec 9>"/tmp/bustracking-copy-${UID}.lock"
flock -n 9 || { echo 'Another copy is running.' >&2; exit 1; }
stage="bus_tracking_load_${BASHPID}"
old="bus_tracking_old_${BASHPID}"
sql -d postgres -c "CREATE DATABASE $stage TEMPLATE template0"
stopped=0
closed=0
switched=0
cleanup() {
    if (( ! switched )); then
        if (( closed )); then sql -d postgres -c "ALTER DATABASE $db ALLOW_CONNECTIONS true" || return; fi
        if (( stopped )); then "${dc[@]}" start backend; fi
        sql -d postgres -c "DROP DATABASE IF EXISTS $stage"
    fi
}
trap cleanup EXIT
docker exec -i "$pg" pg_restore --exit-on-error --no-owner --no-acl -U "$role" -d "$stage" < local.dump
history="SELECT version, checksum, success FROM public.flyway_schema_history ORDER BY installed_rank"
incoming=$(sql -d "$stage" -Atc "$history")
previous=$(sql -d "$db" -Atc "$history")
[[ -n "$incoming" ]]
if [[ -n $("${dc[@]}" ps --status running -q backend) ]]; then
    "${dc[@]}" stop backend
    stopped=1
fi
sql -d postgres -c "ALTER DATABASE $db ALLOW_CONNECTIONS false"
closed=1
sql -d postgres -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname='$db'"
sql -d postgres -1 -c "ALTER DATABASE $db RENAME TO $old" -c "ALTER DATABASE $stage RENAME TO $db"
switched=1
sql -d postgres -c "DROP DATABASE $old"
if [[ "$incoming" != "$previous" ]]; then
    echo 'DEV database replaced. Backend remains stopped: deploy a backend compatible with the imported Flyway history.'
elif (( stopped )); then
    "${dc[@]}" start backend
    echo 'DEV database replaced and backend started.'
else
    echo 'DEV database replaced. Backend was already stopped.'
fi
