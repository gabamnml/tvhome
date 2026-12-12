# Turn tvhome's poster screensaver on or off.
#
#   .\screensaver.ps1 status
#   .\screensaver.ps1 on       # saves the current settings, then sets tvhome's
#   .\screensaver.ps1 off      # puts the saved settings back exactly
#   .\screensaver.ps1 test     # start the screensaver now, without waiting
#
# WHY THIS EXISTS
#   The debloat disables com.google.android.backdrop, Google's photo
#   screensaver. Without it Android has nothing to show when idle and the screen
#   just goes black, so the box looks switched off. tvhome ships its own
#   screensaver (clock, weather, drifting indie-film posters). This points
#   Android at it.
#
#   It does NOT change WHEN the screensaver starts. That stays in the TV's own
#   Settings > Device Preferences > Screen saver.
#
#   The originals go to backup\screensaver.prev the first time you run 'on', and
#   a second 'on' never overwrites them, so 'off' always restores how the box
#   was before tvhome touched it.
param(
    [Parameter(Position = 0)]
    [ValidateSet('on', 'off', 'test', 'status')]
    [string]$Action = 'status'
)

. "$PSScriptRoot\_env.ps1"
Connect-Tv | Out-Null

$DREAM = 'com.binario.tvhome/.PosterDream'
$KEYS  = @('screensaver_components', 'screensaver_enabled',
           'screensaver_activate_on_sleep', 'screensaver_activate_on_dock')
$PREV  = Join-Path $BACKUP 'screensaver.prev'

# One setting per adb shell call - chained commands can stop after the first.
function Get-Secure([string]$key) { ((Sh "settings get secure $key") -join '').Trim() }

function Get-All {
    $h = [ordered]@{}
    foreach ($k in $KEYS) { $h[$k] = Get-Secure $k }
    $h
}

function Show-Change($before, $after) {
    foreach ($k in $KEYS) {
        [pscustomobject]@{ Setting = $k; Before = $before[$k]; After = $after[$k] }
    }
}

switch ($Action) {
    'status' {
        $now = Get-All
        foreach ($k in $KEYS) { [pscustomobject]@{ Setting = $k; Value = $now[$k] } }
        if (Test-Path $PREV) { "saved originals: $PREV" }
    }

    'on' {
        if (-not (Test-Package 'com.binario.tvhome')) {
            throw "tvhome is not installed - run build-install.ps1 first"
        }
        $before = Get-All
        if (-not (Test-Path $PREV)) {
            New-Item -ItemType Directory -Force -Path $BACKUP | Out-Null
            $before.GetEnumerator() | ForEach-Object { "{0}`t{1}" -f $_.Key, $_.Value } |
                Set-Content -Path $PREV -Encoding utf8
        }

        Sh "settings put secure screensaver_components $DREAM" | Out-Null
        Sh 'settings put secure screensaver_enabled 1' | Out-Null
        # Without this one, Android 9 never starts the screensaver on idle and
        # the screen still goes black.
        Sh 'settings put secure screensaver_activate_on_sleep 1' | Out-Null

        $after = Get-All
        Show-Change $before $after
        if ($after['screensaver_components'] -ne $DREAM -or $after['screensaver_enabled'] -ne '1' -or
            $after['screensaver_activate_on_sleep'] -ne '1') {
            throw "the TV did not keep the new settings"
        }
        "on. Try it now with:  .\screensaver.ps1 test"
    }

    'off' {
        $before = Get-All
        if (Test-Path $PREV) {
            $saved = [ordered]@{}
            foreach ($line in Get-Content $PREV) {
                $k, $v = $line -split "`t", 2
                if (-not $k) { continue }
                $saved[$k] = $v
                if ($v -eq 'null' -or -not $v) {
                    Sh "settings delete secure $k" | Out-Null
                } else {
                    Sh "settings put secure $k $v" | Out-Null
                }
            }
            # Sh doesn't see adb failures, and ADB over Wi-Fi drops. Only give up
            # the backup once the TV really reports every original value back.
            $now = Get-All
            $wrong = @($saved.Keys | Where-Object {
                $want = if (-not $saved[$_]) { 'null' } else { $saved[$_] }
                $now[$_] -ne $want
            })
            if ($wrong.Count) {
                Show-Change $before $now
                throw "not restored: $($wrong -join ', ') - kept $PREV, run 'off' again"
            }
            Remove-Item $PREV
        } else {
            # Nothing saved: only undo the one thing that is certainly ours.
            Sh 'settings delete secure screensaver_components' | Out-Null
        }
        Show-Change $before (Get-All)
    }

    'test' {
        # Somnambulator is the system's "start the screensaver now" activity.
        $out = (Sh 'am start -n com.android.systemui/.Somnambulator') -join "`n"
        if ($out -match 'Error') { throw "could not start the screensaver:`n$out" }
        "started - press any key on the remote to leave it"
    }
}
