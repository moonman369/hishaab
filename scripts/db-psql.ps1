. "$PSScriptRoot\_common.ps1"
Invoke-Compose exec postgres psql -U (Get-EnvOr 'HISHAAB_DB_USER' 'hishaab') -d (Get-EnvOr 'HISHAAB_DB_NAME' 'hishaab')
