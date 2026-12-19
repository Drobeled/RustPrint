$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$DesktopDir = Join-Path $RootDir "desktop"
$env:PATH = "F:\Tools\bin;$env:USERPROFILE\.cargo\bin;$env:PATH"

Push-Location $DesktopDir
try {
    Write-Host "Building RustPrintA4.exe (Windows 10+ x64 release)..."
    cargo build --release
    $exe = Join-Path $DesktopDir "target\release\RustPrintA4.exe"
    Copy-Item $exe (Join-Path $RootDir "RustPrintA4.exe") -Force
    Write-Host "Done! Binary copied to $(Join-Path $RootDir 'RustPrintA4.exe')"
}
finally {
    Pop-Location
}
