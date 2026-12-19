$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$RustDir = Join-Path $RootDir "rust"
$JniLibsDir = Join-Path $RootDir "app\src\main\jniLibs"
$KotlinOutDir = Join-Path $RootDir "app\src\main\java"

$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"

if (-not $env:ANDROID_HOME) {
    $env:ANDROID_HOME = "F:\Android\Sdk"
}
if (-not $env:ANDROID_NDK_HOME) {
    $ndkRoot = Join-Path $env:ANDROID_HOME "ndk"
    if (Test-Path $ndkRoot) {
        $latestNdk = Get-ChildItem $ndkRoot | Sort-Object Name -Descending | Select-Object -First 1
        if ($latestNdk) {
            $env:ANDROID_NDK_HOME = $latestNdk.FullName
        }
    }
}

Write-Host "Using ANDROID_HOME: $env:ANDROID_HOME"
Write-Host "Using ANDROID_NDK_HOME: $env:ANDROID_NDK_HOME"

New-Item -ItemType Directory -Force -Path $JniLibsDir | Out-Null
New-Item -ItemType Directory -Force -Path $KotlinOutDir | Out-Null

Push-Location $RustDir
try {
    Write-Host "Building Android .so libraries via cargo-ndk..."
    cargo ndk `
        -t arm64-v8a `
        -t armeabi-v7a `
        -t x86_64 `
        -o $JniLibsDir `
        build --release

    $arm64So = Join-Path $JniLibsDir "arm64-v8a\libphoto_engine.so"
    if (-not (Test-Path $arm64So)) {
        throw "Expected compiled library not found at $arm64So"
    }

    Write-Host "Building unstripped host library for UniFFI metadata..."
    cargo build --lib
    $hostLib = Join-Path $RustDir "target\debug\photo_engine.dll"

    Write-Host "Generating UniFFI Kotlin bindings..."
    cargo run --features bindgen --bin uniffi-bindgen -- `
        $hostLib `
        $KotlinOutDir `
        (Join-Path $RustDir "uniffi.toml")

    Write-Host "Rust build and UniFFI binding generation completed successfully!"
}
finally {
    Pop-Location
}
