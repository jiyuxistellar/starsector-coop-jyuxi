# Windows PowerShell 5.1 / .NET Framework compatible, with no Start-Process handle lookup.
# Loading this file defines functions only; it does not inspect or start any runtime.

function Get-CoopJavaVersionResult {
    [CmdletBinding()]
    param(
        [AllowEmptyString()][string]$VersionText = '',
        [AllowNull()][object]$ExitCode = $null,
        [switch]$TimedOut,
        [switch]$OutputTimedOut,
        [AllowEmptyString()][string]$ExecutionError = '',
        [AllowEmptyString()][string]$FailureDetail = ''
    )

    $result = [pscustomobject]@{
        Success = $false
        ExitCode = $null
        Major = $null
        VersionText = $VersionText
        FailureKind = 'None'
        FailureDetail = $FailureDetail
        ErrorMessage = $ExecutionError
    }
    $parsedExitCode = 0
    $hasExitCode = $null -ne $ExitCode -and
        [int]::TryParse([string]$ExitCode, [ref]$parsedExitCode)
    if ($hasExitCode) { $result.ExitCode = $parsedExitCode }

    # Match the first actual -version line, allowing preceding JAVA_TOOL_OPTIONS notices.
    # Keep captures local: PowerShell's automatic $Matches can retain unrelated old values.
    $version = [Regex]::Match($VersionText,
        '(?im)^\s*(?:openjdk|java)\s+version\s+"(?<major>[0-9]+)(?:\.(?<minor>[0-9]+))?(?:[._+-][0-9A-Za-z._+-]+)?"')
    $major = 0
    if ($version.Success -and [int]::TryParse($version.Groups['major'].Value, [ref]$major)) {
        if ($major -eq 1 -and $version.Groups['minor'].Success) {
            $legacyMajor = 0
            if ([int]::TryParse($version.Groups['minor'].Value, [ref]$legacyMajor)) {
                $result.Major = $legacyMajor
            }
        } else {
            $result.Major = $major
        }
    }

    if ($TimedOut) {
        $result.FailureKind = 'Timeout'
        if (-not $result.FailureDetail) { $result.FailureDetail = 'ProcessTimeout' }
    } elseif ($OutputTimedOut) {
        $result.FailureKind = 'OutputTimeout'
        if (-not $result.FailureDetail) { $result.FailureDetail = 'OutputDrainTimeout' }
    } elseif ($ExecutionError) {
        $result.FailureKind = 'ExecutionFailure'
        if (-not $result.FailureDetail) { $result.FailureDetail = 'ProcessFailure' }
    } elseif (-not $hasExitCode) {
        $result.FailureKind = 'ExecutionFailure'
        $result.FailureDetail = 'ExitCodeUnavailable'
    } elseif ($parsedExitCode -ne 0) {
        $result.FailureKind = 'ExecutionFailure'
        $result.FailureDetail = 'NonZeroExit'
    } elseif ($null -eq $result.Major) {
        $result.FailureKind = 'UnrecognizedVersion'
        $result.FailureDetail = 'VersionLineUnavailable'
    } elseif ($result.Major -lt 17) {
        $result.FailureKind = 'UnsupportedVersion'
        $result.FailureDetail = 'JavaBelow17'
    } else {
        $result.Success = $true
    }
    return $result
}

