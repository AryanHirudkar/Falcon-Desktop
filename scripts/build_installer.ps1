param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$AppImage,
    [Parameter(Mandatory)][string]$Destination,
    [string]$InstallerVersion = '1.0.2',
    [string]$WorkDirectory,
    [string]$Icon = (Join-Path $PSScriptRoot 'resources/Falcon.ico')
)

$ErrorActionPreference = 'Stop'
$resources = Join-Path $env:TEMP ('falcon-wix-' + [guid]::NewGuid().ToString('N'))
& (Join-Path $PSScriptRoot 'prepare_installer_startup.ps1') -JavaHome $JavaHome -ResourceDirectory $resources

# Keep the installed product family and advance the MSI version when reissuing the
# same application image. Windows Installer rejects a changed package with the old product code.
$arguments = @('--type', 'exe', '--app-image', $AppImage, '--dest', $Destination,
    '--name', 'Falcon', '--vendor', 'Aryan Hirudkar', '--app-version', $InstallerVersion,
    '--win-upgrade-uuid', 'E0CCBA59-8819-3A12-B4E1-68443C94C62F',
    '--icon', $Icon,
    '--win-dir-chooser', '--win-shortcut', '--win-menu', '--resource-dir', $resources)
if ($WorkDirectory) { $arguments += @('--temp', $WorkDirectory) }

& (Join-Path $JavaHome 'bin\jpackage.exe') @arguments
if ($LASTEXITCODE -ne 0) { throw 'Falcon installer build failed.' }
