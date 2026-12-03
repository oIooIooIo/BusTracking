# DEV release handoff through a company laptop

Target: https://taxiportal-dev.fushan.fihnbb.com

## Current readiness

For the confirmed V9 server and owner-approved maintenance-window approach, see
`dev-maintenance-release.md`. The maintenance helper currently stops at a verified
backup; application start and destructive recovery remain explicit reviewed steps.

The scripts prepare application images and collect a read-only server inventory.
They do not yet deploy, switch traffic, or provide an automated rollback.
Protected environment templates, Compose, Dockerfiles and Nginx remain unchanged.
Do not use the existing deploy-offline.sh for this release without review: it
starts the entire Compose project, and does not implement Blue-Green.

## Company laptop: collect server information

Copy scripts/environment/Get-DevServerInfo.ps1 to the company laptop through an
approved transfer channel. Run in PowerShell with the actual SSH account/address:

```powershell
./Get-DevServerInfo.ps1 -SshTarget user@server
```

Use -Port if required. Verify the SSH host fingerprint through IT on first use.
The script uses the laptop's existing SSH authentication. It does not store
passwords, change services, inspect secrets or query employee data. Return the
report along with the server deployment directory and runtime env file path.
Docker read access must already be available to the SSH account.

## Development computer: build after approval

A running Linux Docker engine is required. Review the command plan first:

```powershell
./scripts/environment/New-DevRelease.ps1
```

After the owner's build/package approval:

```powershell
./scripts/environment/New-DevRelease.ps1 -ApproveBuild
```

Uses config/environments/dev.env.example for existing image names and the web API
path only. No DEV credentials are required or included. The original image tags
are preserved; builds replace these local tags. The manifest records image IDs,
commit and whether the working tree has local changes. It is not a signed release.
Build inputs are explicitly copied into isolated contexts to exclude local env
files and installed dependencies. Backend Dockerfile skips tests; run separately
approved verification before treating a package as ready to deploy.

Transfer images.tar and manifest.json through an approved channel. On the company
laptop, compare `(Get-FileHash ./images.tar -Algorithm SHA256).Hash` with the
manifest's sha256 value before transferring to the server. Leave runtime secrets
and TLS keys on the company side. PostgreSQL/Redis images are not shipped for
routine application updates.

## Release gate before deployment

Inspect the actual DEV schema migration level, current images, Compose project,
TLS/edge arrangement, available resources and runtime configuration. Back up the
database and retain current application image IDs before any migration.

V19 removes bus_employee_permission. If the deployed application still uses this
table, the migration is incompatible with overlapping old/new versions and an
application-only rollback will not restore compatibility. V13 also removes legacy
permission structures. Review every migration after DEV's current version. Either
approve a maintenance window and a tested database recovery procedure, or review
and approve a separate staged compatibility change before Blue-Green deployment.

The deployment implementation and exact environment-dependent configuration
changes must be reviewed with the owner after this inventory. Do not infer new
ports, networks, edge configuration, server paths or credentials.
