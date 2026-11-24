$ErrorActionPreference = 'Stop'
$Root        = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$ComposeFile = Join-Path $Root 'infra\docker-compose.local.yml'
$EnvFile     = Join-Path $Root '.env'

# Load .env into this session's environment (Compose and Spring both read it from here)
if (Test-Path $EnvFile) {
    foreach ($line in Get-Content $EnvFile) {
        $t = $line.Trim()
        if ($t -and -not $t.StartsWith('#') -and $t.Contains('=')) {
            $k, $v = $t.Split('=', 2)
            [Environment]::SetEnvironmentVariable($k.Trim(), $v.Trim(), 'Process')
        }
    }
}

function Get-EnvOr([string]$Name, [string]$Default) {
    $v = [Environment]::GetEnvironmentVariable($Name)
    if ([string]::IsNullOrEmpty($v)) { $Default } else { $v }
}

# Maven needs JAVA_HOME = a real JDK 25 folder (with bin\java.exe and bin\javac.exe). Terminals can inherit a stale
# value (e.g. Oracle's ...\Java\javapath, which only holds launchers), so pick the first one that works:
# this session (incl. JAVA_HOME from .env) -> your user setting -> the machine setting -> newest C:\Program Files\Java\jdk-*.
function Use-Jdk {
    $isJdk = { param($p) $p -and (Test-Path (Join-Path $p 'bin\java.exe')) -and (Test-Path (Join-Path $p 'bin\javac.exe')) }
    $candidates = @(
        $env:JAVA_HOME,
        [Environment]::GetEnvironmentVariable('JAVA_HOME', 'User'),
        [Environment]::GetEnvironmentVariable('JAVA_HOME', 'Machine')
    ) + @(Get-ChildItem 'C:\Program Files\Java' -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending | ForEach-Object { $_.FullName })
    foreach ($c in $candidates) {
        if (& $isJdk $c) {
            $jdk = $c.TrimEnd('\')
            if ($env:JAVA_HOME -ne $jdk) { Write-Host "JAVA_HOME was '$env:JAVA_HOME' (not a JDK); using $jdk" }
            $env:JAVA_HOME = $jdk
            $env:Path = (Join-Path $jdk 'bin') + ';' + $env:Path
            return
        }
    }
    throw "No JDK found. Install JDK 25 or set JAVA_HOME=<jdk folder> in .env"
}

function Invoke-Compose {
    docker compose -f $ComposeFile @args
    if ($LASTEXITCODE -ne 0) { throw "docker compose failed (exit $LASTEXITCODE)" }
}
