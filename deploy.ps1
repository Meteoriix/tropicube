#!/usr/bin/env pwsh
# deploy.ps1 — Build, distribute and redeploy all Tropicube plugin images.
#
# Usage:
#   .\deploy.ps1                  Full build + image rebuild
#   .\deploy.ps1 -SkipTests       Skip unit tests (faster)
#   .\deploy.ps1 -OnlyImages      Skip Maven, redistribute target/ artifacts, then rebuild images
# .\deploy.ps1 -SkipRestart Builds a candidate lot without changing the development stack
# .\deploy.ps1 -ValidateOnly Checks and redistributes artifacts without building an image

param(
    [switch]$SkipTests,
    [switch]$OnlyImages,
    [switch]$SkipRestart,
    [switch]$ValidateOnly
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

Set-Location $PSScriptRoot

$start = Get-Date

function Step([string]$msg) {
    Write-Host "`n==> $msg" -ForegroundColor Cyan
}
function Ok([string]$msg) {
    Write-Host "    $msg" -ForegroundColor Green
}
function Fail([string]$msg) {
    Write-Host "`n[ERROR] $msg" -ForegroundColor Red
    exit 1
}

function Resolve-DeployJavaHome {
    $candidates = @($env:JAVA_HOME)
    foreach ($compiler in Get-Command javac.exe -CommandType Application -All -ErrorAction SilentlyContinue) {
        $candidates += Split-Path -Parent (Split-Path -Parent $compiler.Source)
    }

    foreach ($candidate in $candidates) {
        if ([string]::IsNullOrWhiteSpace($candidate)) { continue }
        $javaHome = $candidate.Trim().Trim('"')
        if (-not (Test-Path -LiteralPath $javaHome -PathType Container -ErrorAction SilentlyContinue)) { continue }
        if (-not (Test-Path -LiteralPath (Join-Path $javaHome "bin\java.exe") -PathType Leaf) -or
                -not (Test-Path -LiteralPath (Join-Path $javaHome "bin\javac.exe") -PathType Leaf)) {
            continue
        }
        $release = Join-Path $javaHome "release"
        if ((Test-Path -LiteralPath $release -PathType Leaf) -and
                (Select-String -LiteralPath $release -Pattern '^JAVA_VERSION="25(?:[.+-]|")' -Quiet)) {
            return (Convert-Path -LiteralPath $javaHome)
        }
    }
    Fail 'JDK 25 not found. Set JAVA_HOME to the JDK root or add its bin directory to PATH.'
}

function Assert-TotpMasterKey {
    if (-not (Test-Path -LiteralPath ".env" -PathType Leaf)) {
        Fail "Missing .env file. Copy .env.example to .env and replace every demonstration value."
    }
    $entry = Get-Content -LiteralPath ".env" |
        Where-Object { $_ -match '^TOTP_MASTER_KEY=' } |
        Select-Object -Last 1
    if ($null -eq $entry -or $entry.Length -le "TOTP_MASTER_KEY=".Length) {
        Fail 'TOTP_MASTER_KEY is missing in .env. Run: $key = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)); Add-Content -LiteralPath .env -Value "TOTP_MASTER_KEY=$key"'
    }
    $value = $entry.Substring("TOTP_MASTER_KEY=".Length).Trim()
    try { $decoded = [Convert]::FromBase64String($value) }
    catch { Fail "TOTP_MASTER_KEY must be a Base64-encoded 32-byte key. Generate a new key as documented in docs/CONFIGURATION.md." }
    if ($decoded.Length -ne 32) {
        Fail "TOTP_MASTER_KEY must decode to exactly 32 bytes (AES-256)."
    }
}

function Assert-BedrockPort {
    $value = [Environment]::GetEnvironmentVariable("BEDROCK_PORT")
    if ([string]::IsNullOrWhiteSpace($value)) {
        $entry = Get-Content -LiteralPath ".env" |
            Where-Object { $_ -match '^\s*BEDROCK_PORT\s*=' } |
            Select-Object -Last 1
        $value = if ($null -eq $entry) { "19132" } else { ($entry -split '=', 2)[1].Trim().Trim('"', "'") }
    }
    $port = 0
    if (-not [int]::TryParse($value, [ref]$port) -or $port -lt 1 -or $port -gt 65535) {
        Fail "BEDROCK_PORT must be an integer between 1 and 65535 (received '$value')."
    }
}

function Sync-LanguageDirectory([string]$sourceDirectory, [string]$destinationDirectory) {
    if (-not (Test-Path -LiteralPath $sourceDirectory -PathType Container)) {
        Fail "Language source directory not found: $sourceDirectory"
    }
    $null = New-Item -ItemType Directory -Force -Path $destinationDirectory
    foreach ($source in Get-ChildItem -LiteralPath $sourceDirectory -Filter "*.yml" -File) {
        $destination = Join-Path $destinationDirectory $source.Name
        Copy-Item -LiteralPath $source.FullName -Destination $destination -Force
        if ((Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256).Hash -ne
                (Get-FileHash -LiteralPath $destination -Algorithm SHA256).Hash) {
            Fail "Language verification failed after copy: $destination"
        }
        Ok "$destination"
    }
}

# ── Lang-merge helpers ────────────────────────────────────────────────────────

function script:Find-SectionStart([string[]]$lines, [string]$section) {
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $l = $lines[$i]
        if ($l -eq "${section}:" -or $l.StartsWith("${section}: ") -or $l.StartsWith("${section}:`t")) { return $i }
    }
    return -1
}

