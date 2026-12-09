param(
    [ValidateSet("standalone", "mysql")]
    [string]$Mode = "standalone"
)

$ErrorActionPreference = "Stop"
$ProjectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $ProjectDir

Write-Host "===================================================" -ForegroundColor Cyan
Write-Host "  SafeLocality One-Click Launcher ($Mode mode)" -ForegroundColor Cyan
Write-Host "===================================================" -ForegroundColor Cyan

function Refresh-SessionPath {
    $machinePath = [Environment]::GetEnvironmentVariable("Path", "Machine")
    $userPath = [Environment]::GetEnvironmentVariable("Path", "User")
    $env:Path = "$machinePath;$userPath"
}

function Ensure-Tool {
    param(
        [string]$CommandName,
        [string]$WingetId,
        [string]$DisplayName,
        [bool]$Required
    )
    if (Get-Command $CommandName -ErrorAction SilentlyContinue) {
        return $true
    }
    Write-Host "[!] $DisplayName ('$CommandName') not found." -ForegroundColor Yellow
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        Write-Host "[*] Attempting to install $DisplayName via winget ($WingetId)..." -ForegroundColor Cyan
        & winget install --id $WingetId -e --accept-package-agreements --accept-source-agreements --silent
        Refresh-SessionPath
        if (Get-Command $CommandName -ErrorAction SilentlyContinue) {
            Write-Host "[OK] $DisplayName installed successfully." -ForegroundColor Green
            return $true
        }
    } else {
        Write-Host "[!] winget is unavailable on this Windows system." -ForegroundColor Yellow
    }

    if ($Required) {
        Write-Host "[ERROR] $DisplayName is required. Please install it manually and re-run this script." -ForegroundColor Red
        return $false
    } else {
        Write-Host "[WARN] Continuing without optional tool: $DisplayName." -ForegroundColor Yellow
        return $false
    }
}

# 1. Check / install prerequisites (Java 17+, Maven, Git)
$hasJava = Ensure-Tool -CommandName "java" -WingetId "EclipseAdoptium.Temurin.17.JDK" -DisplayName "Java 17+" -Required $true
$hasMvn = Ensure-Tool -CommandName "mvn" -WingetId "Apache.Maven" -DisplayName "Apache Maven" -Required $false
$null = Ensure-Tool -CommandName "git" -WingetId "Git.Git" -DisplayName "Git" -Required $false

if (-not $hasJava) {
    exit 1
}

# 2. Ensure .env exists (created from blank .env.example template if missing)
$envFile = Join-Path $ProjectDir ".env"
$envExample = Join-Path $ProjectDir ".env.example"
if (-not (Test-Path $envFile) -and (Test-Path $envExample)) {
    Copy-Item $envExample $envFile
    Write-Host "[*] Created .env from .env.example (optional API keys can be pasted inside .env)." -ForegroundColor Green
}

# 3. Load .env cleanly (handles spaces around '=', inline spaces, single/double quotes, comments)
if (Test-Path $envFile) {
    Write-Host "[*] Loading environment variables from .env..." -ForegroundColor Cyan
    Get-Content $envFile -Encoding UTF8 | ForEach-Object {
        $line = $_.Trim()
        if ([string]::IsNullOrWhiteSpace($line) -or $line.StartsWith("#")) {
            return
        }
        if ($line.StartsWith("export ")) {
            $line = $line.Substring(7).Trim()
        }
        $eqIdx = $line.IndexOf("=")
        if ($eqIdx -lt 1) {
            return
        }
        $key = $line.Substring(0, $eqIdx).Trim()
        $val = $line.Substring($eqIdx + 1).Trim()
        if (($val.StartsWith('"') -and $val.EndsWith('"') -and $val.Length -ge 2) -or
            ($val.StartsWith("'") -and $val.EndsWith("'") -and $val.Length -ge 2)) {
            $val = $val.Substring(1, $val.Length - 2)
        }
        [Environment]::SetEnvironmentVariable($key, $val, "Process")
    }
}

# 4. Build JAR if missing or if src/ or pom.xml changed after last build
$jarPath = Join-Path $ProjectDir "target\safelocality-1.0.0.jar"
$needsBuild = -not (Test-Path $jarPath)
if (-not $needsBuild) {
    $jarTime = (Get-Item $jarPath).LastWriteTimeUtc
    $pomTime = (Get-Item (Join-Path $ProjectDir "pom.xml")).LastWriteTimeUtc
    $newerSrc = Get-ChildItem -Path (Join-Path $ProjectDir "src") -Recurse -File |
        Where-Object { $_.LastWriteTimeUtc -gt $jarTime } |
        Select-Object -First 1
    if ($pomTime -gt $jarTime -or $null -ne $newerSrc) {
        $needsBuild = $true
    }
}

if ($needsBuild) {
    if (-not $hasMvn) {
        Write-Host "[ERROR] JAR needs building, but Maven ('mvn') is not installed. Please install Apache Maven and re-run." -ForegroundColor Red
        exit 1
    }
    Write-Host "[*] Building SafeLocality JAR (mvn package)..." -ForegroundColor Cyan
    & mvn package
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[ERROR] Maven build failed." -ForegroundColor Red
        exit 1
    }
} else {
    Write-Host "[OK] Existing JAR is up to date." -ForegroundColor Green
}

# 5. Start server and wait until http://localhost:<port> responds before opening browser
$port = if ($env:PORT) { $env:PORT } else { "8080" }
$healthUrl = "http://localhost:$port/api/config/public"
$appUrl = "http://localhost:$port"

$quotedJar = "`"$jarPath`""
$argParts = @()
if ($Mode -eq "standalone") {
    $argParts += "-Dspring.profiles.active=standalone"
}
if ($env:PORT) {
    $argParts += "-Dserver.port=$port"
}
$argParts += "-jar"
$argParts += $quotedJar
$argString = $argParts -join " "

Write-Host "[*] Starting SafeLocality server on $appUrl ..." -ForegroundColor Cyan
$proc = Start-Process -FilePath "java" -ArgumentList $argString -WorkingDirectory $ProjectDir -NoNewWindow -PassThru

$ready = $false
for ($i = 0; $i -lt 45; $i++) {
    if ($proc.HasExited) {
        Write-Host "[ERROR] Server exited unexpectedly with code $($proc.ExitCode)." -ForegroundColor Red
        exit $proc.ExitCode
    }
    try {
        $null = Invoke-RestMethod -Uri $healthUrl -TimeoutSec 2
        $ready = $true
        break
    } catch {
        Start-Sleep -Seconds 1
    }
}

if ($ready) {
    Write-Host "[OK] SafeLocality is live at $appUrl" -ForegroundColor Green
    Start-Process $appUrl
} else {
    Write-Host "[WARN] Server is still starting; open $appUrl in your browser shortly." -ForegroundColor Yellow
}

Write-Host "Press Ctrl+C or close this window to stop SafeLocality." -ForegroundColor DarkGray
Wait-Process -Id $proc.Id