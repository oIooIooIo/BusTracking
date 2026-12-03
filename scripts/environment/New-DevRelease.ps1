param(
    [string]$OutputDirectory,
    [string]$GitExecutable = 'git',
    [switch]$ApproveBuild
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path "$PSScriptRoot/../..").Path
$envFile = Join-Path $repo 'config/environments/dev.env.example'
# Read only the non-secret build values; never execute an env file as code.
$values = @{}
foreach ($line in Get-Content $envFile) {
    if ($line -match '^([A-Z_]+)=(.*)$') { $values[$Matches[1]] = $Matches[2] }
}
if ($values.APP_ENV -ne 'dev') { throw 'Expected DEV template.' }
foreach ($key in 'BACKEND_IMAGE','ADMIN_WEB_IMAGE','VITE_API_URL') {
    if ([string]::IsNullOrWhiteSpace($values[$key])) { throw "Missing $key" }
}
Write-Host "Target: DEV. Operation: offline application image build/package. Environment: $envFile"
Write-Host 'Components: Backend, Admin Web. Uses local Docker; no server, database, Redis or Android access.'
Write-Host 'No environment values will be changed. No deployment will be performed.'
Write-Host "docker build --tag $($values.BACKEND_IMAGE) <isolated-backend-context>"
Write-Host "docker build --build-arg VITE_API_URL=$($values.VITE_API_URL) --tag $($values.ADMIN_WEB_IMAGE) <isolated-web-context>"
Write-Host "docker save --output <release>/images.tar $($values.BACKEND_IMAGE) $($values.ADMIN_WEB_IMAGE)"
if (!$ApproveBuild) { Write-Host 'Plan only. Use -ApproveBuild after owner approval.'; return }
if (!(Get-Command $GitExecutable -ErrorAction SilentlyContinue)) {
    $candidates = @('C:/Program Files/Git/cmd/git.exe')
    $candidates += @(Get-ChildItem 'C:/Program Files/WindowsApps/OpenAI.CodexPrimaryRuntime.*/dependencies/native/git/cmd/git.exe' -ErrorAction SilentlyContinue | Select-Object -ExpandProperty FullName)
    $GitExecutable = $candidates | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -Last 1
    if (!$GitExecutable) { throw 'Git not found. Supply -GitExecutable with the full path to git.exe before building.' }
}
$commit = & $GitExecutable -C $repo rev-parse HEAD
if ($LASTEXITCODE -ne 0) { throw 'Cannot determine source commit.' }
$status = & $GitExecutable -C $repo status --porcelain
if ($LASTEXITCODE -ne 0) { throw 'Cannot determine source state.' }
if (!(Get-Command docker -ErrorAction SilentlyContinue)) { throw 'Docker CLI is not installed or is not on PATH.' }
& docker info --format '{{.OSType}}' | Tee-Object -Variable dockerOs
if ($LASTEXITCODE -ne 0 -or "$dockerOs".Trim() -ne 'linux') { throw 'A running Linux Docker engine is required.' }
if (!$OutputDirectory) { $OutputDirectory = Join-Path $repo ('offline-package/dev-' + (Get-Date -Format 'yyyyMMdd-HHmmss')) }
if (Test-Path $OutputDirectory) { throw 'Output directory already exists; choose a new directory.' }
$release = New-Item -ItemType Directory -Path $OutputDirectory
$context = New-Item -ItemType Directory -Path (Join-Path $release.FullName 'build-context')
foreach ($component in 'backend','admin-web') { New-Item -ItemType Directory -Path (Join-Path $context.FullName $component) | Out-Null }
$backend = Join-Path $context.FullName 'backend'
$web = Join-Path $context.FullName 'admin-web'
# Allowlisted inputs exclude runtime env files, node_modules, local data and credentials.
foreach ($name in '.mvn','mvnw','pom.xml','Dockerfile','src') {
    Copy-Item -LiteralPath (Join-Path "$repo/services/backend" $name) -Destination $backend -Recurse
}
# Windows checkouts can contain CRLF; normalize the copied wrapper only.
$wrapper = Join-Path $backend 'mvnw'
[System.IO.File]::WriteAllText($wrapper, [System.IO.File]::ReadAllText($wrapper).Replace("`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))
foreach ($name in 'package.json','package-lock.json','Dockerfile','index.html','src','public') {
    $source = Join-Path "$repo/apps/admin-web" $name
    if (Test-Path $source) { Copy-Item -LiteralPath $source -Destination $web -Recurse }
}
Copy-Item -LiteralPath (Join-Path $repo 'infra/vm/nginx.dev.conf') -Destination (Join-Path $web 'nginx.conf')
Get-ChildItem "$repo/apps/admin-web" -File | Where-Object { $_.Name -match '^(tsconfig.*\.json|vite\.config\..+)$' } | Copy-Item -Destination $web
& docker build --tag $values.BACKEND_IMAGE $backend
if ($LASTEXITCODE -ne 0) { throw 'Backend image build failed.' }
& docker build --build-arg "VITE_API_URL=$($values.VITE_API_URL)" --tag $values.ADMIN_WEB_IMAGE $web
if ($LASTEXITCODE -ne 0) { throw 'Admin Web image build failed.' }
$archive = Join-Path $release.FullName 'images.tar'
& docker save --output $archive $values.BACKEND_IMAGE $values.ADMIN_WEB_IMAGE
if ($LASTEXITCODE -ne 0) { throw 'Image export failed.' }
$imageIds = & docker image inspect --format '{{.Id}}' $values.BACKEND_IMAGE $values.ADMIN_WEB_IMAGE
if ($LASTEXITCODE -ne 0) { throw 'Image inspection failed.' }
$manifest = [ordered]@{
    environment = 'dev'; createdUtc = [DateTime]::UtcNow.ToString('o'); commit = "$commit"
    workingTreeDirty = [bool]$status; backendImage = $values.BACKEND_IMAGE
    adminWebImage = $values.ADMIN_WEB_IMAGE; imageIds = @($imageIds)
    sha256 = (Get-FileHash $archive -Algorithm SHA256).Hash
    deploymentBlocked = 'Review DEV schema and back up database: V19 drops bus_employee_permission. No automatic deployment included.'
}
$manifest | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $release.FullName 'manifest.json') -Encoding utf8
Copy-Item "$PSScriptRoot/Get-DevServerInfo.ps1" $release.FullName
Copy-Item "$PSScriptRoot/dev-maintenance.sh" $release.FullName
Copy-Item "$repo/docs/dev-maintenance-release.md" $release.FullName
Write-Host "Created: $($release.FullName). Transfer images.tar, manifest.json and Get-DevServerInfo.ps1 using an approved channel."
Write-Host 'Build contexts remain locally for traceability. Backend Dockerfile skips tests; this build does not establish test success.'
