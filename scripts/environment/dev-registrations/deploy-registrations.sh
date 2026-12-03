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
unset BACKEND_IMAGE ADMIN_WEB_IMAGE APP_ADMIN_USERNAME APP_ADMIN_PASSWORD
[[ -f "$env_file" && -f "$compose_file" ]] || die 'Missing DEV runtime configuration.'
metadata=$(python3 - <<'PY'
import hashlib
import json
import re

with open("manifest.json", encoding="utf-8-sig") as stream:
    manifest = json.load(stream)
assert manifest["environment"] == "dev"
checksum = hashlib.sha256()
with open("images.tar", "rb") as stream:
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        checksum.update(block)
assert checksum.hexdigest() == manifest["sha256"].lower(), "Image archive checksum mismatch"
for field, component in (("backendImage", "backend"), ("adminWebImage", "admin-web")):
    tag = manifest[field]
    assert re.fullmatch(r"bus-tracking-" + component + r":dev-registrations-\d{8}-\d{6}", tag), tag
    print(tag)
for image_id in manifest["imageIds"]:
    assert re.fullmatch(r"sha256:[0-9a-f]{64}", image_id)
    print(image_id)
PY
)
mapfile -t release <<<"$metadata"
[[ ${#release[@]} == 4 ]] || die 'Expected two DEV release images.'
configs=$("${dc[@]}" config --format json | python3 -c '
import json, sys
services = json.load(sys.stdin)["services"]
for name in ("backend", "admin-web"):
    print(services[name]["image"])
env = services["backend"]["environment"]
keys = ("APP_ADMIN_USERNAME", "APP_ADMIN_PASSWORD")
print("wired" if all(key in env for key in keys) else "needs-compose")
')
mapfile -t config <<<"$configs"
[[ ${#config[@]} == 3 ]] || die 'Could not read DEV service settings.'
backend_tag=${config[0]}
web_tag=${config[1]}
for tag in "$backend_tag" "$web_tag"; do
    [[ -n "$tag" && "$tag" != *@* && "$tag" != sha256:* ]] || die 'DEV pins an image by digest; roll out using the approved image references.'
done

backend=$("${dc[@]}" ps -q backend)
web=$("${dc[@]}" ps -q admin-web)
postgres=$("${dc[@]}" ps -q postgres)
[[ -n "$backend" && -n "$web" && -n "$postgres" ]] || die 'Expected running DEV Backend, Admin Web and PostgreSQL.'
old_backend=$(docker inspect -f '{{.Image}}' "$backend")
old_web=$(docker inspect -f '{{.Image}}' "$web")
schema=$(docker exec "$postgres" sh -c '
    exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Atc "
        select case when bool_and(success) and max(version::integer)=19
             and count(distinct version)=19 then '\''V19'\'' else '\''unexpected'\'' end
        from flyway_schema_history where version is not null;"
')
[[ "$schema" == V19 ]] || die "Expected migration history V1-V19; got $schema. No application switch performed."

account=$(python3 - "$env_file" <<'PY'
import re
import sys
from pathlib import Path

data = Path(sys.argv[1]).read_text()
keys = ("APP_ADMIN_USERNAME", "APP_ADMIN_PASSWORD")
values = [re.findall(r"^(?:export\s+)?" + key + r"=(.*)$", data, re.M) for key in keys]
assert all(len(matches) <= 1 for matches in values), "Duplicate DEV App account entry"
present = [bool(matches and matches[0].strip().strip("\"'")) for matches in values]
assert present[0] == present[1], "Set both DEV App account values before deploying"
print("existing" if all(present) else "create")
PY
)

printf '\nBackend %s -> %s\nAdmin Web %s -> %s\n' "$old_backend" "${release[2]}" "$old_web" "${release[3]}"
if [[ "${config[2]}" == needs-compose ]]; then
    echo 'compose.yaml: add APP_ADMIN_USERNAME and APP_ADMIN_PASSWORD to backend.environment with empty defaults.'
fi
if [[ "$account" == create ]]; then
    echo '.env: set the empty or missing APP_ADMIN_USERNAME to app-admin-dev and generate one fixed APP_ADMIN_PASSWORD.'
else
    echo '.env: retain the existing APP_ADMIN credentials.'
fi
printf 'Commands: docker load -i images.tar; docker compose -p vm --env-file %s -f %s up -d --no-deps --force-recreate --pull never backend admin-web\n' "$env_file" "$compose_file"
read -r -p 'Type DEPLOY to approve this DEV update and its brief interruption: ' approval
[[ "$approval" == DEPLOY ]] || die 'DEV update cancelled.'
docker load -i images.tar
for tag in "${release[0]}" "${release[1]}"; do
    [[ $(docker image inspect -f '{{.Os}}/{{.Architecture}}' "$tag") == linux/amd64 ]] || die 'Expected linux/amd64 image.'
done
docker tag "$old_backend" "bus-tracking-backend:rollback-${old_backend:7:12}"
docker tag "$old_web" "bus-tracking-admin-web:rollback-${old_web:7:12}"
cp -p -- "$env_file" prior.env
cp -p -- "$compose_file" prior.compose.yaml
switch_attempted=0
rollback() {
    status=$?
    trap - EXIT
    set +e
    if (( status )); then
        echo 'DEV update failed. Restoring previous application images and configuration.' >&2
        if ! (cp -p -- prior.env "$env_file" &&
            cp -p -- prior.compose.yaml "$compose_file" &&
            docker tag "$old_backend" "$backend_tag" &&
            docker tag "$old_web" "$web_tag" &&
            { (( ! switch_attempted )) ||
                "${dc[@]}" up -d --no-deps --force-recreate --pull never backend admin-web; }); then
            echo 'Automatic recovery failed; the original configuration and rollback tags were retained.' >&2
            exit "$status"
        fi
    fi
    rm -f -- prior.env prior.compose.yaml
    exit "$status"
}
trap rollback EXIT

python3 - "$env_file" "$compose_file" "$account" "${config[2]}" <<'PY'
import re
import secrets
import sys
from pathlib import Path

env_file, compose_file = map(Path, sys.argv[1:3])
if sys.argv[3] == "create":
    data = env_file.read_text()
    assignments = {
        "APP_ADMIN_USERNAME": "app-admin-dev",
        "APP_ADMIN_PASSWORD": secrets.token_hex(24),
    }
    for key, value in assignments.items():
        data, count = re.subn(r"^(?:export\s+)?" + key + r"=.*$", f"{key}={value}", data, flags=re.M)
        if count == 0:
            data = data.rstrip("\n") + f"\n{key}={value}\n"
    env_file.write_text(data)
if sys.argv[4] == "needs-compose":
    data = compose_file.read_text()
    anchor = "      ADMIN_PASSWORD: ${ADMIN_PASSWORD}\n"
    assert data.count(anchor) == 1 and "APP_ADMIN_" not in data, "Unexpected Compose settings; restore and review"
    additions = (
        "      APP_ADMIN_USERNAME: ${APP_ADMIN_USERNAME:-}\n"
        "      APP_ADMIN_PASSWORD: ${APP_ADMIN_PASSWORD:-}\n"
    )
    compose_file.write_text(data.replace(anchor, anchor + additions, 1))
PY

"${dc[@]}" config --quiet
docker tag "${release[0]}" "$backend_tag"
docker tag "${release[1]}" "$web_tag"
switch_attempted=1
"${dc[@]}" up -d --no-deps --force-recreate --pull never backend admin-web
backend=$("${dc[@]}" ps -q backend)
web=$("${dc[@]}" ps -q admin-web)
for pair in "0:$backend" "1:$web"; do
    index=${pair%%:*}
    container=${pair#*:}
    [[ $(docker inspect -f '{{.Image}}' "$container") == $(docker image inspect -f '{{.Id}}' "${release[$index]}") ]] ||
        die 'The running image differs from the loaded release.'
done
host=taxiportal-dev.fushan.fihnbb.com
curl_args=(--silent --show-error --fail --max-time 5 --noproxy '*' --resolve "$host:443:127.0.0.1" --insecure)
for retry in {1..30}; do
    if curl "${curl_args[@]}" "https://$host/v3/api-docs" > openapi.json &&
        curl "${curl_args[@]}" "https://$host/swagger-ui/index.html" > swagger.html &&
        grep -Fq 'swagger-ui-bundle.js' swagger.html &&
        python3 - <<'PY'
import json
with open("openapi.json") as stream:
    spec = json.load(stream)
assert [server["url"] for server in spec["servers"]] == ["/"], "Swagger must use the HTTPS origin"
paths = spec["paths"]
assert "get" in paths["/api/v1/registrations/options"]
assert "put" in paths["/api/integration/v1/registrations/{date}"]
PY
    then
        break
    fi
    [[ "$retry" != 30 ]] || die 'Swagger and the new API did not become available.'
    sleep 2
done
python3 - "$backend" <<'PY'
import base64
import json
import subprocess
import sys
import urllib.error
import urllib.request

cfg = subprocess.check_output(["docker", "inspect", "--format", "{{json .Config.Env}}", sys.argv[1]])
env = dict(value.split("=", 1) for value in json.loads(cfg))
port = int(env["SERVER_PORT"])
url = f"http://127.0.0.1:{port}/api/v1/registrations/options"
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
for prefix in ("ADMIN", "APP_ADMIN"):
    user = env[prefix + "_USERNAME"]
    password = env[prefix + "_PASSWORD"]
    auth = base64.b64encode(f"{user}:{password}".encode()).decode()
    req = urllib.request.Request(url, headers={"Authorization": "Basic " + auth})
    with opener.open(req, timeout=5) as response:
        options = json.load(response)
    assert isinstance(options["stops"], list) and isinstance(options["departures"], list)
print("Shared registration options verified for ADMIN and APP_ADMIN.")
PY
rm -f -- openapi.json swagger.html
echo "DEV is ready: https://$host/swagger-ui/index.html"
