#Requires -Version 7
<#
Založí (nebo srovná) Azure prostředky pro Call Recorder. Jde spustit opakovaně.
Použití: ./infra/provision.ps1 -Subscription '<název nebo ID předplatného>'
Klíč skript nevypisuje. Vše smaže: az group delete -n rg-call-recorder --subscription <předplatné>
Nové založení hned po smazání chce nejdřív: az cognitiveservices account purge -l swedencentral -g rg-call-recorder -n <název>
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Subscription,
    [string]$ResourceGroup = 'rg-call-recorder',
    [string]$Location = 'swedencentral',
    [string]$Model = 'gpt-6.2-sol',
    [string]$ModelVersion = '2026-11-17',
    [string]$Sku = 'DataZoneStandard',
    [int]$CapacityKTpm = 50
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$api = '2026-11-01'

$sub = az account show --subscription $Subscription --query id -o tsv
# Název musí být celosvětově jedinečný; přípona z předplatného ho drží stálý při opakování.
$hash = [Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes("$sub/$ResourceGroup"))
$name = 'aif-call-recorder-' + [Convert]::ToHexString($hash).Substring(0, 6).ToLowerInvariant()
$accountUrl = "https://management.azure.com/subscriptions/$sub/resourceGroups/$ResourceGroup/providers/Microsoft.CognitiveServices/accounts/$name"

function Set-AzureResource([string]$Url, [hashtable]$Body) {
    $file = New-TemporaryFile
    try {
        $Body | ConvertTo-Json -Depth 10 | Set-Content $file
        az rest --method put --url "${Url}?api-version=$api" --body "@$file" -o none
    } finally { Remove-Item $file }
    do {
        Start-Sleep -Seconds 3
        $state = az rest --method get --url "${Url}?api-version=$api" --query properties.provisioningState -o tsv
    } while ($state -in 'Accepted', 'Creating', 'Updating', 'Moving')
    if ($state -ne 'Succeeded') { throw "$Url skončil ve stavu $state" }
}

Write-Host "Resource group $ResourceGroup ($Location)"
az group create -n $ResourceGroup -l $Location --subscription $sub --tags app=call-recorder -o none

Write-Host "Foundry $name"
Set-AzureResource $accountUrl @{
    kind       = 'AIServices'
    location   = $Location
    sku        = @{ name = 'S0' }
    identity   = @{ type = 'SystemAssigned' }
    tags       = @{ app = 'call-recorder' }
    properties = @{ customSubDomainName = $name; allowProjectManagement = $true; publicNetworkAccess = 'Enabled' }
}

Write-Host 'Projekt call-recorder'
Set-AzureResource "$accountUrl/projects/call-recorder" @{
    location = $Location; identity = @{ type = 'SystemAssigned' }; properties = @{ displayName = 'Call Recorder' }
}

Write-Host "Model $Model ($ModelVersion, $Sku)"
Set-AzureResource "$accountUrl/deployments/$Model" @{
    sku        = @{ name = $Sku; capacity = $CapacityKTpm }
    properties = @{
        model                = @{ format = 'OpenAI'; name = $Model; version = $ModelVersion }
        versionUpgradeOption = 'OnceCurrentVersionExpired'
    }
}

[pscustomobject]@{
    ResourceGroup = $ResourceGroup
    Account       = $name
    Endpoint      = "https://$name.cognitiveservices.azure.com"
    Deployment    = $Model
}
