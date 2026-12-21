#Requires -Version 7
<#
Přenese připojení k Azure do aplikace v telefonu připojeném přes adb.
Klíč se nevypisuje ani nepředává v příkazové řádce; aplikace ho hned zašifruje a soubor smaže.
Funguje jen s ladicí verzí aplikace. Jinak zadejte adresu a klíč v Nastavení ručně.
#>
[CmdletBinding()]
param(
    [string]$Device,
    [Parameter(Mandatory)][string]$Subscription,
    [string]$ResourceGroup = 'rg-call-recorder',
    [string]$Deployment = 'gpt-6.2-sol'
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
# Bez neviditelné značky na začátku dat (BOM), kterou PowerShell jinak přidá.
$OutputEncoding = [Text.UTF8Encoding]::new($false)
$package = 'cz.hnizdil.callrecorder'
$adb = (Get-Command adb -ErrorAction SilentlyContinue)?.Source ?? "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
if (-not $Device) {
    $devices = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' } | ForEach-Object { ($_ -split '\t')[0] })
    if ($devices.Count -ne 1) { throw "Očekávám jeden připojený telefon, nalezeno: $($devices.Count). Použijte -Device." }
    $Device = $devices[0]
}
$account = az cognitiveservices account list -g $ResourceGroup --subscription $Subscription --query '[0].name' -o tsv
if (-not $account) { throw "V $ResourceGroup není Azure prostředek. Spusťte nejdřív provision.ps1." }
$key = az cognitiveservices account keys list -n $account -g $ResourceGroup --subscription $Subscription --query key1 -o tsv
if (-not $key) { throw 'Klíč se nepodařilo načíst.' }

$result = ''
try {
    @{ endpoint = "https://$account.cognitiveservices.azure.com"; key = $key; deployment = $Deployment } | ConvertTo-Json -Compress |
        & $adb -s $Device shell "run-as $package sh -c 'umask 077; rm -f files/azure.result; cat > files/azure.json'"
    # Starší PowerShell chybu programu sám nehlásí.
    if ($LASTEXITCODE -ne 0) { throw 'Zápis do telefonu selhal.' }
    & $adb -s $Device shell am start -n "$package/.MainActivity" | Out-Null

    foreach ($i in 1..20) {
        Start-Sleep -Milliseconds 500
        $result = "$(& $adb -s $Device shell "run-as $package sh -c 'cat files/azure.result 2>/dev/null || true'")".Trim()
        if ($result) { break }
    }
} finally {
    try { & $adb -s $Device shell "run-as $package rm -f files/azure.json files/azure.result" 2>$null | Out-Null } catch {}
}
switch ($result) {
    'ok' { Write-Host "Hotovo, aplikace uložila připojení k $account." }
    'chyba' { throw 'Aplikace připojení odmítla.' }
    default { throw 'Aplikace připojení nepřevzala. Odemkněte telefon a spusťte skript znovu.' }
}
