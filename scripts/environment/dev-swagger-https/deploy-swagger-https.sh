#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
die() { echo "$*" >&2; exit 1; }
[[ $(hostname -s | tr '[:upper:]' '[:lower:]') == hvbustrk01-dev ]] || die 'Unexpected DEV hostname.'
exec 9>"/tmp/bustracking-dev-registrations-${UID}.lock"
flock -n 9 || die 'Another DEV registration deployment is running.'

root=/opt/bus-tracking/infra/vm
env_file=$root/.env
compose_file=$root/compose.yaml
dc=(docker compose -p vm --env-file "$env_file" -f "$compose_file")
unset BACKEND_IMAGE ADMIN_WEB_IMAGE
data=$(python3 - <<'PY'
import hashlib
import json
import re

with open("manifest.json", encoding="utf-8-sig") as stream:
    release = json.load(stream)
assert release["environment"] == "dev"
assert re.fullmatch(r"bus-tracking-backend:dev-swagger-https-\d{8}-\d{6}", release["backendImage"])
with open("images.tar", "rb") as stream:
    digest = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        digest.update(block)
assert digest.hexdigest() == release["sha256"].lower(), "Backend archive checksum mismatch"
print(release["backendImage"])
for key in ("baseImageIds", "imageIds"):
    assert len(release[key]) == 2
    for image_id in release[key]:
        assert re.fullmatch(r"sha256:[0-9a-f]{64}", image_id)
        print(image_id)
PY
)
mapfile -t release <<<"$data"
[[ ${#release[@]} == 5 ]] || die 'Unexpected release metadata.'
backend=$( "${dc[@]}" ps -q backend )
web=$( "${dc[@]}" ps -q admin-web )
[[ -n "$backend" && -n "$web" ]] || die 'Expected running DEV Backend and Admin Web.'
old_backend=$(docker inspect -f '{{.Image}}' "$backend")
backend_tag=$("${dc[@]}" config --format json | python3 -c '
import json, sys
print(json.load(sys.stdin)["services"]["backend"]["image"])
')
[[ -n "$backend_tag" && "$backend_tag" != *@* && "$backend_tag" != sha256:* ]] || die 'Expected a mutable DEV Backend image tag.'

host=taxiportal-dev.fushan.fihnbb.com
curl_args=(--silent --fail --max-time 5 --noproxy '*' --resolve "$host:443:127.0.0.1" --insecure)
swagger_ready() {
    curl "${curl_args[@]}" "https://$host/v3/api-docs" >openapi.json &&
    curl "${curl_args[@]}" "https://$host/swagger-ui/index.html" >swagger.html &&
    grep -Fq 'swagger-ui-bundle.js' swagger.html &&
    python3 - <<'PY'
import json

with open("openapi.json") as stream:
    spec = json.load(stream)
assert [server["url"] for server in spec["servers"]] == ["/"]
assert "get" in spec["paths"]["/api/v1/registrations/options"]
PY
}
if [[ "$old_backend" == "${release[3]}" || "$old_backend" == "${release[4]}" ]]; then
    swagger_ready || die 'Patched backend is running, but Swagger did not pass verification.'
    echo "DEV Swagger HTTPS verified: https://$host/swagger-ui/index.html"
    exit 0
fi
[[ "$old_backend" == "${release[1]}" || "$old_backend" == "${release[2]}" ]] ||
    die "DEV Backend image $old_backend does not match the base registration release."
printf 'DEV Backend %s -> %s\n' "$old_backend" "${release[3]}"
echo 'Uses the current DEV .env and compose.yaml. PostgreSQL and Redis continue running.'
echo 'Docker will briefly recreate Backend and reload the current Admin Web Nginx.'
echo 'Commands: docker load -i images.tar, docker tag, docker compose -p vm up -d --no-deps --force-recreate --pull never backend, docker exec <admin-web> nginx -s reload.'
read -r -p 'Type DEPLOY to switch the DEV Backend: ' approval
[[ "$approval" == DEPLOY ]] || die 'DEV update cancelled.'
docker load -i images.tar
loaded=$(docker image inspect -f '{{.Id}}' "${release[0]}")
[[ "$loaded" == "${release[3]}" || "$loaded" == "${release[4]}" ]] || die "Unexpected loaded image ID: $loaded"
docker tag "$old_backend" "bus-tracking-backend:rollback-${old_backend:7:12}"
rollback() {
    status=$?
    trap - EXIT
    if (( status )); then
        echo 'DEV update failed. Restoring the prior Backend image.' >&2
        docker tag "$old_backend" "$backend_tag" &&
        "${dc[@]}" up -d --no-deps --force-recreate --pull never backend &&
        docker exec "$web" nginx -s reload ||
            echo 'Automatic recovery failed; the rollback image tag is available.' >&2
    fi
    exit "$status"
}
trap rollback EXIT

docker tag "$loaded" "$backend_tag"
"${dc[@]}" up -d --no-deps --force-recreate --pull never backend
backend=$("${dc[@]}" ps -q backend)
[[ -n "$backend" && $(docker inspect -f '{{.Image}}' "$backend") == "$loaded" ]] ||
    die 'Running DEV Backend does not match the loaded patch.'
docker exec "$web" nginx -s reload
for attempt in {1..25}; do
    if swagger_ready; then
        trap - EXIT
        echo "DEV Swagger HTTPS verified: https://$host/swagger-ui/index.html"
        exit 0
    fi
    sleep 2
done
die 'DEV Swagger did not serve the same-origin API URL.'
