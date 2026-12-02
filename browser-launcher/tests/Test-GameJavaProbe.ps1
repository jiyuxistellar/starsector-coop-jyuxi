# Run with Windows PowerShell 5.1:
# powershell.exe -NoProfile -File .\Test-GameJavaProbe.ps1 -RunProcessFixtures
# Add -JavaPath C:\Games\Starsector\jre\bin\java.exe to probe a real game runtime.
# Linux static checks do not execute this PowerShell/.NET behavior suite.
[CmdletBinding()]
param(
    [string]$JavaPath = '',
    [switch]$RunProcessFixtures
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\scripts\probe-game-java.ps1')
$script:CoopProbeAssertions = 0
function Assert-Probe {
    param([bool]$Condition, [string]$Message)
    if (-not $Condition) { throw $Message }
    $script:CoopProbeAssertions++
}
function Assert-VersionResult {
    param([string]$Text, [object]$Code, [string]$Kind, [object]$Major, [string]$Detail = '')
    $result = Get-CoopJavaVersionResult -VersionText $Text -ExitCode $Code
    Assert-Probe ($result.FailureKind -eq $Kind) ('Unexpected classification: ' + $Text)
    Assert-Probe ($result.Major -eq $Major) ('Unexpected major: ' + $Text)
    Assert-Probe ($result.Success -eq ($Kind -eq 'None')) 'Success and failure disagree.'
    if ($Detail) { Assert-Probe ($result.FailureDetail -eq $Detail) 'Failure detail differs.' }
}

Assert-VersionResult 'openjdk version "17.0.12" 2024-07-16' 0 'None' 17
Assert-VersionResult 'java version "17"' 0 'None' 17
Assert-VersionResult 'openjdk version "21.0.1+12-LTS"' 0 'None' 21
Assert-VersionResult 'openjdk version "17-ea"' 0 'None' 17
Assert-VersionResult 'java version "1.8.0_451"' 0 'UnsupportedVersion' 8
Assert-VersionResult 'openjdk version "11.0.21"' 0 'UnsupportedVersion' 11
Assert-VersionResult 'openjdk version "17.0.12"' 42 'ExecutionFailure' 17 'NonZeroExit'
Assert-VersionResult 'openjdk version "17.0.12"' $null 'ExecutionFailure' 17 'ExitCodeUnavailable'
Assert-VersionResult 'openjdk version "17.0.12"' 'invalid' 'ExecutionFailure' 17 'ExitCodeUnavailable'
Assert-VersionResult '' 0 'UnrecognizedVersion' $null
Assert-VersionResult 'runtime failure' 0 'UnrecognizedVersion' $null
Assert-VersionResult 'JAVA_VERSION="17.0.12"' 0 'UnrecognizedVersion' $null
Assert-VersionResult 'a warning mentioning java version "17"' 0 'UnrecognizedVersion' $null
Assert-VersionResult 'openjdk version "17garbage"' 0 'UnrecognizedVersion' $null
Assert-VersionResult "Picked up JAVA_TOOL_OPTIONS: -Dtest=true`nopenjdk version `"17.0.12`"" 0 'None' 17
Assert-VersionResult "java version `"1.8.0_451`"`nopenjdk version `"17.0.12`"" 0 'UnsupportedVersion' 8
$timeout = Get-CoopJavaVersionResult -VersionText 'openjdk version "17"' -ExitCode 0 -TimedOut
Assert-Probe (-not $timeout.Success -and $timeout.FailureKind -eq 'Timeout') 'Timeout must not look like an old Java.'
$drain = Get-CoopJavaVersionResult -VersionText 'openjdk version "17"' -ExitCode 0 -OutputTimedOut
Assert-Probe (-not $drain.Success -and $drain.FailureKind -eq 'OutputTimeout') 'Pipe timeout must remain distinct.'
$failure = Get-CoopJavaVersionResult -VersionText '' -ExecutionError 'cannot start' -FailureDetail 'StartFailed'
Assert-Probe ($failure.FailureKind -eq 'ExecutionFailure' -and $failure.ErrorMessage -eq 'cannot start') 'Execution diagnostics were lost.'

$nativeFixturesExecuted = $false
if ($RunProcessFixtures) {
    if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
        throw '-RunProcessFixtures requires native Windows; this suite is not a Windows simulation.'
    }
    $temporary = Join-Path ([IO.Path]::GetTempPath()) ('coop-java-probe-' + [Guid]::NewGuid().ToString('N'))
    $fixtureRoot = Join-Path $temporary 'Chinese-游戏 path with spaces'
    [IO.Directory]::CreateDirectory($fixtureRoot) | Out-Null
    $fixture = Join-Path $fixtureRoot 'java.exe'
    $childPid = Join-Path $temporary 'fixture-child.pid'
    $oldMode = $env:COOP_TEST_JAVA_MODE
    $oldPidFile = $env:COOP_TEST_JAVA_CHILD_PID
    try {
        $source = @'
using System;
using System.Diagnostics;
using System.IO;
using System.Threading;
public class CoopJavaProbeFixture {
    public static int Main(string[] args) {
        if (args.Length == 1 && args[0] == "--hold") { Thread.Sleep(10000); return 0; }
        if (args.Length != 1 || args[0] != "-version") return 99;
        string mode = Environment.GetEnvironmentVariable("COOP_TEST_JAVA_MODE");
        if (mode == "hang") { Thread.Sleep(30000); return 0; }
        if (mode == "empty") return 0;
        if (mode == "garbage") { Console.Error.WriteLine("not a Java version"); return 0; }
        if (mode == "old") { Console.Error.WriteLine("java version \"1.8.0_451\""); return 0; }
        if (mode == "stdout") { Console.WriteLine("openjdk version \"17.0.12\""); return 0; }
        if (mode == "flood") {
            for (int i = 0; i < 4096; i++) {
                Console.WriteLine(new string('o', 128));
                Console.Error.WriteLine(new string('e', 128));
            }
        }
        if (mode == "inherited") {
            ProcessStartInfo info = new ProcessStartInfo(Process.GetCurrentProcess().MainModule.FileName, "--hold");
            info.UseShellExecute = false;
            Process child = Process.Start(info);
            File.WriteAllText(Environment.GetEnvironmentVariable("COOP_TEST_JAVA_CHILD_PID"), child.Id.ToString());
        }
        Console.Error.WriteLine("openjdk version \"17.0.12\"");
        return mode == "nonzero" ? 42 : 0;
    }
}
'@
        Add-Type -TypeDefinition $source -Language CSharp -OutputAssembly $fixture -OutputType ConsoleApplication
        $env:COOP_TEST_JAVA_CHILD_PID = $childPid
        foreach ($mode in @('stderr', 'stdout', 'old', 'nonzero', 'garbage', 'empty', 'flood', 'hang', 'inherited')) {
            $env:COOP_TEST_JAVA_MODE = $mode
            $limit = 15000
            if ($mode -eq 'hang') { $limit = 500 }
            # Leave cold .NET startup time before testing a child-held pipe.
            if ($mode -eq 'inherited') { $limit = 3000 }
            $observed = Get-CoopGameJavaProbe -JavaPath $fixture -TimeoutMs $limit
            $expected = 'None'
            if ($mode -eq 'old') { $expected = 'UnsupportedVersion' }
            if ($mode -eq 'nonzero') { $expected = 'ExecutionFailure' }
            if ($mode -eq 'garbage' -or $mode -eq 'empty') { $expected = 'UnrecognizedVersion' }
            if ($mode -eq 'hang') { $expected = 'Timeout' }
            if ($mode -eq 'inherited') { $expected = 'OutputTimeout' }
            Assert-Probe ($observed.FailureKind -eq $expected) ('Fixture failed: ' + $mode + ' -> ' + $observed.FailureKind)
            Assert-Probe ($observed.ElapsedMs -lt ($limit + 4000)) ('Fixture exceeded its bound: ' + $mode)
            if ($mode -eq 'flood') {
                Assert-Probe ($observed.StandardOutput.Length -gt 65536 -and $observed.StandardError.Length -gt 65536) 'Both pipes must drain past pipe capacity.'
            }
            if ($mode -eq 'nonzero') { Assert-Probe ($observed.ExitCode -eq 42) 'Real nonzero exit code was lost.' }
        }
        $env:COOP_TEST_JAVA_MODE = 'stderr'
        for ($repeat = 0; $repeat -lt 20; $repeat++) {
            $fast = Get-CoopGameJavaProbe -JavaPath $fixture
            Assert-Probe ($fast.Success -and $fast.ExitCode -eq 0 -and $fast.Major -eq 17) 'A rapid clean exit lost its handle/code.'
        }
        $missing = Get-CoopGameJavaProbe -JavaPath (Join-Path $fixtureRoot 'missing-java.exe')
        Assert-Probe ($missing.FailureKind -eq 'ExecutionFailure' -and $missing.FailureDetail -eq 'StartFailed') 'Missing executable must not be called old Java.'
        $nativeFixturesExecuted = $true
    } finally {
        if (Test-Path -LiteralPath $childPid -PathType Leaf) {
            try {
                $held = [Diagnostics.Process]::GetProcessById([int][IO.File]::ReadAllText($childPid))
                try { if (-not $held.HasExited) { $held.Kill(); [void]$held.WaitForExit(2000) } } finally { $held.Dispose() }
            } catch { }
        }
        $env:COOP_TEST_JAVA_MODE = $oldMode
        $env:COOP_TEST_JAVA_CHILD_PID = $oldPidFile
        Remove-Item -LiteralPath $temporary -Recurse -Force
    }
}

$actualJavaExecuted = $false
if ($JavaPath) {
    $actual = Get-CoopGameJavaProbe -JavaPath $JavaPath
    $actual | ConvertTo-Json -Depth 4
    Assert-Probe ($actual.Success -and $actual.ExitCode -eq 0 -and $actual.Major -ge 17) 'Actual game Java probe failed; inspect the emitted result.'
    $actualJavaExecuted = $true
}
Write-Output ('PASS ' + $script:CoopProbeAssertions + ' assertions; PowerShell=' + $PSVersionTable.PSVersion +
    '; nativeWindowsFixtures=' + $nativeFixturesExecuted + '; actualGameJava=' + $actualJavaExecuted)
