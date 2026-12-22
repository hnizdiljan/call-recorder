#Requires -Version 7
<#
Jednou založí podpisový klíč pro vydávané verze a uloží ho do tajných hodnot repozitáře na GitHubu.
Naváže ho na ladicí klíč z tohoto počítače, takže telefon s ladicí verzí půjde aktualizovat bez ztráty dat.
Když klíč už existuje, jen ho do repozitáře nahraje znovu.
Bez klíče a hesla už nikdo aplikaci neaktualizuje: obojí si uložte i mimo tento počítač a nikomu to nedávejte.
#>
[CmdletBinding()]
param(
    [string]$Repository = 'hnizdiljan/call-recorder',
    [string]$Name = 'Jan Hnízdil',
    [string]$Folder = "$HOME\.android",
    [string]$DebugKey = "$HOME\.android\debug.keystore",
    [securestring]$Password
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
# Profil PowerShellu může zapnout UTF-8 se značkou BOM; ta by se připsala před klíč i heslo a podpis by selhal.
$OutputEncoding = [Text.UTF8Encoding]::new($false)
$key = Join-Path $Folder 'call-recorder-release.jks'
$lineage = Join-Path $Folder 'call-recorder-release.lineage'
# Nový klíč by znemožnil aktualizace, proto se stávající nikdy nepřepisuje.
$exists = Test-Path $key

if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr" }
$keytool = "$env:JAVA_HOME\bin\keytool.exe"
$apksigner = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools\*\apksigner.bat" | Sort-Object { [version]($_.Directory.Name -replace '-.*') } | Select-Object -Last 1
if (-not (Test-Path $keytool) -or -not $apksigner) { throw 'Chybí Android Studio nebo Android SDK Build-Tools.' }
gh auth status --hostname github.com *> $null

if (-not $Password) {
    $Password = Read-Host ($exists ? 'Heslo ke klíči' : 'Nové heslo ke klíči (aspoň 12 znaků)') -AsSecureString
    if (-not $exists) {
        $again = Read-Host 'Heslo ještě jednou' -AsSecureString
        if (($Password | ConvertFrom-SecureString -AsPlainText) -cne ($again | ConvertFrom-SecureString -AsPlainText)) { throw 'Hesla se liší.' }
    }
}
# Heslo jde nástrojům proměnnou prostředí, v příkazové řádce by bylo vidět.
$env:SIGNING_PASSWORD = $Password | ConvertFrom-SecureString -AsPlainText
$env:DEBUG_PASSWORD = 'android'
try {
    if ($env:SIGNING_PASSWORD -notmatch '^[!-~]{12,}$') { throw 'Heslo musí mít aspoň 12 znaků, bez mezer a bez diakritiky.' }
    if (-not $exists) {
        & $keytool -genkeypair -keystore $key -storetype PKCS12 -alias release -keyalg RSA -keysize 4096 -validity 18250 -dname "CN=$Name" -storepass:env SIGNING_PASSWORD
    }
    # Ověří heslo dřív, než se cokoli nahraje.
    $sha1 = (& $keytool -list -v -keystore $key -alias release -storepass:env SIGNING_PASSWORD | Select-String 'SHA1:\s*(\S+)').Matches[0].Groups[1].Value
    if (-not (Test-Path $lineage) -and (Test-Path $DebugKey)) {
        & $apksigner rotate --out $lineage --old-signer --ks $DebugKey --ks-pass env:DEBUG_PASSWORD --new-signer --ks $key --ks-pass env:SIGNING_PASSWORD
    }
    $hasLineage = Test-Path $lineage
    [Convert]::ToBase64String([IO.File]::ReadAllBytes($key)) | gh secret set SIGNING_KEYSTORE --repo $Repository
    if ($hasLineage) { [Convert]::ToBase64String([IO.File]::ReadAllBytes($lineage)) | gh secret set SIGNING_LINEAGE --repo $Repository }
    $env:SIGNING_PASSWORD | gh secret set SIGNING_PASSWORD --repo $Repository
} finally {
    Remove-Item Env:SIGNING_PASSWORD, Env:DEBUG_PASSWORD
}
Write-Host "`nHotovo. Zálohujte si soubor $key a heslo k němu."
if ($hasLineage) { Write-Host "Zálohujte i $lineage." }
Write-Host "Otisk SHA-1 pro klienta v Google Cloud (docs/google-disk.md, krok 4):`n$sha1"
