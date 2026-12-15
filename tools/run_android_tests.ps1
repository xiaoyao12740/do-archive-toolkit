# 在 ASCII 路径下跑 Android 单测（绕过 Windows 中文路径导致的 ClassNotFoundException）
#
# 背景：仓库路径含中文时，Gradle test worker 在 Windows 上会找不到测试类
#       （classpath 里确实有该目录，但 JVM 用系统代码页解码参数后路径对不上）。
#       这是工具链问题，不是项目代码问题。
#
# 用法（仓库根目录执行）：
#   pwsh -File tools/run_android_tests.ps1
#   pwsh -File tools/run_android_tests.ps1 -Task "testDebugUnitTest"
#   pwsh -File tools/run_android_tests.ps1 -Keep      # 保留临时目录便于排查
#
# 依赖：JDK17、Android SDK（设置 JAVA_HOME / ANDROID_HOME，或用 -Jdk/-Sdk 指定）、Gradle 8.10.2

param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Gradle = "gradle",
    [string]$Task = "testDebugUnitTest",
    [switch]$Keep
)

$ErrorActionPreference = "Stop"
$repo = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$src = Join-Path $repo "android\source"
$work = Join-Path $env:TEMP "do_at_ascii"

if (-not (Test-Path $src)) { throw "找不到 android/source：$src" }
if (-not $Jdk) { throw "未设置 JAVA_HOME，或传 -Jdk" }
if (-not $Sdk) { throw "未设置 ANDROID_HOME，或传 -Sdk" }

if (Test-Path $work) { Remove-Item -Recurse -Force $work }
Write-Host "复制到 ASCII 路径：$work"
robocopy $src $work /E /XD build .gradle .idea /NFL /NDL /NJH /NJS /NP | Out-Null
"sdk.dir=$($Sdk -replace '\\','/')" | Set-Content -Path (Join-Path $work "local.properties") -Encoding ascii

$env:JAVA_HOME = $Jdk
$env:ANDROID_HOME = $Sdk
$env:ANDROID_SDK_ROOT = $Sdk
Push-Location $work
try {
    & $Gradle ":app:$Task" --no-daemon "-Pandroid.overridePathCheck=true"
    $code = $LASTEXITCODE
} finally {
    Pop-Location
}

$xml = Join-Path $work "app\build\test-results\testDebugUnitTest"
if (Test-Path $xml) {
    Get-ChildItem $xml -Filter *.xml | ForEach-Object {
        $x = [xml](Get-Content $_.FullName)
        "{0}: tests={1} failures={2} errors={3} skipped={4}" -f `
            $x.testsuite.name, $x.testsuite.tests, $x.testsuite.failures, $x.testsuite.errors, $x.testsuite.skipped
    }
}
if (-not $Keep) { Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue }
exit $code
