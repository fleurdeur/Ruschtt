<#
.SYNOPSIS
  Builds the Ruschtt Rust core for Windows (ruschtt_core.dll) - the PC
  counterpart of the Android libruschtt_core.so. The PC app's shared C++
  engine loads it via dlopen/LoadLibrary for cutout refine (with the C++
  implementation as fallback); JNI entry points are Android-only.

  PGO: when rust/pgo.profdata exists it is applied (-C profile-use), same
  profile as the Android build.

.EXAMPLE
  powershell -File tools\build_rust_pc.ps1
#>
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
Set-Location (Join-Path $root "rust/ruschtt-core")

$profdata = Join-Path $root "rust/pgo.profdata"
if (Test-Path $profdata) {
    $env:RUSTFLAGS = "-C profile-use=$($profdata.Replace('\', '/'))"
    Write-Host "PGO: using $profdata"
}

cargo build --release --lib
if ($LASTEXITCODE -ne 0) { throw "cargo build failed" }

$dll = Join-Path $PWD "target/release/ruschtt_core.dll"
Write-Host "built: $dll ($((Get-Item $dll).Length) bytes)"
