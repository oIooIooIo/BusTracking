$ErrorActionPreference = 'Stop'
$target = 'bustrk_user@hvbustrk01-dev'
$remote = & ssh -o ConnectTimeout=6 $target 'umask 077 && mktemp -d /tmp/bustracking-copy.XXXXXXXXXX'
if ($LASTEXITCODE -or $remote -notmatch '^/tmp/bustracking-copy\.[a-zA-Z0-9]{10}$') { throw 'Could not open a private transfer directory on DEV.' }
Push-Location -LiteralPath $PSScriptRoot
try {
    & scp local.dump local.sha256 restore.sh "${target}:$remote/"
    if ($LASTEXITCODE) { throw 'Transfer failed.' }
    & ssh $target "cd $remote && tr -d '\r' < restore.sh > run.sh && bash run.sh"
    if ($LASTEXITCODE) { throw 'DEV operation did not finish successfully. Check the preceding output.' }
    Remove-Item -LiteralPath (Join-Path $PSScriptRoot 'local.dump')
} finally {
    & ssh -o ConnectTimeout=6 $target "cd $remote && rm -f local.dump local.sha256 restore.sh run.sh && rmdir $remote"
    Pop-Location
}
