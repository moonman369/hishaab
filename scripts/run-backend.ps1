. "$PSScriptRoot\_common.ps1"
Use-Jdk
& "$PSScriptRoot\db-up.ps1"
Push-Location (Join-Path $Root 'hishaab-backend')   # mvnw lives in the backend module
try {
    .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
} finally {
    Pop-Location
}