function script:Find-SectionInsertPoint([string[]]$lines, [string]$section) {
    $start = Find-SectionStart $lines $section
    if ($start -eq -1) { return $lines.Count }
    $lastContent = $start
    for ($i = $start + 1; $i -lt $lines.Count; $i++) {
        if ($lines[$i].Length -eq 0) { continue }
        $c = $lines[$i][0]
        if ($c -ne ' ' -and $c -ne "`t" -and $c -ne '#') { break }
        if ($c -eq ' ' -or $c -eq "`t") { $lastContent = $i }
    }
    return $lastContent + 1
}

function script:Get-SectionBlock([string[]]$defLines, [string]$section) {
    $sStart = Find-SectionStart $defLines $section
    if ($sStart -eq -1) { return "" }
    $blockStart = $sStart
    for ($i = $sStart - 1; $i -ge 0; $i--) {
        if ($defLines[$i] -match '^#') { $blockStart = $i } else { break }
    }
    $end = $defLines.Count
    for ($i = $sStart + 1; $i -lt $defLines.Count; $i++) {
        $l = $defLines[$i]
        if ($l.Length -gt 0 -and $l[0] -ne ' ' -and $l[0] -ne "`t" -and $l[0] -ne '#') { $end = $i; break }
    }
    return ($defLines[$blockStart..($end - 1)] -join "`n")
}

function script:Get-SubKeyBlock([string[]]$defLines, [string]$section, [string]$subKey) {
    $sStart = Find-SectionStart $defLines $section
    if ($sStart -eq -1) { return "" }
    $sEnd = $defLines.Count
    for ($i = $sStart + 1; $i -lt $defLines.Count; $i++) {
        $l = $defLines[$i]
        if ($l.Length -gt 0 -and $l[0] -ne ' ' -and $l[0] -ne "`t" -and $l[0] -ne '#') { $sEnd = $i; break }
    }
    $keyPrefix = "  ${subKey}:"
    $keyLine = -1
    for ($i = $sStart + 1; $i -lt $sEnd; $i++) {
        $l = $defLines[$i]
        if ($l -eq $keyPrefix -or $l.StartsWith("${keyPrefix} ") -or $l.StartsWith("${keyPrefix}`t")) { $keyLine = $i; break }
    }
    if ($keyLine -eq -1) { return "" }
    $blockStart = $keyLine
    for ($i = $keyLine - 1; $i -gt $sStart; $i--) {
        if ($defLines[$i] -match '^\s*#') { $blockStart = $i } else { break }
    }
    $blockEnd = $keyLine + 1
    for ($i = $keyLine + 1; $i -lt $sEnd; $i++) {
        $l = $defLines[$i]
        if ([string]::IsNullOrWhiteSpace($l)) { break }
        $indent = if ($l -match '^(\s+)') { $Matches[1].Length } else { 0 }
        if ($indent -le 2) { break }
        $blockEnd = $i + 1
    }
    return ($defLines[$blockStart..($blockEnd - 1)] -join "`n")
}

