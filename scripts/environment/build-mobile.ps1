param(
    [Parameter(Mandatory = $true)][string]$EnvironmentFile,
    [Parameter(Mandatory = $true)][string]$JavaHome,
    [string]$UnitTestFilter
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$environmentPath = (Resolve-Path -LiteralPath $EnvironmentFile).Path
$java = Join-Path $JavaHome 'bin\java.exe'
$keytool = Join-Path $JavaHome 'bin\keytool.exe'
if (-not (Test-Path -LiteralPath $java)) { throw "Java not found: $java" }

$values = @{}
foreach ($line in [System.IO.File]::ReadAllLines($environmentPath)) {
    if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith('#')) {
        continue
    }
    if ($line -notmatch '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
        throw 'Unsupported environment file syntax; no build was started.'
    }
    $name = $Matches[1]
    $value = $Matches[2].Trim()
    if ($value.Length -ge 2 -and
        (($value.StartsWith('"') -and $value.EndsWith('"')) -or
         ($value.StartsWith("'") -and $value.EndsWith("'")))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    $values[$name] = $value
}

if ($values['APP_ENV'] -ne 'local') { throw 'This runner supports LOCAL only.' }
$required = @(
    'APP_ENV', 'PUBLIC_WEB_URL', 'VITE_API_URL', 'MOBILE_API_BASE_URL',
    'MOBILE_USES_CLEARTEXT', 'ADMIN_WEB_ORIGIN', 'SERVER_PORT',
    'POSTGRES_HOST', 'POSTGRES_PORT', 'POSTGRES_DB', 'POSTGRES_USER',
    'POSTGRES_PASSWORD', 'DB_URL', 'DB_USERNAME', 'DB_PASSWORD',
    'REDIS_HOST', 'REDIS_PORT', 'ADMIN_USERNAME', 'ADMIN_PASSWORD', 'DEVICE_API_KEY'
)
foreach ($name in $required) {
    if ([string]::IsNullOrWhiteSpace($values[$name]) -or $values[$name] -like 'CHANGE_ME_*') {
        throw "Missing or unresolved LOCAL field: $name"
    }
}

$savedEnvironment = @{}
foreach ($name in (@($values.Keys) + @('JAVA_HOME', 'JAVA_TOOL_OPTIONS') | Select-Object -Unique)) {
    $savedEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

try {
    foreach ($name in $values.Keys) {
        [Environment]::SetEnvironmentVariable($name, $values[$name], 'Process')
    }
    $env:JAVA_HOME = $JavaHome

    # Norton HTTPS inspection is already trusted by Windows. Use a separate
    # temporary Java trust store without changing the JDK or disabling TLS checks.
    $nortonRoot = Get-Item 'Cert:\CurrentUser\Root\50EFF3262C7BCC467980D7F857213B8DB0922C3D' -ErrorAction SilentlyContinue
    if ($nortonRoot) {
        $trustDirectory = Join-Path ([System.IO.Path]::GetTempPath()) ('bustracking-java-' + [guid]::NewGuid())
        New-Item -ItemType Directory -Path $trustDirectory | Out-Null
        $certificateFile = Join-Path $trustDirectory 'windows-norton-root.cer'
        $trustStore = Join-Path $trustDirectory 'cacerts'
        Export-Certificate -Cert $nortonRoot -FilePath $certificateFile | Out-Null
        Copy-Item -LiteralPath (Join-Path $JavaHome 'lib\security\cacerts') -Destination $trustStore
        & $keytool -importcert -noprompt -alias bustracking-windows-norton-root -file $certificateFile -keystore $trustStore -storepass changeit
        if ($LASTEXITCODE -ne 0) { throw 'Unable to prepare the Java trust store.' }
        $env:JAVA_TOOL_OPTIONS = ($savedEnvironment['JAVA_TOOL_OPTIONS'] + " -Djavax.net.ssl.trustStore=`"$trustStore`" -Djavax.net.ssl.trustStorePassword=changeit").Trim()
    }

    Push-Location (Join-Path $repoRoot 'apps\android-bus')
    try {
        Write-Output "Building LOCAL Android APK using $environmentPath"
        if ($UnitTestFilter -eq '*') {
            & .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
        } elseif ($UnitTestFilter) {
            & .\gradlew.bat :app:testDebugUnitTest --tests $UnitTestFilter :app:assembleDebug
        } else {
            & .\gradlew.bat :app:assembleDebug
        }
        if ($LASTEXITCODE -ne 0) { throw "Android build failed with exit code $LASTEXITCODE" }
    } finally {
        Pop-Location
    }
} finally {
    foreach ($name in $savedEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $savedEnvironment[$name], 'Process')
    }
}
