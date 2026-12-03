$ErrorActionPreference = 'Stop'
$root = Split-Path (Split-Path $PSScriptRoot)
$config = @{}
Get-Content -LiteralPath (Join-Path $root '.env.android-usb') | ForEach-Object {
    if ($_ -match '^([A-Z_]+)=(.*)$') { $config[$Matches[1]] = $Matches[2] }
}
if ($config.POSTGRES_HOST -notin @('localhost','127.0.0.1') -or $config.POSTGRES_DB -ne 'bus_tracking') {
    throw 'Expected LOCAL bus_tracking on loopback.'
}
$dump = (Get-Command pg_dump.exe -ErrorAction SilentlyContinue).Source
if (!$dump) {
    $dump = Get-ChildItem "$env:ProgramFiles\PostgreSQL\*\bin\pg_dump.exe" -ErrorAction SilentlyContinue |
        Sort-Object { [version]$_.Directory.Parent.Name } -Descending | Select-Object -First 1 -ExpandProperty FullName
}
if (!$dump) {
    $listeners = Get-NetTCPConnection -LocalPort $config.POSTGRES_PORT -State Listen -ErrorAction SilentlyContinue
    foreach ($listener in $listeners) {
        $server = Get-Process -Id $listener.OwningProcess -ErrorAction SilentlyContinue
        if ($server.ProcessName -eq 'postgres' -and $server.Path) {
            $candidate = Join-Path (Split-Path $server.Path) 'pg_dump.exe'
            if (Test-Path -LiteralPath $candidate) { $dump = $candidate; break }
        }
    }
}
$stage = Join-Path $env:TEMP ('BusTracking-export-' + [guid]::NewGuid().ToString('N'))
$outDir = Join-Path $root 'offline-package'
New-Item -ItemType Directory -Path $outDir -Force | Out-Null
New-Item -ItemType Directory -Path $stage | Out-Null
$file = Join-Path $stage 'local.dump'
$zip = Join-Path $outDir ('BusTracking-local-db-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '.zip')
$previous = $env:PGPASSWORD
try {
    $env:PGPASSWORD = $config.POSTGRES_PASSWORD
    $params = @('-w','-p',$config.POSTGRES_PORT,'-U',$config.POSTGRES_USER,'-d',$config.POSTGRES_DB,'-Fc')
    if ($dump) {
        & $dump -h $config.POSTGRES_HOST @params -f $file
        if ($LASTEXITCODE) { throw 'LOCAL pg_dump failed.' }
        & (Join-Path (Split-Path $dump) 'pg_restore.exe') --list $file | Out-Null
    } else {
        # Use the cached PostgreSQL client against the same published laptop port.
        $image = 'postgis/postgis:16-3.4'
        $docker = Get-Command docker.exe -ErrorAction Stop
        $endpoint = $env:DOCKER_HOST
        if (!$endpoint -or $env:DOCKER_CONTEXT) {
            $endpoint = & $docker context inspect --format '{{.Endpoints.docker.Host}}'
            if ($LASTEXITCODE) { throw 'Could not identify the local Docker context.' }
        }
        if ($endpoint -notlike 'npipe:////./pipe/*') { throw 'Expected a local Docker Desktop named pipe.' }
        $clientHost = 'host.docker.internal'
        $network = @()
        $ids = & $docker ps --filter "publish=$($config.POSTGRES_PORT)" --format '{{.ID}}'
        if ($LASTEXITCODE) { throw 'Cannot access local Docker Desktop.' }
        foreach ($id in $ids) {
            $ports = & $docker inspect --format '{{json .NetworkSettings.Ports}}' $id
            if ($LASTEXITCODE) { throw 'Could not verify the local port mapping.' }
            $bindings = ($ports | ConvertFrom-Json).'5432/tcp'
            $matchesLocal = @($bindings | Where-Object { $_.HostPort -eq $config.POSTGRES_PORT -and $_.HostIp -in @('127.0.0.1','0.0.0.0') })
            if ($matchesLocal.Count -and $config.POSTGRES_PORT -eq '5432') {
                $image = & $docker inspect --format '{{.Image}}' $id
                if ($LASTEXITCODE) { throw 'Could not identify the database client image.' }
                $network = @('--network',"container:$id")
                $clientHost = '127.0.0.1'
                break
            }
        }
        $client = @('run','--rm','--pull=never') + $network + @('--env','PGPASSWORD','--mount',"type=bind,source=$stage,target=/export",$image)
        & $docker @client pg_dump -h $clientHost @params -f /export/local.dump
        if ($LASTEXITCODE) { throw 'LOCAL export failed. Verify Docker Desktop and the cached client image, or install PostgreSQL client tools.' }
        & $docker @client pg_restore --list /export/local.dump | Out-Null
    }
    if ($LASTEXITCODE -or (Get-Item $file).Length -le 0) { throw 'Dump archive validation failed.' }
    Copy-Item "$PSScriptRoot\dev-db-copy\*" -Destination $stage
    (Get-FileHash $file -Algorithm SHA256).Hash.ToLowerInvariant() | Set-Content -Encoding ascii (Join-Path $stage 'local.sha256')
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [IO.Compression.ZipFile]::CreateFromDirectory($stage, "$zip.partial", [IO.Compression.CompressionLevel]::NoCompression, $false)
    [IO.File]::Move("$zip.partial", $zip)
    Write-Host "LOCAL export complete. Transfer this ZIP to the company laptop:"
    Write-Host $zip
    Write-Host 'Extract the ZIP there and double-click Import-Dev.cmd.'
} finally {
    $env:PGPASSWORD = $previous
    Remove-Item -LiteralPath "$zip.partial" -ErrorAction SilentlyContinue
    if ((Split-Path $stage -Parent) -eq $env:TEMP -and (Split-Path $stage -Leaf) -match '^BusTracking-export-[0-9a-f]{32}$') {
        Remove-Item -LiteralPath $stage -Recurse -Force
    }
}
