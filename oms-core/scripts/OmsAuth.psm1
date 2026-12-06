# Bearer tokens for the scripts that call oms-core's API (SPEC-0097). oms-core needs a JWT from the
# development identity provider (the compose service keycloak, http://localhost:8180, realm oms).
# The scripts sign in as the confidential client oms-dev-tools with the client-credentials grant.
#
#   Import-Module "$PSScriptRoot\OmsAuth.psm1" -Force
#   Invoke-RestMethod -Uri http://localhost:8090/api/query/search -Headers (Get-OmsAuthHeader)
#
# The secret comes from OMS_DEV_TOOLS_CLIENT_SECRET, else the compose stack's dev default.

$script:Token = $null
$script:RenewAt = [DateTime]::MinValue

function Get-OmsToken {
    param(
        [string]$TokenUri = $(if ($env:OMS_TOKEN_URI) { $env:OMS_TOKEN_URI } else { 'http://localhost:8180/realms/oms/protocol/openid-connect/token' }),
        [string]$ClientId = $(if ($env:OMS_DEV_TOOLS_CLIENT_ID) { $env:OMS_DEV_TOOLS_CLIENT_ID } else { 'oms-dev-tools' }),
        [string]$ClientSecret = $(if ($env:OMS_DEV_TOOLS_CLIENT_SECRET) { $env:OMS_DEV_TOOLS_CLIENT_SECRET } else { 'dev-tools-secret' }),
        # The identity provider takes 20-30 s to start: keep trying this long.
        [int]$WaitSeconds = 120
    )
    if ($script:Token -and (Get-Date) -lt $script:RenewAt) { return $script:Token }
    $basic = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("${ClientId}:${ClientSecret}"))
    $deadline = (Get-Date).AddSeconds($WaitSeconds)
    while ($true) {
        try {
            $response = Invoke-RestMethod -Method Post -Uri $TokenUri -Headers @{ Authorization = "Basic $basic" } `
                -ContentType 'application/x-www-form-urlencoded' -Body 'grant_type=client_credentials' -TimeoutSec 10 -ErrorAction Stop
            $script:Token = $response.access_token
            # Renew 30 s before it expires.
            $script:RenewAt = (Get-Date).AddSeconds([Math]::Max(0, [int]$response.expires_in - 30))
            return $script:Token
        } catch {
            if ((Get-Date) -ge $deadline) {
                throw "No token from $TokenUri as ${ClientId}: $($_.Exception.Message) (is it up: docker compose up -d keycloak?)"
            }
            Start-Sleep -Seconds 3
        }
    }
}

function Get-OmsAuthHeader {
    param([hashtable]$Extra = @{})
    $headers = @{ Authorization = "Bearer $(Get-OmsToken)" }
    foreach ($key in $Extra.Keys) { $headers[$key] = $Extra[$key] }
    return $headers
}

Export-ModuleMember -Function Get-OmsToken, Get-OmsAuthHeader
