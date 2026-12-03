param(
    [Parameter(Mandatory)][string]$SshTarget,
    [int]$Port = 22,
    [string]$OutputFile = './dev-server-info.txt'
)
$ErrorActionPreference = 'Stop'
if ($SshTarget -notmatch '^[a-zA-Z0-9_][a-zA-Z0-9_.-]*@[a-zA-Z0-9][a-zA-Z0-9.-]*$') {
    throw 'Use user@hostname or user@IPv4 for SshTarget.'
}
if ($Port -lt 1 -or $Port -gt 65535) { throw 'Invalid SSH port.' }
if (Test-Path $OutputFile) { throw 'Output file exists; choose another name.' }
if (!(Get-Command ssh -ErrorAction SilentlyContinue)) { throw 'OpenSSH client is required.' }
# Read-only inventory. Does not print container environment variables or secrets.
$remote = @'
set -eu
printf '\n== Host ==\n'
uname -sm
printf '\n== Docker ==\n'
docker version --format '{{.Server.Version}}'
docker compose version
printf '\n== Compose projects ==\n'
docker compose ls --format json
printf '\n== Containers ==\n'
docker ps -a --format '{{.Names}}\t{{.Image}}\t{{.Status}}\t{{.Ports}}'
printf '\n== Images ==\n'
docker image ls --digests
printf '\n== Disk ==\n'
df -h
'@
$result = $remote.Replace("`r`n", "`n") | & ssh -p $Port $SshTarget 'sh -s' 2>&1
$exitCode = $LASTEXITCODE
$result | Out-File -FilePath $OutputFile -Encoding utf8
$result | Write-Output
if ($exitCode -ne 0) { throw "Remote inspection failed ($exitCode). Partial report: $OutputFile" }
Write-Host "Read-only report saved: $OutputFile"
