$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot)
$offline = Join-Path $repo 'offline-package'
$base = Join-Path $offline 'dev-registrations-20261201-100144'
$baseArchive = Join-Path $base 'images.tar'
$baseRelease = Get-Content -LiteralPath (Join-Path $base 'manifest.json') -Raw | ConvertFrom-Json
if ($baseRelease.environment -ne 'dev' -or (Get-FileHash -LiteralPath $baseArchive).Hash -ne $baseRelease.sha256) {
    throw 'DEV base archive checksum mismatch.'
}

$appClass = 'com/company/bustracking/BusTrackingBackendApplication.class'
$appRoot = Join-Path $repo 'services/backend'
$builtClass = Get-Item -LiteralPath (Join-Path $appRoot "target/classes/$appClass")
$javaSource = Get-Item -LiteralPath (Join-Path $appRoot ('src/main/java/' + $appClass.Replace('.class','.java')))
if ($builtClass.LastWriteTimeUtc -lt $javaSource.LastWriteTimeUtc) {
    throw 'The tested backend class is older than its source.'
}

$tag = 'dev-swagger-https-' + (Get-Date -Format yyyyMMdd-HHmmss)
$imageName = "bus-tracking-backend:$tag"
$output = Join-Path $offline "$tag.zip"
$work = (New-Item -ItemType Directory (Join-Path $env:TEMP "bustrk-swagger-$([guid]::NewGuid())")).FullName

function Invoke-Tar {
    & tar.exe @args
    if ($LASTEXITCODE -ne 0) { throw 'Image archive operation failed.' }
}
function Read-Json([string]$path) {
    Get-Content -LiteralPath $path -Raw | ConvertFrom-Json -AsHashtable -DateKind String
}
function Write-Json([string]$path, $value) {
    [IO.File]::WriteAllText($path, (ConvertTo-Json -InputObject $value -Depth 100 -Compress))
}
function Get-BlobPath([string]$digest) {
    Join-Path $layout ("blobs/sha256/" + $digest.Substring(7))
}
function Add-Blob([string]$path, [string]$mediaType) {
    $digest = 'sha256:' + (Get-FileHash -LiteralPath $path).Hash.ToLowerInvariant()
    Copy-Item -LiteralPath $path -Destination (Get-BlobPath $digest)
    [ordered]@{ mediaType = $mediaType; digest = $digest; size = (Get-Item -LiteralPath $path).Length }
}

