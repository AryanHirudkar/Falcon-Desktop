param(
    [Parameter(Mandatory)][string]$JavaHome,
    [Parameter(Mandatory)][string]$ResourceDirectory
)

$ErrorActionPreference = 'Stop'
$expandedJmod = Join-Path $ResourceDirectory 'jdk-template'
New-Item -ItemType Directory -Path $ResourceDirectory | Out-Null
& (Join-Path $JavaHome 'bin\jmod.exe') extract --dir $expandedJmod (Join-Path $JavaHome 'jmods\jdk.jpackage.jmod')
if ($LASTEXITCODE -ne 0) { throw 'Could not extract the JDK jpackage WiX template.' }

$template = Get-Content -LiteralPath (Join-Path $expandedJmod 'classes\jdk\jpackage\internal\resources\main.wxs') -Raw
$featureAnchor = '<ComponentGroupRef Id="Shortcuts"/>'
if (!$template.Contains($featureAnchor) -or !$template.Contains('</Wix>')) {
    throw 'The JDK WiX template has changed. Review the Falcon startup component before building.'
}

# Keep the existing per-machine installer scope. Windows Installer owns the Run value
# as the component key path, including rollback, repair, and uninstall.
$startup = @'
  <Fragment>
    <DirectoryRef Id="INSTALLDIR">
      <Component Id="FalconWindowsSignIn" Guid="0B04DAF1-7E29-43ED-9732-DC5ACEAADA83" Win64="yes">
        <RegistryValue Root="HKLM" Key="Software\Microsoft\Windows\CurrentVersion\Run"
          Name="Falcon" Type="string" Value="&quot;[INSTALLDIR]Falcon.exe&quot; --background" KeyPath="yes" />
      </Component>
    </DirectoryRef>
  </Fragment>
'@
$template.Replace($featureAnchor, "$featureAnchor`n      <ComponentRef Id=`"FalconWindowsSignIn`"/>").Replace('</Wix>', "$startup`n</Wix>") |
    Set-Content -LiteralPath (Join-Path $ResourceDirectory 'main.wxs') -Encoding utf8
