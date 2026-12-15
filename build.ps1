param(
    [switch]$SkipFrontend,
    [switch]$CompileOnly
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Root

$OutClasses = Join-Path $Root "out\classes"
$OutJarDir = Join-Path $Root "out\artifacts\gsl5_jar"
$OutJar = Join-Path $OutJarDir "gsl5.jar"
$BaseJar = Join-Path $Root "bin\gsl5.jar"
$WebUiDir = Join-Path $Root "web-ui"
$WebDistTarget = Join-Path $Root "src\data\web"

# 1. Build Vue 3 frontend if web-ui/package.json exists
if (-not $SkipFrontend -and (Test-Path (Join-Path $WebUiDir "package.json"))) {
    Write-Host "[1/4] Building web-ui frontend..."
    Push-Location $WebUiDir
    try {
        if (-not (Test-Path (Join-Path $WebUiDir "node_modules"))) {
            npm install
            if ($LASTEXITCODE -ne 0) { throw "npm install failed" }
        }
        npm run build
        if ($LASTEXITCODE -ne 0) { throw "npm run build failed" }
    } finally {
        Pop-Location
    }
}

# 2. Collect classpath & source files
Write-Host "[2/4] Collecting Java sources and classpath..."
$LibJars = Get-ChildItem -Path (Join-Path $Root "lib") -Filter "*.jar" | ForEach-Object { $_.FullName }
$BinJars = @($BaseJar)
foreach ($bj in @("kotlin-stdlib-1.9.10.jar", "okhttp-4.11.0.jar", "okio-jvm-3.9.0.jar")) {
    $p = Join-Path $Root "bin\$bj"
    if (Test-Path $p) { $BinJars += $p }
}
$ClassPath = ($LibJars + $BinJars) -join ";"

$GbkRelPaths = @(
    "src\core\shellprocessor\jspescapes\ChooseEscapes.java",
    "src\core\ui\component\ShellRSFilePanel.java",
    "src\shells\plugins\csharp\OaTools.java",
    "src\shells\plugins\generic\ISECUREController.java",
    "src\shells\plugins\generic\Useradd.java",
    "src\shells\plugins\java\ClassLoader.java",
    "src\shells\plugins\java\OaTools.java"
)
$GbkSet = New-Object System.Collections.Generic.HashSet[string]([System.StringComparer]::OrdinalIgnoreCase)
$GbkFiles = @()
foreach ($rel in $GbkRelPaths) {
    $abs = Join-Path $Root $rel
    if (Test-Path $abs) {
        $GbkSet.Add($abs) | Out-Null
        $GbkFiles += $abs
    }
}

$AllJava = Get-ChildItem -Path (Join-Path $Root "src") -Recurse -Filter "*.java" |
    Where-Object { $_.FullName -notmatch '\\(assets|targetsrc|payloadsrc|inlinesrc)\\' } |
    ForEach-Object { $_.FullName }

$Utf8Files = $AllJava | Where-Object { -not $GbkSet.Contains($_) }

if (Test-Path $OutClasses) { Remove-Item -Recurse -Force $OutClasses }
New-Item -ItemType Directory -Force -Path $OutClasses | Out-Null

# 3. Compile GBK legacy files first, then all UTF-8 files
Write-Host "[3/4] Compiling Java sources (GBK=$($GbkFiles.Count), UTF8=$($Utf8Files.Count))..."
$TmpBuild = Join-Path $Root "tmp\build_lists"
New-Item -ItemType Directory -Force -Path $TmpBuild | Out-Null
$GbkArgFile = Join-Path $TmpBuild "gbk_sources.txt"
$Utf8ArgFile = Join-Path $TmpBuild "utf8_sources.txt"

[System.IO.File]::WriteAllLines($GbkArgFile, $GbkFiles, (New-Object System.Text.UTF8Encoding $false))
[System.IO.File]::WriteAllLines($Utf8ArgFile, $Utf8Files, (New-Object System.Text.UTF8Encoding $false))

$EmptySrc = Join-Path $TmpBuild "empty"
New-Item -ItemType Directory -Force -Path $EmptySrc | Out-Null

if ($GbkFiles.Count -gt 0) {
    & javac -source 1.8 -target 1.8 -encoding GBK -Xlint:none -cp "$ClassPath" -d "$OutClasses" "@$GbkArgFile"
    if ($LASTEXITCODE -ne 0) { throw "GBK javac pass failed" }
}

if ($Utf8Files.Count -gt 0) {
    & javac -source 1.8 -target 1.8 -encoding UTF-8 -Xlint:none -sourcepath "$EmptySrc" -implicit:none -cp "$OutClasses;$ClassPath" -d "$OutClasses" "@$Utf8ArgFile"
    if ($LASTEXITCODE -ne 0) { throw "UTF-8 javac pass failed" }
}

if ($CompileOnly) {
    Write-Host "[OK] CompileOnly succeeded -> $OutClasses"
    exit 0
}

# 4. Package Fat JAR (overlay out/classes + resources + new libs onto base bin/gsl5.jar)
Write-Host "[4/4] Packaging Fat JAR -> $OutJar"
New-Item -ItemType Directory -Force -Path $OutJarDir | Out-Null
$TempJar = "$OutJar.tmp"
if (Test-Path $TempJar) { Remove-Item -Force $TempJar }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$Added = New-Object System.Collections.Generic.HashSet[string]([System.StringComparer]::Ordinal)
$OutStream = [System.IO.File]::Create($TempJar)
$OutZip = New-Object System.IO.Compression.ZipArchive($OutStream, [System.IO.Compression.ZipArchiveMode]::Create, $false)

function Add-FileEntry($zip, $addedSet, [string]$entryName, [string]$filePath) {
    $norm = $entryName.Replace('\', '/').TrimStart('/')
    if ([string]::IsNullOrEmpty($norm) -or -not $addedSet.Add($norm)) { return }
    $entry = $zip.CreateEntry($norm, [System.IO.Compression.CompressionLevel]::Optimal)
    $inFs = [System.IO.File]::OpenRead($filePath)
    try {
        $es = $entry.Open()
        try { $inFs.CopyTo($es) } finally { $es.Dispose() }
    } finally {
        $inFs.Dispose()
    }
}

function Copy-DirIntoZip($zip, $addedSet, [string]$dirPath, [string]$prefix) {
    if (-not (Test-Path $dirPath)) { return }
    $baseLen = (Resolve-Path $dirPath).Path.Length
    Get-ChildItem -Path $dirPath -Recurse -File | ForEach-Object {
        $rel = $_.FullName.Substring($baseLen).TrimStart('\', '/').Replace('\', '/')
        if ($prefix.StartsWith("shells/") -and $rel.StartsWith("asm/")) { return }
        if ($prefix.StartsWith("shells/") -and $rel.EndsWith(".java")) { return }
        $target = if ([string]::IsNullOrEmpty($prefix)) { $rel } else { "$prefix/$rel" }
        Add-FileEntry $zip $addedSet $target $_.FullName
    }
}

function Copy-JarIntoZip($zip, $addedSet, [string]$jarPath, [bool]$skipWebData) {
    if (-not (Test-Path $jarPath)) { return }
    $inZip = [System.IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        foreach ($e in $inZip.Entries) {
            $name = $e.FullName
            if ($name.EndsWith("/")) { continue }
            if ($name -eq "META-INF/MANIFEST.MF") { continue }
            if ($name -match '^META-INF/.*\.(SF|DSA|RSA)$') { continue }
            if ($skipWebData -and $name.StartsWith("data/web/")) { continue }
            if (-not $addedSet.Add($name)) { continue }
            $destEntry = $zip.CreateEntry($name, [System.IO.Compression.CompressionLevel]::Optimal)
            $srcStream = $e.Open()
            try {
                $dstStream = $destEntry.Open()
                try { $srcStream.CopyTo($dstStream) } finally { $dstStream.Dispose() }
            } finally {
                $srcStream.Dispose()
            }
        }
    } finally {
        $inZip.Dispose()
    }
}

try {
    $manifestPath = Join-Path $Root "src\data\META-INF\MANIFEST.MF"
    if (Test-Path $manifestPath) {
        Add-FileEntry $OutZip $Added "META-INF/MANIFEST.MF" $manifestPath
    }
    Copy-DirIntoZip $OutZip $Added $OutClasses ""
    if (Test-Path $WebDistTarget) {
        Copy-DirIntoZip $OutZip $Added $WebDistTarget "data/web"
    }
    Copy-DirIntoZip $OutZip $Added (Join-Path $Root "src\data") "data"
    Copy-DirIntoZip $OutZip $Added (Join-Path $Root "profile") "data/profile"
    # Copy plugin assets from src
    Get-ChildItem -Path (Join-Path $Root "src\shells") -Recurse -Directory -Filter "assets" | ForEach-Object {
        $relPrefix = $_.FullName.Substring((Resolve-Path (Join-Path $Root "src")).Path.Length).TrimStart('\', '/').Replace('\', '/')
        Copy-DirIntoZip $OutZip $Added $_.FullName $relPrefix
    }
    foreach ($jar in $LibJars) {
        Copy-JarIntoZip $OutZip $Added $jar $false
    }
    Copy-JarIntoZip $OutZip $Added $BaseJar $true
} finally {
    $OutZip.Dispose()
}

if (Test-Path $OutJar) { Remove-Item -Force $OutJar }
Move-Item -Force $TempJar $OutJar
Remove-Item -Recurse -Force $TmpBuild -ErrorAction SilentlyContinue
Write-Host "[OK] Built Fat JAR: $OutJar ($((Get-Item $OutJar).Length) bytes)"