function script:Get-YamlLeafKeys([string[]]$lines) {
    $keys = [System.Collections.Generic.HashSet[string]]::new()
    $sections = [System.Collections.Generic.HashSet[string]]::new()
    $section = $null
    foreach ($line in $lines) {
        if ($line -match '^ {4,}\S[^:]*:\s*\S') {
            throw "Nested YAML leaf detected; LangMerge refuses to ignore it silently: $line"
        }
        if     ($line -match '^(\w[\w\-]*):\s*$')   {
            $section = $Matches[1]
            if (-not $sections.Add($section)) {
                throw "Duplicate YAML section detected; LangMerge refuses ambiguous translations: $section"
            }
        }
        elseif ($line -match '^(\w[\w\-]*):\s+.')   { $section = $null }
        elseif ($line -match '^  (\w[\w\-]*):\s' -and $null -ne $section) {
            $fullKey = "${section}.$($Matches[1])"
            if (-not $keys.Add($fullKey)) {
                throw "Duplicate YAML key detected; LangMerge refuses ambiguous translations: $fullKey"
            }
        }
    }
    return $keys
}

function script:Get-YamlSections([string[]]$lines) {
    $sections = [System.Collections.Generic.HashSet[string]]::new()
    foreach ($line in $lines) {
        if ($line -match '^(\w[\w\-]*):\s*$') { [void]$sections.Add($Matches[1]) }
    }
    return $sections
}

function script:Merge-LangFile([string]$defaultText, [string]$diskPath) {
    $fname  = [System.IO.Path]::GetFileName($diskPath)
    $defRaw = $defaultText -replace "`r`n", "`n" -replace "`r", "`n"

    if (-not (Test-Path $diskPath)) {
        $null = New-Item -ItemType Directory -Force -Path ([System.IO.Path]::GetDirectoryName($diskPath))
        [System.IO.File]::WriteAllText($diskPath, $defRaw, [System.Text.Encoding]::UTF8)
        Ok "[LangMerge] $fname seeded from JAR defaults."
        return
    }

    $diskRaw = (Get-Content $diskPath -Raw -Encoding UTF8) -replace "`r`n", "`n" -replace "`r", "`n"
    $defLines  = $defRaw  -split "`n"
    $diskLines = [System.Collections.Generic.List[string]]::new(($diskRaw -split "`n"))

    $defLeafs  = Get-YamlLeafKeys $defLines
    $diskLeafs = Get-YamlLeafKeys $diskLines
    $diskSecs  = Get-YamlSections $diskLines

    $missing = @($defLeafs | Where-Object { -not $diskLeafs.Contains($_) })
    if ($missing.Count -eq 0) { return }
    Write-Host "    [LangMerge] ${fname}: inserting $($missing.Count) missing key(s)." -ForegroundColor Yellow

    $bySection = [System.Collections.Specialized.OrderedDictionary]::new()
    foreach ($key in $missing) {
        $sec = $key.Substring(0, $key.IndexOf('.'))
        if (-not $bySection.Contains($sec)) { $bySection[$sec] = [System.Collections.Generic.List[string]]::new() }
        $bySection[$sec].Add($key)
    }

    $insertPairs = [System.Collections.Generic.List[object]]::new()
    foreach ($sec in $bySection.Keys) {
        if (-not $diskSecs.Contains($sec)) {
            $block = Get-SectionBlock $defLines $sec
            if (-not $block) { continue }
            $bLines = [System.Collections.Generic.List[string]]::new()
            if ($diskLines.Count -gt 0 -and -not [string]::IsNullOrWhiteSpace($diskLines[$diskLines.Count - 1])) {
                $bLines.Add("")
            }
            $bLines.AddRange(($block -split "`n"))
            $insertPairs.Add([PSCustomObject]@{ At = $diskLines.Count; Lines = $bLines })
        } else {
            $insertAt = Find-SectionInsertPoint $diskLines.ToArray() $sec
            $bLines   = [System.Collections.Generic.List[string]]::new()
            foreach ($fullKey in $bySection[$sec]) {
                $subKey = $fullKey.Substring($fullKey.IndexOf('.') + 1)
                $text = Get-SubKeyBlock $defLines $sec $subKey
                if ($text) { $bLines.AddRange(($text -split "`n")) }
            }
            if ($bLines.Count -gt 0) {
                $insertPairs.Add([PSCustomObject]@{ At = $insertAt; Lines = $bLines })
            }
        }
    }

    foreach ($pair in @($insertPairs | Sort-Object At -Descending)) {
        $diskLines.InsertRange([Math]::Min($pair.At, $diskLines.Count), $pair.Lines)
    }

    [System.IO.File]::WriteAllText($diskPath, ($diskLines -join "`n"), [System.Text.Encoding]::UTF8)
    Ok "[LangMerge] ${fname} updated."
}

