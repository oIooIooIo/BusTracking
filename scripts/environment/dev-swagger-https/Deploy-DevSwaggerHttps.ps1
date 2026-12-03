$ErrorActionPreference = 'Stop'
$target = 'bustrk_user@hvbustrk01-dev'
Push-Location -LiteralPath $PSScriptRoot
try {
    $release = Get-Content -Raw -LiteralPath manifest.json | ConvertFrom-Json
    if ($release.environment -ne 'dev' -or (Get-FileHash -LiteralPath images.tar).Hash -ne $release.sha256) {
        throw 'DEV archive checksum mismatch.'
    }
    $remote = & ssh -o ConnectTimeout=10 $target 'umask 077 && mktemp -d /tmp/dev-swagger-https.XXXXXXXXXX'
    if ($LASTEXITCODE -or $remote -is [array] -or $remote -cnotmatch '^/tmp/dev-swagger-https\.[A-Za-z0-9]{10}$') {
        throw 'Could not prepare the DEV upload directory.'
    }
    try {
        & scp images.tar manifest.json deploy-swagger-https.sh "${target}:$remote/"
        if ($LASTEXITCODE) { throw 'DEV upload failed.' }
        & ssh -t $target "cd $remote && tr -d '\r' < deploy-swagger-https.sh > run.sh && bash -n run.sh && bash run.sh"
        if ($LASTEXITCODE) { throw 'DEV update stopped. Review the server output above.' }
    } finally {
        & ssh -o ConnectTimeout=10 $target "cd $remote && rm -f images.tar manifest.json deploy-swagger-https.sh run.sh openapi.json swagger.html && rmdir $remote"
    }
} finally { Pop-Location }