function Get-CoopGameJavaProbe {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$JavaPath,
        [ValidateRange(1, 2147483647)][int]$TimeoutMs = 15000
    )

    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = New-Object System.Diagnostics.ProcessStartInfo
    $process.StartInfo.FileName = $JavaPath
    $process.StartInfo.Arguments = '-version'
    $process.StartInfo.UseShellExecute = $false
    $process.StartInfo.CreateNoWindow = $true
    $process.StartInfo.RedirectStandardOutput = $true
    $process.StartInfo.RedirectStandardError = $true

    $started = $false
    $exitCode = $null
    $stdoutTask = $null
    $stderrTask = $null
    $stdout = ''
    $stderr = ''
    $timedOut = $false
    $outputTimedOut = $false
    $executionError = ''
    $failureDetail = ''
    $clock = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $started = $process.Start()
        if (-not $started) { throw 'Process.Start did not create a process.' }
        # Direct Process.Start retains the native handle. Both pipes must be drained
        # concurrently before waiting, even if the executable writes a large error.
        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        $remaining = [Math]::Max(0, $TimeoutMs - [int]$clock.ElapsedMilliseconds)
        if (-not $process.WaitForExit($remaining)) {
            $timedOut = $true
        } else {
            $exitCode = $process.ExitCode
            # A descendant can retain a pipe after the probed process exits. Never
            # wait indefinitely for EOF or read Task.Result before completion.
            $remaining = [Math]::Max(0, $TimeoutMs - [int]$clock.ElapsedMilliseconds)
            $reads = [System.Threading.Tasks.Task[]]@($stdoutTask, $stderrTask)
            if (-not [System.Threading.Tasks.Task]::WaitAll($reads, $remaining)) {
                $outputTimedOut = $true
            }
        }
    } catch {
        $executionError = $_.Exception.Message
        if ($started) { $failureDetail = 'ProcessFailure' } else { $failureDetail = 'StartFailed' }
    } finally {
        # Allow at most two seconds of extra cleanup after the probe deadline.
        # Kill can race a normal exit; recheck before classifying a kill error.
        $cleanupClock = [System.Diagnostics.Stopwatch]::StartNew()
        if ($started) {
            try {
                if (-not $process.HasExited) {
                    try { $process.Kill() } catch {
                        if (-not $process.HasExited) {
                            $executionError = $_.Exception.Message
                            $failureDetail = 'KillFailed'
                        }
                    }
                    [void]$process.WaitForExit(2000)
                }
            } catch {
                if (-not $executionError) { $executionError = $_.Exception.Message }
                if (-not $failureDetail) { $failureDetail = 'CleanupFailed' }
            }
        }
        if ($timedOut -and $null -ne $stdoutTask -and $null -ne $stderrTask) {
            try {
                $remaining = [Math]::Max(0, 2000 - [int]$cleanupClock.ElapsedMilliseconds)
                [void][System.Threading.Tasks.Task]::WaitAll(
                    [System.Threading.Tasks.Task[]]@($stdoutTask, $stderrTask), $remaining)
            } catch {
                # Preserve the primary timeout; partial diagnostics remain optional.
            }
        }
        if ($null -ne $stdoutTask -and $stdoutTask.Status -eq 'RanToCompletion') {
            $stdout = $stdoutTask.Result
        }
        if ($null -ne $stderrTask -and $stderrTask.Status -eq 'RanToCompletion') {
            $stderr = $stderrTask.Result
        }
        try { $process.Dispose() } catch {
            if (-not $executionError) { $executionError = $_.Exception.Message }
            if (-not $failureDetail) { $failureDetail = 'CleanupFailed' }
        }
        $clock.Stop()
        $cleanupClock.Stop()
    }

    $text = $stderr
    if ($stdout) {
        if ($text) { $text += "`n" }
        $text += $stdout
    }
    $result = Get-CoopJavaVersionResult -VersionText $text -ExitCode $exitCode `
        -TimedOut:$timedOut -OutputTimedOut:$outputTimedOut `
        -ExecutionError $executionError -FailureDetail $failureDetail
    # Retain each stream for startup diagnostics without writing files in this helper.
    $result | Add-Member -NotePropertyName StandardOutput -NotePropertyValue $stdout
    $result | Add-Member -NotePropertyName StandardError -NotePropertyValue $stderr
    $result | Add-Member -NotePropertyName ElapsedMs -NotePropertyValue $clock.ElapsedMilliseconds
    return $result
}