# ── 0. Prerequisites ──────────────────────────────────────────────────────────
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { Fail "docker not found on PATH." }
Assert-TotpMasterKey
Assert-BedrockPort
& docker info --format '{{.ServerVersion}}' *> $null
if ($LASTEXITCODE -ne 0) { Fail "Docker daemon is not available." }
& docker compose version *> $null
if ($LASTEXITCODE -ne 0) { Fail "docker compose is not available." }
& docker compose config --quiet
if ($LASTEXITCODE -ne 0) { Fail "docker-compose.yml or .env is invalid." }

# ── 1. Maven build ────────────────────────────────────────────────────────────
if (-not $OnlyImages) {
    Step "Building plugins (Maven)..."
    $mvnArgs = @("clean", "package", "--batch-mode", "--no-transfer-progress", "-T", "1C")
    if ($SkipTests) { $mvnArgs += "-DskipTests" }
    $previousJavaHome = $env:JAVA_HOME
    try {
        $env:JAVA_HOME = Resolve-DeployJavaHome
        & .\mvnw.cmd @mvnArgs
        if ($LASTEXITCODE -ne 0) { Fail "Maven build failed." }
    } finally {
        $env:JAVA_HOME = $previousJavaHome
    }
}

# ── 2. Distribute JARs ────────────────────────────────────────────────────────
Step "Distributing verified JARs..."

$null = New-Item -ItemType Directory -Force dockerfiles\plugins\lobby, dockerfiles\plugins\sheepwars, dockerfiles\plugins\fallenkingdoms, dockerfiles\plugins\velocity

function script:Resolve-BuiltArtifact([string]$module) {
    $matches = @(Get-ChildItem "$module\target\$module-*-all.jar" -File -ErrorAction SilentlyContinue)
    if ($matches.Count -ne 1) {
        Fail "Expected exactly one shaded artifact for ${module}, found $($matches.Count). Run a clean Maven build."
    }
    return $matches[0].FullName
}

$artifacts = @(
    [pscustomobject]@{ Source = Resolve-BuiltArtifact "tropicube-core"; Destinations = @("dockerfiles\plugins\lobby\tropicube-core.jar", "dockerfiles\plugins\sheepwars\tropicube-core.jar", "dockerfiles\plugins\fallenkingdoms\tropicube-core.jar"); Module = "tropicube-core"; InputModules = @("tropicube-core", "tropicube-language-api", "tropicube-docker-api") }
    [pscustomobject]@{ Source = Resolve-BuiltArtifact "tropicube-lobby"; Destinations = @("dockerfiles\plugins\lobby\tropicube-lobby.jar"); Module = "tropicube-lobby"; InputModules = @("tropicube-lobby", "tropicube-core", "tropicube-language-api", "tropicube-docker-api") }
    [pscustomobject]@{ Source = Resolve-BuiltArtifact "tropicube-sheepwars"; Destinations = @("dockerfiles\plugins\sheepwars\tropicube-sheepwars.jar"); Module = "tropicube-sheepwars"; InputModules = @("tropicube-sheepwars", "tropicube-core", "tropicube-language-api", "tropicube-docker-api") }
    [pscustomobject]@{ Source = Resolve-BuiltArtifact "tropicube-fallenkingdoms"; Destinations = @("dockerfiles\plugins\fallenkingdoms\tropicube-fallenkingdoms.jar"); Module = "tropicube-fallenkingdoms"; InputModules = @("tropicube-fallenkingdoms", "tropicube-core", "tropicube-language-api", "tropicube-docker-api") }
    [pscustomobject]@{ Source = Resolve-BuiltArtifact "tropicube-velocity"; Destinations = @("dockerfiles\plugins\velocity\tropicube-velocity.jar"); Module = "tropicube-velocity"; InputModules = @("tropicube-velocity", "tropicube-docker-api") }
)

