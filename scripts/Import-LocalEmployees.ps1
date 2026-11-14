param(
    [string]$ExcelFile,
    [string]$EnvironmentFile
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
if (-not $ExcelFile) { $ExcelFile = Join-Path $repo 'docs/NNN to SEC.xlsx' }
if (-not $EnvironmentFile) { $EnvironmentFile = Join-Path $repo '.env.android-usb' }
$excel = (Resolve-Path -LiteralPath $ExcelFile).Path
$settings = (Resolve-Path -LiteralPath $EnvironmentFile).Path
$driverRoot = Join-Path $env:USERPROFILE '.m2/repository/org/postgresql/postgresql'
$driver = Get-ChildItem -LiteralPath $driverRoot -Recurse -Filter 'postgresql-*.jar' |
    Where-Object { $_.Name -notmatch '(sources|javadoc)' } |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $driver) { throw 'PostgreSQL JDBC driver not found in the local Maven cache.' }
$java = (Get-Command java -ErrorAction Stop).Source
Write-Host 'Importing employee data into LOCAL PostgreSQL using existing settings. FTP remains disabled.'
& $java --class-path $driver.FullName (Join-Path $PSScriptRoot 'ImportLocalEmployees.java') $excel $settings
if ($LASTEXITCODE -ne 0) { throw 'Import did not complete. See the error above; do not assume data was imported.' }
