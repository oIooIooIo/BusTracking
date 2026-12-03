#!/usr/bin/env bash
# Run on the DEV host only, after review of the exact command and image overrides.
set -Eeuo pipefail
umask 077
mode=${1:-plan}
release=${2:-}
root=/opt/bus-tracking
env_file=$root/infra/vm/.env
compose=$root/infra/vm/compose.yaml
dc=(docker compose --project-name vm --env-file "$env_file" -f "$compose")
die() { echo "$*" >&2; exit 1; }
[[ -f "$env_file" && -f "$compose" ]] || die 'Missing existing DEV configuration.'
command -v python3 >/dev/null
command -v flock >/dev/null
[[ -d "$release" ]] || die 'Usage: bash dev-maintenance.sh plan|deploy|rollback /absolute/release-directory'
release=$(cd "$release" && pwd)
[[ "$release" != / && "$release" != "$root" ]] || die 'Use a dedicated release directory.'
exec 9>"$release/maintenance.lock"
flock -n 9 || die 'Another operation is using this release.'
state=$release/recovery
db() { docker exec vm-postgres-1 sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"' sh "$@"; }
echo "DEV $mode; environment: $env_file; Compose: $compose"
echo 'Application downtime required. PostgreSQL/Redis containers will not be recreated.'
case "$mode" in
plan|deploy)
  [[ -f "$release/manifest.json" && -f "$release/images.tar" ]] || die 'Missing release files.'
  mapfile -t metadata < <(python3 - "$release" <<'PY'
import hashlib,json,pathlib,re,sys
p=pathlib.Path(sys.argv[1]); m=json.loads((p/'manifest.json').read_text(encoding='utf-8-sig'))
assert m['environment']=='dev'
with (p/'images.tar').open('rb') as f:
    h=hashlib.file_digest(f,'sha256').hexdigest()
assert h.lower()==m['sha256'].lower(), 'Archive checksum mismatch'
assert len(m['imageIds'])==2
for value in m['imageIds']:
    assert re.fullmatch(r'sha256:[0-9a-f]{64}',value)
    print(value)
PY
  )
  [[ ${#metadata[@]} == 2 ]] || die 'Release verification failed.'
  echo "Proposed process-only BACKEND_IMAGE=${metadata[0]}"
  echo "Proposed process-only ADMIN_WEB_IMAGE=${metadata[1]}"
  echo 'The .env file is unchanged. These two image overrides require owner approval.'
  [[ "$mode" == deploy ]] || exit 0
  [[ ${APPROVE_DEV_MAINTENANCE:-} == YES ]] || die 'Set APPROVE_DEV_MAINTENANCE=YES after command approval.'
  [[ ! -e "$state" ]] || die 'Recovery state already exists; do not repeat deployment.'
  [[ $(db -Atc 'SELECT max(version::integer) FROM flyway_schema_history WHERE success') == 9 ]] || die 'Expected schema V9; inspect before continuing.'
  for service in backend admin-web postgres redis; do
    [[ $("${dc[@]}" ps -q "$service") == "$(docker inspect -f '{{.Id}}' "vm-$service-1")" ]] || die "Unexpected Compose mapping: $service"
  done
  mkdir "$state"
  docker inspect -f '{{.Image}}' vm-backend-1 > "$state/backend.id"
  docker inspect -f '{{.Image}}' vm-admin-web-1 > "$state/admin-web.id"
  # Preserve exact old image bytes, not only mutable tags.
  docker image save -o "$state/old-images.tar" "$(cat "$state/backend.id")" "$(cat "$state/admin-web.id")"
  cp "$env_file" "$state/runtime.env"
  cp "$compose" "$state/compose.yaml"
  sha256sum "$env_file" "$compose" > "$state/config.sha256"
  docker load -i "$release/images.tar"
  for id in "${metadata[@]}"; do
    [[ $(docker image inspect -f '{{.Os}}/{{.Architecture}}' "$id") == linux/amd64 ]] || die 'Expected linux/amd64 images.'
  done
  export BACKEND_IMAGE=${metadata[0]} ADMIN_WEB_IMAGE=${metadata[1]}
  "${dc[@]}" config --images | grep -Fx "$BACKEND_IMAGE" >/dev/null || die 'Compose does not honor backend override.'
  "${dc[@]}" config --images | grep -Fx "$ADMIN_WEB_IMAGE" >/dev/null || die 'Compose does not honor web override.'
  trap 'echo "Operation failed. Keep applications stopped; inspect recovery directory. No automatic database restore was attempted." >&2' ERR
  "${dc[@]}" stop admin-web backend
  docker exec vm-postgres-1 sh -c 'exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "$state/database.dump.partial"
  [[ -s "$state/database.dump.partial" ]] || die 'Empty database backup.'
  docker exec -i vm-postgres-1 pg_restore --list < "$state/database.dump.partial" > "$state/database.toc"
  mv "$state/database.dump.partial" "$state/database.dump"
  (cd "$state" && sha256sum database.dump old-images.tar > backup.sha256)
  touch "$state/backup-complete"
  # Validate a full restore into a disposable database before changing the live schema.
  echo 'Backup captured. Deployment paused before migrations.'
  echo 'Have the backup restore-tested and approve the start command in the runbook.'
  ;;
rollback)
  die 'Database rollback is intentionally not automatic. Follow the reviewed recovery procedure in the runbook.'
  ;;
*) die 'Expected plan, deploy or rollback.' ;;
esac
