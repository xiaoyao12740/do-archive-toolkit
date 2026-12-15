# 轮换 Release 签名密钥库口令（交互式，口令不出现在命令行、日志和聊天里）
#
# 用法（请在本机 PowerShell 7 窗口里手动运行，不要在非交互环境跑）：
#   pwsh -File "D:\桌面\工作\解压工具\V5\android\source\rotate-keystore-password.ps1"
#
# 说明：
#   * 本机密钥库实际格式为 PKCS12。PKCS12 不支持 store 与 key 使用不同口令，
#     因此只调用 keytool -storepasswd（它会同时更新私钥保护口令），
#     不调用 -keypasswd（对 PKCS12 会报 "Different store and key passwords not supported"）。
#   * 不生成新密钥对，证书与指纹保持不变，旧版 APK 仍可覆盖安装。
#   * 运行时会先把密钥库备份到 D:\AndroidDev\keystore_backup_<时间戳>\。

$ErrorActionPreference = 'Stop'

$keystore   = 'D:\AndroidDev\xiaoyao12740-release.jks'
$keytool    = 'D:\AndroidDev\jdk17\jdk-17.0.20.1+1\bin\keytool.exe'
$apksigner  = 'D:\AndroidDev\android-sdk\build-tools\34.0.0\apksigner.bat'
$propsPath  = 'D:\桌面\工作\解压工具\V5\android\source\keystore.properties'
$apkPath    = 'D:\桌面\工作\解压工具\V5\android\source\app\build\outputs\apk\release\app-release.apk'

if (-not (Test-Path -LiteralPath $keystore)) { throw "找不到密钥库：$keystore" }
if (-not (Test-Path -LiteralPath $keytool))  { throw "找不到 keytool：$keytool" }

# 1) 备份
$stamp = Get-Date -Format 'yyyyMMdd_HHmmss'
$backupDir = "D:\AndroidDev\keystore_backup_$stamp"
New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
Copy-Item -LiteralPath $keystore -Destination (Join-Path $backupDir 'xiaoyao12740-release.jks') -Force
Write-Host "已备份密钥库到：$backupDir" -ForegroundColor Green

# 2) 记录轮换前的签名证书指纹（从现有 APK 读，不需要口令）
$oldFp = $null
if (Test-Path -LiteralPath $apkPath) {
    $lines = & $apksigner verify --print-certs $apkPath 2>$null
    $oldFp = ($lines | Select-String -Pattern 'SHA-256 digest' | Select-Object -First 1).ToString().Trim()
    if ($oldFp) { Write-Host "轮换前证书：$oldFp" -ForegroundColor Cyan }
}

# 3) 读取口令（不回显、不写入任何文件）
function Read-Secret([string]$prompt) {
    $sec = Read-Host -AsSecureString $prompt
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

$oldPwd = Read-Secret '请输入【当前】storePassword（输入时不显示）'
$newPwd = Read-Secret '请输入【新】storePassword（输入时不显示）'
$again  = Read-Secret '请再次输入【新】storePassword 以确认'

if ($newPwd -ne $again) { throw '两次输入的新口令不一致，已中止（密钥库未被修改）' }
if ([string]::IsNullOrWhiteSpace($newPwd) -or $newPwd.Length -lt 6) { throw '新口令至少 6 位，已中止（密钥库未被修改）' }
if ($newPwd -eq $oldPwd) { throw '新旧口令相同，已中止（密钥库未被修改）' }

# 4) 通过环境变量把口令交给 keytool，避免出现在进程命令行
$env:DO_OLD_STOREPASS = $oldPwd
$env:DO_NEW_STOREPASS = $newPwd
try {
    $env:JAVA_HOME = 'D:\AndroidDev\jdk17\jdk-17.0.20.1+1'
    & $keytool -storepasswd -keystore $keystore -storetype PKCS12 `
        -storepass:env DO_OLD_STOREPASS -new:env DO_NEW_STOREPASS
    if ($LASTEXITCODE -ne 0) { throw "keytool 轮换失败（退出码 $LASTEXITCODE）。请用备份 $backupDir 恢复" }

    # 5) 用新口令验证可读
    $list = & $keytool -J-Duser.language=en -list -keystore $keystore -storetype PKCS12 -storepass:env DO_NEW_STOREPASS 2>&1
    if ($LASTEXITCODE -ne 0) { throw "用新口令读取密钥库失败，请用备份 $backupDir 恢复" }
    $list | Select-String -Pattern 'Keystore type|PrivateKeyEntry|Your keystore contains' | ForEach-Object { Write-Host $_.Line.Trim() }
} finally {
    $env:DO_OLD_STOREPASS = $null
    $env:DO_NEW_STOREPASS = $null
}

# 6) 更新本机 keystore.properties（已被 .gitignore 忽略；PKCS12 两个口令相同）
$content = @"
storeFile=$keystore
storePassword=$newPwd
keyAlias=xiaoyao12740
keyPassword=$newPwd
"@
[System.IO.File]::WriteAllText($propsPath, $content, (New-Object System.Text.UTF8Encoding($false)))
Write-Host "已更新：$propsPath" -ForegroundColor Green

# 7) 确认仍未被 Git 跟踪
Push-Location 'D:\桌面\工作\解压工具\V5'
try {
    $tracked = git ls-files --error-unmatch 'android/source/keystore.properties' 2>$null
    if ($tracked) { Write-Host '警告：keystore.properties 竟然被 Git 跟踪，请立即检查 .gitignore' -ForegroundColor Red }
    else { Write-Host '确认：keystore.properties 未被 Git 跟踪' -ForegroundColor Green }
} finally { Pop-Location }

Write-Host ''
Write-Host '口令已轮换完成。下一步请重新构建 Release，并核对证书指纹与轮换前一致：' -ForegroundColor Yellow
Write-Host '  gradle -p "D:\桌面\工作\解压工具\V5\android\source" assembleRelease -Pandroid.overridePathCheck=true'
Write-Host "  然后：& '$apksigner' verify --print-certs '$apkPath'"
if ($oldFp) { Write-Host "轮换前指纹应等于：$oldFp" -ForegroundColor Cyan }
Write-Host '（口令不会在本脚本输出中显示，也不会写入日志）'
