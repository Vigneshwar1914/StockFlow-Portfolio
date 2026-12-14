[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter(Mandatory = $true)] [uri] $ApiBaseUri,
    [switch] $Apply,
    [string] $TargetBackupPath,
    [switch] $VerificationOnly,
    [string] $VerificationIdentityPath
)

$provisioner = Join-Path $PSScriptRoot 'Provision-DemoCatalogue.ps1'
$arguments = @{ ApiBaseUri = $ApiBaseUri }
if ($Apply) { $arguments.Apply = $true }
if ($PSBoundParameters.ContainsKey('TargetBackupPath')) { $arguments.TargetBackupPath = $TargetBackupPath }
if ($VerificationOnly) { $arguments.VerificationOnly = $true }
if ($PSBoundParameters.ContainsKey('VerificationIdentityPath')) { $arguments.VerificationIdentityPath = $VerificationIdentityPath }
if ($WhatIfPreference) { $arguments.WhatIf = $true }
& $provisioner @arguments
