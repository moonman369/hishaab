. "$PSScriptRoot\_common.ps1"
Invoke-Compose up -d --wait postgres
Write-Host "Postgres ready on localhost:$(Get-EnvOr 'HISHAAB_DB_PORT' '5432')"
