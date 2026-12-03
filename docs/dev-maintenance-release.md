# DEV maintenance release: V9 to V19

Owner approved a maintenance-window approach. Exact build, deployment and restore
commands still require approval before execution. No commands have been run on
the server by this change.

## Confirmed inventory (2026-11-28)

- SSH: bustrk_user@hvbustrk01-dev (company laptop/internal network only).
- Project: vm; Compose: /opt/bus-tracking/infra/vm/compose.yaml.
- Runtime env: /opt/bus-tracking/infra/vm/.env.
- Backend/Admin Web: 2026.07.27-ga; Flyway V1 through V9 successful.
- PostgreSQL and Redis are healthy. Approximately 77 GB disk available.

## Compatibility findings

V10 creates shift and passenger roster tables, but does not copy legacy permission
memberships into them. V13 drops route_employee_permission and V19 drops
bus_employee_permission. Old permissions will not automatically become shift
passengers. Before reopening service, configure and verify dispatch shifts,
vehicles and passenger rosters, and verify the actual Android client works with
the new device API. A server health response alone is insufficient for acceptance.
V11-V12 add accommodation expiry; V14 snapshots stops; V15 adds sync history;
V16 widens departments; V17 adds shift history support; V18 adds card format.

## Build prerequisites and proposed commands

The development laptop currently has no discoverable Docker CLI. Install an
approved Linux-container engine before building. No installer is run automatically.
Use existing config/environments/dev.env.example; its values are not changed.

```powershell
./scripts/environment/New-DevRelease.ps1 -ApproveBuild
```

This builds only Backend and Admin Web, exports images.tar, and records immutable
image IDs and SHA-256 in manifest.json. It does not contact DEV, PostgreSQL,
Redis or Android. The current Backend Dockerfile skips tests. The generated
release is not verified until separately approved tests have passed.

## Server preflight and maintenance backup

Transfer images.tar, manifest.json and dev-maintenance.sh through the company
laptop into a dedicated release directory chosen by the operator. In the commands
below, RELEASE_DIR means that actual absolute directory; it is not a literal path.

```bash
bash dev-maintenance.sh plan "$RELEASE_DIR"
APPROVE_DEV_MAINTENANCE=YES bash dev-maintenance.sh deploy "$RELEASE_DIR"
```

The `deploy` phase is deliberately backup-only: it verifies V9 and the existing
Compose/container mapping, preserves old image bytes and configuration, imports
new images, validates image architecture, then stops Backend/Admin Web and dumps
the database. It does not run migrations or restart the application. Do not run
it until images, tests, restore rehearsal and the maintenance window are ready.
Archive listing validates readability, not successful database recovery.
Keep recovery files on the server: they contain credentials and business data.

## Proposed image overrides (approval required)

Do not overwrite image tags 2026.07.27-ga or edit the existing .env. For the
deployment process only, override BACKEND_IMAGE and ADMIN_WEB_IMAGE from their
current 2026.07.27-ga references to the corresponding sha256 IDs in manifest.json.
The exact new IDs are available only after a successful build. Show those IDs to
the owner before executing. No other environment fields change.

After a successful restore rehearsal and backup, the proposed application start is:

```bash
export BACKEND_IMAGE='<approved Backend sha256 ID>'
export ADMIN_WEB_IMAGE='<approved Admin Web sha256 ID>'
docker compose --project-name vm --env-file /opt/bus-tracking/infra/vm/.env \
  -f /opt/bus-tracking/infra/vm/compose.yaml \
  up -d --no-deps --pull never backend admin-web
```

Backend startup applies Flyway migrations. Do not use `down`, `down -v`, or a
whole-project `up`. After startup, check logs, Flyway V19, API health, web login,
dispatch/rosters and a physical device workflow. Record new image IDs and results.
Future Compose operations must use the approved image IDs; the unchanged .env
still refers to old images. Persistent release configuration is a separate change
requiring exact field approval.

## Recovery procedure to finalize before execution

1. Stop application writes and preserve any post-upgrade data before restoring.
2. Verify recovery/backup.sha256 and load recovery/old-images.tar if necessary.
3. Restore database.dump into a separate disposable database first and verify V9
   and expected table/data counts. Choose and approve its name and commands before
   executing; no disposable database name is inferred here.
4. If rollback is needed, keep applications stopped, terminate database clients,
   and restore the V9 backup into a freshly recreated application database using
   the original owner. A clean pg_restore alone cannot remove tables introduced
   by V10-V19 that are absent from the V9 archive.
5. Start only Backend/Admin Web with their saved immutable image IDs and validate.

Steps involving database recreation are destructive and must be explicitly
reviewed with actual database/owner names. No automated destructive rollback is
provided. Reverting to V9 loses changes made after the backup; capture these first
if the upgraded service accepted writes. PostgreSQL/Redis containers and volumes
are never recreated by this procedure.
