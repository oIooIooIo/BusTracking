$ErrorActionPreference = 'Stop'
$target = 'bustrk_user@hvbustrk01-dev'
Push-Location -LiteralPath $PSScriptRoot
try {
    $release = Get-Content -Raw -LiteralPath manifest.json | ConvertFrom-Json
    if ($release.environment -ne 'dev' -or (Get-FileHash -LiteralPath images.tar).Hash -ne $release.sha256) {
        throw 'DEV archive checksum mismatch.'
    }
    Write-Host 'DEV update: Docker Backend and Admin Web. Expect a short interruption.'
    Write-Host 'Uses /opt/bus-tracking/infra/vm/.env and compose.yaml on hvbustrk01-dev.'
    Write-Host 'The server will check PostgreSQL migration status and keep the database and Redis services running.'
    Write-Host 'The server will show the exact App account setup and ask for confirmation before the switch.'
    $remote = & ssh -o ConnectTimeout=10 $target 'umask 077 && mktemp -d /tmp/dev-registrations.XXXXXXXXXX'
    if ($LASTEXITCODE -or $remote -is [array] -or $remote -cnotmatch '^/tmp/dev-registrations\.[a-zA-Z0-9]{10}$') {
        throw 'Could not prepare the DEV upload directory.'
    }
    try {
        & scp images.tar manifest.json deploy-registrations.sh "${target}:$remote/"
        if ($LASTEXITCODE) { throw 'DEV upload failed.' }
        & ssh -t $target "cd $remote && tr -d '\r' < deploy-registrations.sh > run.sh && bash -n run.sh && bash run.sh"
        if ($LASTEXITCODE) { throw 'DEV deployment stopped. Review the server output above.' }
    } finally {
        & ssh -o ConnectTimeout=10 $target "cd $remote && rm -f images.tar manifest.json deploy-registrations.sh run.sh openapi.json swagger.html && if [ -e prior.env ] || [ -e prior.compose.yaml ]; then echo Recovery files retained in $remote; else rmdir $remote; fi"
    }
} finally { Pop-Location }
