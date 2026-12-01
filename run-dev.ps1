# Starts the backend for local development with the variables from .env.
# Usage (from this folder, in the VS Code terminal):  .\run-dev.ps1
# Stop with Ctrl+C.

$envFile = Join-Path $PSScriptRoot ".env"
if (-not (Test-Path $envFile)) {
    Write-Error ".env not found next to run-dev.ps1"
    exit 1
}

Get-Content $envFile | ForEach-Object {
    $line = $_.Trim()
    if ($line -eq "" -or $line.StartsWith("#")) { return }
    $idx = $line.IndexOf("=")
    if ($idx -lt 1) { return }
    $name = $line.Substring(0, $idx).Trim()
    $value = $line.Substring($idx + 1).Trim()
    if (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'"))) {
        $value = $value.Substring(1, $value.Length - 2)
    }
    [Environment]::SetEnvironmentVariable($name, $value, "Process")
}

Set-Location $PSScriptRoot

# Wait for the database host to resolve (it fails with UnknownHostException while the internet is down)
$dbUrl = $env:DB_URL
if (-not $dbUrl) { $dbUrl = $env:SPRING_DATASOURCE_URL }
if ($dbUrl -match '//([^:/?]+)') {
    $dbHost = $Matches[1]
    for ($i = 1; $i -le 30; $i++) {
        try { Resolve-DnsName $dbHost -ErrorAction Stop | Out-Null; break }
        catch {
            if ($i -eq 30) { Write-Error "Database host $dbHost is unreachable. Check your internet connection."; exit 1 }
            Write-Host "Waiting for network: cannot resolve $dbHost (attempt $i/30) ..." -ForegroundColor Yellow
            Start-Sleep -Seconds 5
        }
    }
}

Write-Host "Loaded .env - starting backend on port $($env:SERVER_PORT) ..." -ForegroundColor Cyan
mvn spring-boot:run
