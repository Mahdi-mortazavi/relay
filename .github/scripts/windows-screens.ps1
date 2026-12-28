<#
.SYNOPSIS
  Photographs every screen of the Windows app, in English and Persian, at three text sizes.

  The app is a copy built with RelayScreens=true (MainWindow.Screens.cs): it puts its own window
  into each state and says in report.txt what it measured. The states are set, not reached, so this
  proves how the screens look and nothing about connecting.
#>
param(
    [Parameter(Mandatory = $true)][string]$App,
    [Parameter(Mandatory = $true)][string]$OutDir
)

$ErrorActionPreference = 'Stop'
Add-Type -Namespace Relay -Name Native -MemberDefinition @'
[System.Runtime.InteropServices.DllImport("user32.dll")]
public static extern bool SystemParametersInfo(uint action, uint param, System.IntPtr value, uint flags);
'@

# No update may start in the middle of this.
New-Item -Path 'HKCU:\Software\Relay' -Force | Out-Null
Set-ItemProperty 'HKCU:\Software\Relay' AutoUpdate 0 -Type DWord
New-Item -Path 'HKCU:\Software\Microsoft\Accessibility' -Force | Out-Null

$failed = $false
foreach ($size in 100, 150, 200) {
    Set-ItemProperty 'HKCU:\Software\Microsoft\Accessibility' TextScaleFactor $size -Type DWord
    # The middle one with Windows' animation effects off, which is how reduced motion is asked for.
    [void][Relay.Native]::SystemParametersInfo(0x1043, 0, [IntPtr]([int]($size -ne 150)), 3)

    $dir = Join-Path $OutDir "text-$size"
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $env:RELAY_SCREENS_DIR = $dir
    $run = Start-Process -FilePath $App -PassThru
    if (-not $run.WaitForExit(420000)) {
        Stop-Process -Id $run.Id -Force
        Write-Host "text-${size}: did not finish"
        $failed = $true
    }
    $report = Join-Path $dir 'report.txt'
    if (-not (Test-Path $report)) {
        Write-Host "text-${size}: no report"
        $crash = Join-Path $env:LOCALAPPDATA 'Relay\startup-error.log'
        if (Test-Path $crash) { Get-Content $crash; Copy-Item $crash $dir }
        $failed = $true
        continue
    }
    $lines = Get-Content $report -Encoding UTF8
    $lines | Where-Object { $_ -match '^(FAIL|done|typeface)' } | ForEach-Object { Write-Host "text-${size}: $_" }
    # Silence is not success: the last line is there, and so are the pictures.
    if ($lines[-1] -ne 'done, 0 failed') { $failed = $true }
    $pictures = @(Get-ChildItem $dir -Filter *.png).Count
    Write-Host "text-${size}: $pictures pictures"
    if ($pictures -lt 70) { $failed = $true }
}
if ($failed) { Write-Error 'A screen is not as it should be: see above.'; exit 1 }