try {
    $layout = (New-Item -ItemType Directory (Join-Path $work 'layout')).FullName
    $release = (New-Item -ItemType Directory (Join-Path $work 'release')).FullName
    $baseRecord = @((Invoke-Tar -xOf $baseArchive manifest.json | ConvertFrom-Json) |
        Where-Object { $_.RepoTags -contains $baseRelease.backendImage })
    if ($baseRecord.Count -ne 1) { throw 'Expected one DEV Backend image.' }
    $baseRecord = $baseRecord[0]
    $baseImageManifest = 'blobs/sha256/' + $baseRelease.imageManifestIds[0].Substring(7)
    Invoke-Tar -xf $baseArchive -C $layout oci-layout index.json $baseImageManifest $baseRecord.Config @($baseRecord.Layers)
    $manifest = Read-Json (Join-Path $layout $baseImageManifest)
    if ($manifest.config.digest -ne $baseRelease.imageIds[0] -or
        ($manifest.layers.digest -join ',') -ne (($baseRecord.Layers | ForEach-Object { 'sha256:' + (Split-Path $_ -Leaf) }) -join ',')) {
        throw 'DEV base image references disagree.'
    }

    Invoke-Tar -xf (Join-Path $layout $baseRecord.Layers[-1]) -C $work app/app.jar
    $jarPath = Join-Path $work 'app/app.jar'
    $jar = [IO.Compression.ZipFile]::Open($jarPath, 'Update')
    $entryPath = "BOOT-INF/classes/$appClass"
    try {
        $entry = $jar.GetEntry($entryPath)
        if (!$entry) { throw 'Backend main class is missing from the base image.' }
        $entry.Delete()
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($jar, $builtClass.FullName, $entryPath)
    } finally { $jar.Dispose() }
    & java '-Djarmode=tools' -jar $jarPath list-layers
    if ($LASTEXITCODE -ne 0) { throw 'Patched Spring Boot JAR cannot be opened.' }

    $layerPath = Join-Path $work 'overlay.tar'
    $stream = [IO.File]::Create($layerPath)
    $writer = [System.Formats.Tar.TarWriter]::new($stream)
    $jarStream = [IO.File]::OpenRead($jarPath)
    try {
        $entry = [System.Formats.Tar.UstarTarEntry]::new([System.Formats.Tar.TarEntryType]::RegularFile, 'app/app.jar')
        $entry.Mode = [IO.UnixFileMode]420
        $entry.DataStream = $jarStream
        $writer.WriteEntry($entry)
    } finally {
        $writer.Dispose()
        $jarStream.Dispose()
        $stream.Dispose()
    }
    $layer = Add-Blob $layerPath 'application/vnd.oci.image.layer.v1.tar'
    $config = Read-Json (Get-BlobPath $manifest.config.digest)
    $config.created = [datetime]::UtcNow.ToString('o')
    $config.rootfs.diff_ids += $layer.digest
    $config.history += @{ created = $config.created; created_by = 'Use the same origin for Swagger API requests' }
    $jsonFile = Join-Path $work 'blob.json'
    Write-Json $jsonFile $config
    $manifest.config = Add-Blob $jsonFile $manifest.config.mediaType
    $manifest.layers += $layer
    Write-Json $jsonFile $manifest
    $descriptor = Add-Blob $jsonFile 'application/vnd.oci.image.manifest.v1+json'
    $descriptor.annotations = @{
        'io.containerd.image.name' = "docker.io/library/$imageName"
        'org.opencontainers.image.ref.name' = $tag
    }
    $descriptor.platform = @{ os = 'linux'; architecture = 'amd64' }
    $index = Read-Json (Join-Path $layout 'index.json')
    $index.manifests = @($descriptor)
    Write-Json (Join-Path $layout 'index.json') $index
    $record = @{
        Config = 'blobs/sha256/' + $manifest.config.digest.Substring(7)
        Layers = @($baseRecord.Layers) + ('blobs/sha256/' + $layer.digest.Substring(7))
        RepoTags = @($imageName)
    }
    Write-Json (Join-Path $layout 'manifest.json') @($record)
    $archive = Join-Path $release 'images.tar'
    $members = @('oci-layout','index.json','manifest.json',('blobs/sha256/' + $descriptor.digest.Substring(7)), $record.Config) + $record.Layers
    Invoke-Tar -cf $archive -C $layout @members
    $check = Invoke-Tar -xOf $archive manifest.json | ConvertFrom-Json
    if ($check.Config -ne $record.Config -or $check.RepoTags[0] -ne $imageName) {
        throw 'Patched image manifest verification failed.'
    }
    Write-Json (Join-Path $release 'manifest.json') @{
        environment = 'dev'; backendImage = $imageName
        baseImageIds = @($baseRelease.imageIds[0], $baseRelease.imageManifestIds[0])
        imageIds = @($manifest.config.digest, $descriptor.digest)
        sha256 = (Get-FileHash -LiteralPath $archive).Hash
    }
    Get-ChildItem (Join-Path $PSScriptRoot 'dev-swagger-https') -File | Copy-Item -Destination $release
    [IO.Compression.ZipFile]::CreateFromDirectory($release, $output, 'Fastest', $false)
    $zip = [IO.Compression.ZipFile]::OpenRead($output)
    try {
        foreach ($file in Get-ChildItem $release -File) {
            $entryStream = $zip.GetEntry($file.Name).Open()
            try {
                if ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($entryStream)) -ne
                        (Get-FileHash -LiteralPath $file.FullName).Hash) {
                    throw "ZIP checksum mismatch for $($file.Name)"
                }
            } finally { $entryStream.Dispose() }
        }
    } finally { $zip.Dispose() }
    Get-Item -LiteralPath $output | Select-Object FullName,Length | Format-List
} finally {
    if ((Split-Path $work -Parent) -eq $env:TEMP -and (Split-Path $work -Leaf) -match '^bustrk-swagger-[0-9a-f-]{36}$') {
        Remove-Item -LiteralPath $work -Recurse -Force
    }
}