foreach ($artifact in $artifacts) {
    if (-not (Test-Path $artifact.Source)) { Fail "Missing Maven artifact: $($artifact.Source)" }
    if ($OnlyImages) {
        $inputs = @()
        foreach ($inputModule in $artifact.InputModules) {
            $inputs += @(Get-ChildItem (Join-Path $inputModule "src") -Recurse -File -ErrorAction SilentlyContinue)
            $inputs += Get-Item (Join-Path $inputModule "pom.xml")
        }
        $inputs += Get-Item "pom.xml"
        $newestInput = $inputs | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
        if ($null -ne $newestInput -and $newestInput.LastWriteTimeUtc -gt (Get-Item $artifact.Source).LastWriteTimeUtc) {
            Fail "$($artifact.Source) is older than $($newestInput.FullName); run without -OnlyImages."
        }
    }
    foreach ($destination in $artifact.Destinations) {
        Copy-Item $artifact.Source $destination -Force
        if ((Get-FileHash $artifact.Source).Hash -ne (Get-FileHash $destination).Hash) {
            Fail "JAR verification failed after copy: $destination"
        }
        Ok $destination
    }
}

# Core declares HeadDatabase as a hard Paper dependency. Keep the third-party JAR
# outside Git, but distribute the operator-provided verified copy to every backend.
foreach ($pattern in @("HeadDatabase-*.jar")) {
    $matches = @(Get-ChildItem "dockerfiles\plugins\lobby\$pattern" -File -ErrorAction SilentlyContinue)
    if ($matches.Count -ne 1) {
        Fail "Expected exactly one $pattern in dockerfiles\plugins\lobby, found $($matches.Count)."
    }
    foreach ($backend in @("sheepwars", "fallenkingdoms")) {
        $destination = "dockerfiles\plugins\$backend\$($matches[0].Name)"
        Copy-Item $matches[0].FullName $destination -Force
        if ((Get-FileHash $matches[0].FullName).Hash -ne (Get-FileHash $destination).Hash) {
            Fail "Third-party JAR verification failed after copy: $destination"
        }
        Ok $destination
    }
}

# ── 2b. Synchronize language configuration ───────────────────────────────────
Step "Synchronizing language configuration..."

    # Remove stale double-nested languages\languages\ dir if present (deploy artifact)
    $staleDir = "dockerfiles\configs\TropicubeCore\languages\languages"
    if (Test-Path $staleDir) {
        Remove-Item $staleDir -Recurse -Force
        Ok "Removed stale $staleDir"
    }

    Add-Type -AssemblyName System.IO.Compression.FileSystem

    $coreZip = [System.IO.Compression.ZipFile]::OpenRead($artifacts[0].Source)
    try {
        foreach ($lang in @("fr", "en", "es", "de")) {
            $entry = $coreZip.GetEntry("languages/$lang.yml")
            if ($null -eq $entry) { continue }
            $reader      = [System.IO.StreamReader]::new($entry.Open(), [System.Text.Encoding]::UTF8)
            $defaultText = $reader.ReadToEnd()
            $reader.Dispose()
            Merge-LangFile $defaultText "dockerfiles\configs\TropicubeCore\languages\$lang.yml"
        }
    } finally {
        $coreZip.Dispose()
    }

    $velocityZip = [System.IO.Compression.ZipFile]::OpenRead($artifacts[3].Source)
    try {
        foreach ($lang in @("fr", "en", "es", "de")) {
            $entry = $velocityZip.GetEntry("languages/$lang.yml")
            if ($null -eq $entry) { continue }
            $reader      = [System.IO.StreamReader]::new($entry.Open(), [System.Text.Encoding]::UTF8)
            $defaultText = $reader.ReadToEnd()
            $reader.Dispose()
            Merge-LangFile $defaultText "dockerfiles\configs\TropicubeVelocity\languages\$lang.yml"
        }
    } finally {
        $velocityZip.Dispose()
    }

