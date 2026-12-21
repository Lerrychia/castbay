<#
.SYNOPSIS
    Install an APK on the projector, launch it, and report whether it survived.
.DESCRIPTION
    Exits 0 if the app launched without a fatal exception, 1 if it crashed.
    Prints the crash cause so the next fix iteration has a concrete target.

    Usage:
      powershell -ExecutionPolicy Bypass -File install-and-smoke.ps1 `
          -Apk app\build\outputs\apk\debug\app-debug.apk -Package com.weenas.castbay.debug
#>
param(
    [Parameter(Mandatory = $true)][string]$Apk,
    [string]$Package,
    [string]$Serial = '192.168.100.199:5555',
    [int]$WaitSeconds = 8,
    [switch]$UninstallFirst
)

$ErrorActionPreference = 'Continue'

if (-not (Test-Path $Apk)) { Write-Error "APK not found: $Apk"; exit 2 }

if (-not $Package) {
    $found = & adb -s $Serial shell pm list packages | Select-String 'castbay' | Select-Object -First 1
    if (-not $found) { Write-Error 'could not determine package name - pass -Package'; exit 2 }
    $Package = ($found -replace 'package:', '').Trim()
}
Write-Host "==> package : $Package"
Write-Host "==> apk     : $Apk"

if ($UninstallFirst) {
    Write-Host "==> uninstalling $Package (signature changed?)"
    & adb -s $Serial uninstall $Package | ForEach-Object { Write-Host "    $_" }
}

Write-Host "==> installing"
$install = & adb -s $Serial install -r $Apk 2>&1
$install | ForEach-Object { Write-Host "    $_" }
# adb can exit 0 even on INSTALL_FAILED_* - trust the printed result, not just the code
if ($LASTEXITCODE -ne 0 -or ($install -join "`n") -notmatch 'Success') {
    Write-Host 'INSTALL FAILED - see messages above' -ForegroundColor Red
    exit 1
}

Write-Host "==> launching"
& adb -s $Serial logcat -c
& adb -s $Serial shell "monkey -p $Package -c android.intent.category.LAUNCHER 1" | Out-Null
Start-Sleep -Seconds $WaitSeconds

$log = & adb -s $Serial logcat -d
$fatal = $log | Select-String -Pattern 'FATAL EXCEPTION' -Context 0,10 | Select-Object -First 1

if ($fatal) {
    Write-Host "CRASHED:`n$fatal" -ForegroundColor Red
    Write-Host "`nThis is an API-23+ call on an API-22 device. Fix ALL call sites of this" -ForegroundColor Yellow
    Write-Host "kind, not just this one - see app/src/main/java/com/weenas/castbay/compat/" -ForegroundColor Yellow
    exit 1
}

$needle = ($Package -split '\.')[-1]
$alive = & adb -s $Serial shell ps | Select-String -Pattern $needle
if ($alive) {
    Write-Host "OK - $Package is running" -ForegroundColor Green
    exit 0
}

Write-Host "NOT RUNNING and no fatal exception captured - check logcat manually" -ForegroundColor Yellow
exit 1
