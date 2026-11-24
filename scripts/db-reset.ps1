. "$PSScriptRoot\_common.ps1"
$ok = Read-Host "This deletes ALL local DB data. Type 'yes' to continue"
if ($ok -ne 'yes') { Write-Host 'Cancelled.'; exit 1 }
Invoke-Compose down -v
Invoke-Compose up -d --wait postgres