Sync-LanguageDirectory "tropicube-core\src\main\resources\languages" `
    "dockerfiles\configs\TropicubeCore\languages"
Sync-LanguageDirectory "tropicube-velocity\src\main\resources\languages" `
    "dockerfiles\configs\TropicubeVelocity\languages"

if ($ValidateOnly) {
    $elapsed = [math]::Round(((Get-Date) - $start).TotalSeconds, 1)
    Write-Host "`n==> Validation complete in ${elapsed}s; no image or container was changed." -ForegroundColor Green
    exit 0
}

# ── 3. Rebuild Docker images (parallel) ──────────────────────────────────────
Step "Building Docker images in parallel (lobby / sheepwars / fallenkingdoms / velocity)..."

$rootDir = $PWD.Path
$buildTag = (Get-Date).ToUniversalTime().ToString("yyyyMMdd-HHmmss")
$dockerBuilds = @(
    [pscustomobject]@{ Name = "lobby";     File = "Dockerfile.lobby";     Tag = "tropicube-lobby:latest" }
    [pscustomobject]@{ Name = "sheepwars"; File = "Dockerfile.sheepwars"; Tag = "tropicube-sheepwars:latest" }
    [pscustomobject]@{ Name = "fallenkingdoms"; File = "Dockerfile.fallenkingdoms"; Tag = "tropicube-fallenkingdoms:latest" }
    [pscustomobject]@{ Name = "velocity";  File = "Dockerfile.velocity";  Tag = "tropicube-velocity:latest" }
)

$jobs = $dockerBuilds | ForEach-Object {
    $b = $_
    Start-Job -WorkingDirectory $rootDir -ScriptBlock {
        $tag = $using:b.Tag
        $dockerfile = $using:b.File
        $buildName = $using:b.Name
        $tagSuffix = $using:buildTag
        $versionedTag = $tag.Replace(":latest", ":$tagSuffix")
        $output = & docker build --pull -f "dockerfiles/$dockerfile" -t $versionedTag . 2>&1
        [pscustomobject]@{
            Name     = $buildName
            Output   = ($output | Out-String)
            ExitCode = $LASTEXITCODE
        }
    }
}

$results = $jobs | Wait-Job | Receive-Job
$jobs | Remove-Job

$anyFailed = $false
foreach ($r in $results) {
    Write-Host "`n--- $($r.Name) ---" -ForegroundColor DarkGray
    Write-Host $r.Output
    if ($r.ExitCode -ne 0) {
        Write-Host "[ERROR] Docker build failed: $($r.Name)" -ForegroundColor Red
        $anyFailed = $true
    } else {
        Ok "Built tropicube-$($r.Name):$buildTag"
    }
}
if ($anyFailed) { exit 1 }

Step "Verifying and recording the candidate image lot..."
if (Get-Command python -ErrorAction SilentlyContinue) {
    & python -B tools/ops/tropicube_ops.py record-candidate $buildTag
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
    & py -3 -B tools/ops/tropicube_ops.py record-candidate $buildTag
} else {
    Fail "Python 3.11+ is required to verify the candidate image lot."
}
if ($LASTEXITCODE -ne 0) { Fail "Candidate runtime verification failed." }

if (-not $SkipRestart) {
    Step "Deploying verified images to the development stack..."
    foreach ($build in $dockerBuilds) {
        & docker tag "tropicube-$($build.Name):$buildTag" $build.Tag
        if ($LASTEXITCODE -ne 0) { Fail "Could not update $($build.Tag) from development lot $buildTag." }
    }
    & docker compose up -d --no-build --force-recreate --wait --wait-timeout 180 velocity
    if ($LASTEXITCODE -ne 0) { Fail "Development redeploy failed while recreating Velocity." }
    Ok "Development stack redeployed without maintenance or backup."
}
Write-Host "Verified image lot: $buildTag" -ForegroundColor Green
if ($SkipRestart) {
    Write-Host "-SkipRestart leaves the lot staged without changing live image tags."
    Write-Host "Activate it with tools/ops/tropicube_ops.py only for a production deployment."
}
