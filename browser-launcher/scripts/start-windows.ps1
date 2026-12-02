$ErrorActionPreference = 'Stop'
$CoopWindowTitle = '星际共航浏览器启动器'
try {
    $CoopBrowserRoot = [System.IO.Path]::GetFullPath($PSScriptRoot).TrimEnd('\')
    $CoopModRoot = [System.IO.Directory]::GetParent($CoopBrowserRoot).FullName
    $CoopGameRoot = $null
    $CoopSearchRoot = [System.IO.DirectoryInfo]::new($CoopModRoot)
    for ($CoopDepth = 0; $CoopSearchRoot -and $CoopDepth -lt 10; $CoopDepth++) {
        if ((Test-Path -LiteralPath (Join-Path $CoopSearchRoot.FullName 'starsector.exe') -PathType Leaf) -and
            (Test-Path -LiteralPath (Join-Path $CoopSearchRoot.FullName 'vmparams') -PathType Leaf) -and
            (Test-Path -LiteralPath (Join-Path $CoopSearchRoot.FullName 'starsector-core\starfarer.api.jar') -PathType Leaf)) {
            $CoopGameRoot = $CoopSearchRoot.FullName
            break
        }
        $CoopSearchRoot = $CoopSearchRoot.Parent
    }
    if (-not $CoopGameRoot) {
        if ($env:COOP_BROWSER_NO_OPEN -ne '1') {
            Start-Process -FilePath (Join-Path $CoopBrowserRoot 'web\index.html') | Out-Null
        }
        Write-Output '未找到游戏目录：已使用静态界面预览，不启动本地服务。请将 coop 放入游戏 mods 后重试。'
        exit 0
    }
    $CoopJavaProbe = Join-Path $CoopGameRoot 'jre\bin\java.exe'
    if (-not (Test-Path -LiteralPath $CoopJavaProbe -PathType Leaf)) {
        throw '游戏自带 Java 缺失，请修复游戏的 jre 文件夹；启动器不再额外附带或下载 Java。'
    }
    $CoopRuntime = Join-Path $CoopGameRoot 'jre\bin\javaw.exe'
    if (-not (Test-Path -LiteralPath $CoopRuntime -PathType Leaf)) { $CoopRuntime = $CoopJavaProbe }
    $CoopState = if ($env:COOP_BROWSER_STATE) {
        [System.IO.Path]::GetFullPath($env:COOP_BROWSER_STATE)
    } else {
        Join-Path ([Environment]::GetFolderPath('UserProfile')) '.starsector-coop-browser'
    }
    $CoopLogRoot = Join-Path $CoopState 'logs'
    [System.IO.Directory]::CreateDirectory($CoopLogRoot) | Out-Null
    $CoopLogStem = Join-Path $CoopLogRoot ('browser-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + $PID)
    # Own the .NET process directly: Windows PowerShell Start-Process can return
    # a null ExitCode after redirected short processes even after WaitForExit.
    . (Join-Path $CoopBrowserRoot 'probe-game-java.ps1')
    $CoopProbe = Get-CoopGameJavaProbe -JavaPath $CoopJavaProbe -TimeoutMs 15000
    $CoopProbe | ConvertTo-Json -Depth 5 | Out-File -LiteralPath ($CoopLogStem + '.java-probe.json') -Encoding utf8
    $CoopProbe.VersionText | Out-File -LiteralPath ($CoopLogStem + '.java-version.log') -Encoding utf8
    $CoopProbe.StandardOutput | Out-File -LiteralPath ($CoopLogStem + '.java.out.log') -Encoding utf8
    $CoopProbe.StandardError | Out-File -LiteralPath ($CoopLogStem + '.java.err.log') -Encoding utf8
    if (-not $CoopProbe.Success) {
        if ($CoopProbe.FailureKind -eq 'UnsupportedVersion') {
            throw ('游戏自带 Java 版本为 ' + $CoopProbe.Major + '，请恢复游戏自带的 x86-64 Java 17。')
        }
        throw ('游戏 Java 探测失败：' + $CoopProbe.FailureKind + ' / ' + $CoopProbe.FailureDetail + '。这不等于版本过旧。诊断文件：' + $CoopLogStem + '.java-probe.json')
    }
    $CoopClassPath = 'bridge.jar;lib\*;payload\jars\*'
    $CoopJvmArguments = @(
        '-Dfile.encoding=UTF-8',
        ('-Dcoop.browser.home=' + $CoopBrowserRoot),
        '-cp', $CoopClassPath, 'coop.launcher.BrowserBridge'
    )
    if ($env:COOP_BROWSER_STATE) {
        $CoopJvmArguments = @('-Dcoop.browser.state=' + $CoopState) + $CoopJvmArguments
    }
    if ($env:COOP_BROWSER_NO_OPEN -eq '1') {
        $CoopJvmArguments = @('-Dcoop.browser.open=false') + $CoopJvmArguments
    }
    # Values are fixed options and local paths. No shell command is evaluated.
    # Quote native argv, including trailing backslashes in an explicit state path.
    $CoopQuotedArguments = ($CoopJvmArguments | ForEach-Object {
        $CoopArgument = [Regex]::Replace($_, '(\\*)"', '$1$1\"')
        '"' + [Regex]::Replace($CoopArgument, '(\\+)$', '$1$1') + '"'
    }) -join ' '
    $CoopProcess = Start-Process -FilePath $CoopRuntime -ArgumentList $CoopQuotedArguments -WorkingDirectory $CoopBrowserRoot -WindowStyle Hidden -RedirectStandardOutput ($CoopLogStem + '.out.log') -RedirectStandardError ($CoopLogStem + '.err.log') -PassThru
    # Cache the handle while Start-Process still owns the running service.
    $CoopServiceHandle = $CoopProcess.Handle
    if ($CoopProcess.WaitForExit(1800)) {
        if ($null -eq $CoopProcess.ExitCode) {
            throw ('Java 检查已通过，但服务退出码无法核实。详细日志：' + $CoopLogStem + '.err.log')
        }
        if ($CoopProcess.ExitCode -ne 0) {
            throw ('Java 检查已通过，但本地服务未能启动。详细日志：' + $CoopLogStem + '.err.log')
        }
    }
} catch {
    Add-Type -AssemblyName System.Windows.Forms
    [System.Windows.Forms.MessageBox]::Show($_.Exception.Message, $CoopWindowTitle) | Out-Null
    exit 1
}
