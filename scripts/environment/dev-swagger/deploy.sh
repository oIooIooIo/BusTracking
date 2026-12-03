#!/usr/bin/env bash
set -Eeuo pipefail
die() { echo "$*" >&2; exit 1; }
[[ $(hostname -s | tr '[:upper:]' '[:lower:]') == hvbustrk01-dev ]] || die 'Unexpected DEV hostname.'
exec 9>"/tmp/bustracking-dev-swagger-${UID}.lock"
flock -n 9 || die 'Another Swagger deployment is running.'
root=/opt/bus-tracking/infra/vm
dc=(docker compose -p vm --env-file "$root/.env" -f "$root/compose.yaml")
svc=admin-web
live=$("${dc[@]}" ps -q "$svc")
[[ -n "$live" ]] || die 'DEV Admin Web is not running.'
old=$(docker inspect -f '{{.Image}}' "$live")
# Read the named service directly. Compose may include its dependencies in --images.
tag=$("${dc[@]}" config --format json | python3 -c '
import json, sys
image = json.load(sys.stdin)["services"]["admin-web"].get("image")
if not isinstance(image, str) or not image.strip():
    sys.exit("Compose has no image reference for admin-web")
print(image)
')
printf 'DEV admin-web configured image: %s\nRunning image ID: %s\n' "$tag" "$old"
[[ "$tag" != *@* && "$tag" != sha256:* && ! "$tag" =~ ^[[:xdigit:]]{64}$ ]] || die "DEV pins admin-web to $tag. A persistent image-reference update is required before switching."
host=taxiportal-dev.fushan.fihnbb.com
smoke() {
    local port=$1 base="https://$host:$1"
    local opts=(--silent --show-error --fail --max-time 8 --noproxy '*' --resolve "$host:$port:127.0.0.1" --insecure)
    curl "${opts[@]}" "$base/swagger-ui/index.html" | grep -F 'swagger-ui-bundle.js' >/dev/null &&
    curl "${opts[@]}" "$base/v3/api-docs/swagger-config" | python3 -c 'import json,sys; assert json.load(sys.stdin).get("url")' &&
    curl "${opts[@]}" "$base/v3/api-docs" | python3 -c 'import json,sys; assert "put" in json.load(sys.stdin)["paths"]["/api/admin/v1/planning/registrations/{date}"]'
}
new=sha256:558234f96a41dd88463826373a3b8a216fb3117449bae17db8c1c6bfe2f52d2f
base_image=sha256:62fa4451a2f30e7a1153fde362ec4af1ad3d77ffb380505a4a93b712ffbf90ab
base_index=sha256:d31c0192b045cdca9bd3439b8940997578f6f223d87072e8926792a6c4e88249
base_manifest=sha256:6de3cbec3d246416a68c8b09d8b5162b0df7073908e4e877888f3441de1cacbe
new_manifest=sha256:12d6fcd7a460a61fc82829a179354fcc5986954185c173b941fd7d074e1e7811
is_new() { [[ "$1" == "$new" || "$1" == "$new_manifest" ]]; }
if is_new "$old" && is_new "$(docker image inspect -f '{{.Id}}' "$tag" 2>/dev/null)"; then smoke 443; echo 'Already deployed.'; exit 0; fi
case "$old" in
    "$base_image"|"$base_index"|"$base_manifest"|"$new"|"$new_manifest") ;;
    *) die "Unexpected running Admin Web image: $old" ;;
esac
echo 'Verifying release and extracting only the Admin Web image...'
python3 - "$new" <<'PY'
import hashlib, io, json, sys, tarfile
release = json.load(open("manifest.json"))
with open("images.tar", "rb") as archive:
    h = hashlib.sha256()
    for buf in iter(lambda: archive.read(1024*1024), b""):
        h.update(buf)
if h.hexdigest() != release["sha256"].lower() or release["imageIds"][1] != sys.argv[1]:
    sys.exit("Release verification failed")
with tarfile.open("images.tar") as src, tarfile.open("web.tar","w") as dst:
    index = json.load(src.extractfile("index.json"))
    desc, = [item for item in index["manifests"] if "bus-tracking-admin-web:" in item["annotations"]["io.containerd.image.name"]]
    name = lambda d: "blobs/sha256/" + d["digest"].split(":")[1]
    manifest = json.load(src.extractfile(name(desc)))
    assert manifest["config"]["digest"] == sys.argv[1]
    web, = [m for m in json.load(src.extractfile("manifest.json")) if m["Config"] == name(manifest["config"])]
    # Use a release-specific tag during validation.
    temp_tag = "bus-tracking-admin-web:swagger-20261130"
    web["RepoTags"] = [temp_tag]
    desc["annotations"].update({"io.containerd.image.name":"docker.io/library/"+temp_tag, "org.opencontainers.image.ref.name":"swagger-20261130"})
    index["manifests"] = [desc]
    for path in ["oci-layout",name(desc),web["Config"],*web["Layers"]]:
        dst.addfile(src.getmember(path),src.extractfile(path))
    for path, data in [("manifest.json",[web]),("index.json",index)]:
        raw=json.dumps(data).encode()
        info=tarfile.TarInfo(path); info.size=len(raw); dst.addfile(info,io.BytesIO(raw))
PY
docker load -i web.tar
loaded=$(docker image inspect -f '{{.Id}}' bus-tracking-admin-web:swagger-20261130)
is_new "$loaded" || die 'Loaded image ID mismatch.'
net=$(docker inspect -f '{{range $k,$v := .NetworkSettings.Networks}}{{println $k}}{{end}}' "$live")
[[ -n "$net" && "$net" != *$'\n'* ]] || die 'Unexpected network mapping.'
previous_tag=$(docker image inspect -f '{{.Id}}' "$tag" 2>/dev/null || true)
probe=
rollback=0
cleanup() {
    rc=$?
    trap - EXIT
    set +e
    if (( rollback )); then
        echo 'Restoring previous Admin Web image...' >&2
        docker tag "$old" "$tag" && "${dc[@]}" up -d --no-deps --force-recreate --pull never "$svc" || echo 'ROLLBACK FAILED: check DEV Admin Web.' >&2
        if [[ -n "$previous_tag" && "$previous_tag" != "$old" ]]; then docker tag "$previous_tag" "$tag"; fi
    fi
    if [[ -n "$probe" ]]; then docker rm -f "$probe" >/dev/null; fi
    exit "$rc"
}
trap cleanup EXIT
probe=$(docker run -d --network "$net" --volumes-from "$live:ro" -p 127.0.0.1::443 "$loaded")
port=$(docker port "$probe" 443/tcp); port=${port##*:}
retry() { for _ in {1..12}; do if smoke "$1"; then return 0; fi; sleep 2; done; return 1; }
retry "$port" || die 'Candidate smoke test failed; live service is still running.'
docker tag "$old" "bus-tracking-admin-web:before-swagger-${old:7:12}"
rollback=1
docker tag "$loaded" "$tag"
"${dc[@]}" up -d --no-deps --force-recreate --pull never "$svc"
is_new "$(docker inspect -f '{{.Image}}' "$("${dc[@]}" ps -q "$svc")")"
retry 443 || die 'Live Swagger check failed.'
rollback=0
echo 'DEV Admin Web updated. Swagger UI and Daily registrations API documentation verified.'
