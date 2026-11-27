param(
    [int]$MaxTry = 12,
    [string]$Task = 'compileJava',
    [string]$JavaHome = 'C:\Program Files\Zulu\zulu-21',
    [string]$GradleBin = ''
)

# Retry-build loop: Gradle aborts the whole build on a single slow download and never
# retries, but already-downloaded files stay in ~/.gradle/caches. Re-running makes
# progress each time until the build finally succeeds.

$ErrorActionPreference = 'Continue'

$here = $PSScriptRoot
if (-not $here) { $here = Split-Path -Parent $MyInvocation.MyCommand.Path }
if (-not $here) { $here = 'E:\ntm-workspace\NTM-Cursed-Addon\dist' }
# 本脚本放在 <项目根>\dist\ 下，项目根是它的上一级
$root = Split-Path -Parent $here
if (-not $root -or -not (Test-Path (Join-Path $root 'settings.gradle'))) { $root = 'E:\ntm-workspace\NTM-Cursed-Addon' }
Set-Location $root
$log = Join-Path $here 'build-retry.log'

if (-not $GradleBin) {
    $dist = Join-Path $env:USERPROFILE '.gradle\wrapper\dists\gradle-9.2.1-bin'
    if (Test-Path $dist) {
        $cand = Get-ChildItem $dist -Directory |
                Where-Object { Test-Path (Join-Path $_.FullName 'gradle-9.2.1\bin\gradle.bat') } |
                Select-Object -First 1
        if ($cand) { $GradleBin = Join-Path $cand.FullName 'gradle-9.2.1\bin\gradle.bat' }
    }
    if (-not $GradleBin) { $GradleBin = Join-Path $root 'gradlew.bat' }
}

$env:JAVA_HOME = $JavaHome
$env:GRADLE_OPTS = '-Xmx2500m'

"==== retry-build: task=$Task maxTry=$MaxTry root=$root ====" | Tee-Object -FilePath $log
"gradle: $GradleBin" | Tee-Object -FilePath $log -Append

for ($i = 1; $i -le $MaxTry; $i++) {
    $stamp = Get-Date -Format 'HH:mm:ss'
    "" | Tee-Object -FilePath $log -Append
    "---- attempt $i / $MaxTry  $stamp ----" | Tee-Object -FilePath $log -Append
    $gradleArgs = @(
        $Task,
        '--console=plain',
        '--max-workers=1',
        '-Dorg.gradle.internal.http.socketTimeout=1800000',
        '-Dorg.gradle.internal.http.connectionTimeout=120000'
    )
    & $GradleBin @gradleArgs 2>&1 | Tee-Object -FilePath $log -Append | Select-Object -Last 8
    if ($LASTEXITCODE -eq 0) {
        "" | Tee-Object -FilePath $log -Append
        "==== SUCCESS on attempt $i ====" | Tee-Object -FilePath $log -Append
        exit 0
    }
    "attempt $i failed (exit $LASTEXITCODE), retrying..." | Tee-Object -FilePath $log -Append
    Start-Sleep -Seconds 3
}

"==== gave up after $MaxTry attempts, see $log ====" | Tee-Object -FilePath $log -Append
exit 1
