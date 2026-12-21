<#
.SYNOPSIS
    Reports the TRUE API level of the target projector and whether it is reachable.
.DESCRIPTION
    The projector reports ro.build.version.release=9.0 but its framework is really
    API 22. Trust ro.build.version.sdk and the presence of Context.getSystemService(Class).

    NOTE: the device shell has no grep/sort/head - all filtering happens locally.

    Exit codes:
      0 - API >= 23, no compatibility work needed
      1 - API <= 22, this project requires the minSdk 21 work
      2 - device unreachable
#>
param(
    [string]$Serial = '192.168.100.199:5555'
)

$ErrorActionPreference = 'Continue'

# --- reachability -----------------------------------------------------------
$state = (& adb -s $Serial get-state) -join ''
if ($state -notmatch '^device$') {
    Write-Host "Not connected (state='$state') - trying 'adb connect $Serial'"
    & adb connect $Serial | ForEach-Object { Write-Host "    $_" }
    Start-Sleep -Seconds 2
    $state = (& adb -s $Serial get-state) -join ''
}
if ($state -notmatch '^device$') {
    Write-Host "Device $Serial is not ready (state='$state')." -ForegroundColor Red
    Write-Host 'Check that the projector is on and on the same LAN. Its address is 192.168.100.199 (not .0.199).' -ForegroundColor Yellow
    exit 2
}

# --- properties -------------------------------------------------------------
$sdk   = (& adb -s $Serial shell getprop ro.build.version.sdk) -join ''
$rel   = (& adb -s $Serial shell getprop ro.build.version.release) -join ''
$abi   = (& adb -s $Serial shell getprop ro.product.cpu.abilist) -join ''
$model = (& adb -s $Serial shell getprop ro.product.model) -join ''
$board = (& adb -s $Serial shell getprop ro.product.board) -join ''

Write-Host "model      : $model  ($board)"
Write-Host "sdk        : $sdk"
Write-Host "release    : $rel    <-- marketing string, may lie"
Write-Host "abilist    : $abi"

if ([int]$sdk -ge 23) {
    Write-Host "VERDICT    : API $sdk >= 23 - no compatibility work needed" -ForegroundColor Green
    exit 0
}

Write-Host "VERDICT    : API $sdk (< 23) - this project REQUIRES the minSdk 21 work" -ForegroundColor Yellow

# --- leanback (both apps declare android.software.leanback required=true) ---
$features = (& adb -s $Serial shell pm list features) -join "`n"
$hasLeanback = $features -match 'android\.software\.leanback'
Write-Host "leanback   : $hasLeanback"

# --- root availability (determines whether build.prop can be patched) -------
$rootState = (& adb -s $Serial root) -join ' '
$hasRoot = $rootState -match 'restarting adbd as root|running as root'
Write-Host "root       : $hasRoot   ($rootState)"

if (-not $hasRoot) {
    Write-Host "            -> ro.build.version.sdk cannot be changed on-device; the fix must be in the app." -ForegroundColor Yellow
}

exit 1
