$ErrorActionPreference = 'Stop'
$target = 'bustrk_user@hvbustrk01-dev'
Push-Location -LiteralPath $PSScriptRoot
try {
    $release = Get-Content -Raw -LiteralPath manifest.json | ConvertFrom-Json
    if ($release.environment -ne 'dev' -or (Get-FileHash images.tar).Hash -ne $release.sha256) { throw 'DEV archive checksum mismatch.' }
    $remote = & ssh -o ConnectTimeout=10 $target 'umask 077 && mktemp -d /tmp/dev-swagger.XXXXXXXXXX'
    if ($LASTEXITCODE -or $remote -is [array] -or $remote -cnotmatch '^/tmp/dev-swagger\.[a-zA-Z0-9]{10}$') { throw 'Could not prepare the DEV upload directory.' }
    try {
        & scp images.tar manifest.json deploy.sh "${target}:$remote/"
        if ($LASTEXITCODE) { throw 'Upload failed.' }
        & ssh $target "cd $remote && tr -d '\r' < deploy.sh > run.sh && bash run.sh"
        if ($LASTEXITCODE) { throw 'DEV deployment failed. Read the server output above.' }
    } finally {
        & ssh -o ConnectTimeout=10 $target "cd $remote && rm -f images.tar web.tar manifest.json deploy.sh run.sh && rmdir $remote"
    }
    $url = 'https://taxiportal-dev.fushan.fihnbb.com'
    $ui = Invoke-WebRequest -UseBasicParsing "$url/swagger-ui/index.html" -TimeoutSec 20
    if ($ui.Content -notmatch 'swagger-ui-bundle\.js') { throw 'The DEV hostname returned a page other than Swagger UI. Check the HTTPS proxy serving this hostname.' }
    $spec = Invoke-RestMethod "$url/v3/api-docs" -TimeoutSec 20
    if (!$spec.paths.'/api/admin/v1/planning/registrations/{date}'.put) { throw 'Server deployment finished, but the laptop could not verify the registration API.' }
    Write-Host "Swagger is ready: $url/swagger-ui/index.html"
} finally { Pop-Location }
