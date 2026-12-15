#requires -version 5.1
<#
轮换 Release 签名密钥库口令（交互式；口令不出现在命令行、日志、聊天和报告里）

用法（必须由本人在本机 PowerShell 窗口手动运行）：
    pwsh -File "D:\桌面\工作\解压工具\V5\android\source\rotate-keystore-password.ps1"

本机密钥库实际格式：PKCS12（文件头 30 82 0A D0，不是 JKS 的 FE ED FE ED）。
PKCS12 不支持 store 与 key 使用不同口令，因此只调用 keytool -storepasswd（它同时更新私钥保护口令），
不调用 -keypasswd（对 PKCS12 会报 "Different store and key passwords not supported"）。
全程不生成新密钥对、不改动证书，旧版 APK 仍可覆盖安装。

【关于口令存放，请先阅读】
轮换成功后，新口令会写入 D:\桌面\工作\解压工具\V5\android\source\keystore.properties。
该文件只是被 .gitignore 排除在 Git 之外，本身是【明文】，没有加密，任何能读该目录的进程或用户都能看到。
如需更强保护，可不依赖该文件，改用环境变量 DO_STORE_PASS / DO_KEY_PASS 在构建时临时注入。

脚本执行的检查项：
 1. keytool / apksigner / java / PropsTool / 原 Release APK / 密钥库 / 配置目录 是否齐全
 2. 备份后与原库 SHA-256 是否一致（不一致立即中止，原库不动）
 3. 能否读取轮换前 APK 的证书 SHA-256（读不到立即中止，不留空基准）
 4. 别名 xiaoyao12740 是否存在且为 PrivateKeyEntry
 5. 轮换后新口令能否读取密钥库、别名与私钥条目是否仍在
 6. 配置写入后用 java.util.Properties 回读，逐项比对（不打印口令）
 7. keystore.properties 是否被 Git 跟踪、.gitignore 规则是否真的命中
#>

$ErrorActionPreference = 'Stop'

$keystore  = 'D:\AndroidDev\xiaoyao12740-release.jks'
$keytool   = 'D:\AndroidDev\jdk17\jdk-17.0.20.1+1\bin\keytool.exe'
$apksigner = 'D:\AndroidDev\android-sdk\build-tools\34.0.0\apksigner.bat'
$javaExe   = 'D:\AndroidDev\jdk17\jdk-17.0.20.1+1\bin\java.exe'
$propsTool = 'D:\桌面\工作\解压工具\V5\android\source\tools\PropsTool.java'
$propsPath = 'D:\桌面\工作\解压工具\V5\android\source\keystore.properties'
$apkPath   = 'D:\桌面\工作\解压工具\V5\android\source\app\build\outputs\apk\release\app-release.apk'
$repoRoot  = 'D:\桌面\工作\解压工具\V5'
$alias     = 'xiaoyao12740'

function Clear-Secrets {
    $env:DO_OLD_STOREPASS = $null
    $env:DO_NEW_STOREPASS = $null
    $env:DO_STORE_FILE    = $null
    $env:DO_STORE_PASS    = $null
    $env:DO_KEY_ALIAS     = $null
    $env:DO_KEY_PASS      = $null
}

function Stop-Clean([string]$msg) {
    Clear-Secrets
    Write-Host ''
    Write-Host $msg -ForegroundColor Red
    Write-Host '密钥库当前状态：未修改（口令仍是原值）。可直接重新运行本脚本。' -ForegroundColor Yellow
    exit 1
}

# ---------- 0. 前置检查 ----------
$need = [ordered]@{
    'keytool'          = $keytool
    'apksigner'        = $apksigner
    'java'             = $javaExe
    'Properties 工具'   = $propsTool
    '密钥库'            = $keystore
    '原 Release APK'    = $apkPath
}
foreach ($k in $need.Keys) {
    if (-not (Test-Path -LiteralPath $need[$k])) { Stop-Clean "缺少${k}：$($need[$k])。未做任何修改，已终止。" }
}
$propsDir = Split-Path -LiteralPath $propsPath -Parent
if (-not (Test-Path -LiteralPath $propsDir)) { Stop-Clean "配置目录不存在：$propsDir。未做任何修改，已终止。" }
Write-Host '前置检查通过（keytool / apksigner / java / PropsTool / 密钥库 / APK / 配置目录）' -ForegroundColor Green

# ---------- 1. 备份并校验 SHA-256 ----------
$stamp = Get-Date -Format 'yyyyMMdd_HHmmss'
$backupDir = "D:\AndroidDev\keystore_backup_$stamp"
New-Item -ItemType Directory -Path $backupDir -Force | Out-Null
$backup = Join-Path $backupDir (Split-Path -LiteralPath $keystore -Leaf)
Copy-Item -LiteralPath $keystore -Destination $backup -Force
$h1 = (Get-FileHash -LiteralPath $keystore -Algorithm SHA256).Hash
$h2 = (Get-FileHash -LiteralPath $backup   -Algorithm SHA256).Hash
if ($h1 -ne $h2) { Stop-Clean "备份校验失败（原库 $h1 / 备份 $h2）。原库未被修改，已终止。" }
Write-Host "备份完成且 SHA-256 一致：$backup" -ForegroundColor Green
Write-Host "  原库 SHA-256 = $h1"

# ---------- 2. 轮换前证书指纹（读不到即中止） ----------
$oldFp = $null
try {
    $certOut = & $apksigner verify --print-certs $apkPath 2>&1
    $fpLine = $certOut | Select-String -Pattern 'SHA-256 digest' | Select-Object -First 1
    if ($fpLine) { $oldFp = ($fpLine.ToString() -replace '^\s*Signer #1 certificate SHA-256 digest:\s*', '').Trim() }
} catch { $oldFp = $null }
if ([string]::IsNullOrWhiteSpace($oldFp)) {
    Stop-Clean "无法从 $apkPath 读取证书 SHA-256，缺少轮换后的比对基准。未做任何修改，已终止。"
}
Write-Host "轮换前证书 SHA-256：$oldFp" -ForegroundColor Cyan

# ---------- 3. 读取当前口令 ----------
function Read-Secret([string]$prompt) {
    $sec = Read-Host -AsSecureString $prompt
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

$oldPwd = Read-Secret '请输入【当前】storePassword（输入不回显）'
if ([string]::IsNullOrEmpty($oldPwd)) { Stop-Clean '未输入当前口令，已终止（密钥库未修改）。' }

# ---------- 4. 校验别名与条目类型 ----------
$env:DO_OLD_STOREPASS = $oldPwd
$entry = & $keytool -J-Duser.language=en -list -alias $alias -keystore $keystore -storetype PKCS12 -storepass:env DO_OLD_STOREPASS 2>&1
if ($LASTEXITCODE -ne 0) {
    Stop-Clean "无法用当前口令读取别名 $alias（口令错误或别名不存在）。密钥库未修改，已终止。"
}
if (-not ($entry -match 'PrivateKeyEntry')) {
    Stop-Clean "别名 $alias 不是 PrivateKeyEntry。密钥库未修改，已终止。"
}
Write-Host "别名 $alias 存在且为 PrivateKeyEntry" -ForegroundColor Green

# ---------- 5. 读取并校验新口令 ----------
$newPwd = Read-Secret '请输入【新】storePassword（输入不回显）'
$again  = Read-Secret '请再次输入【新】storePassword 以确认'
if ($newPwd -ne $again)   { Stop-Clean '两次输入的新口令不一致，已终止（密钥库未修改）。' }
if ($newPwd.Length -lt 8) { Stop-Clean '新口令至少 8 位，已终止（密钥库未修改）。' }
if ($newPwd -eq $oldPwd)  { Stop-Clean '新旧口令相同，已终止（密钥库未修改）。' }

# ---------- 6. 执行轮换 ----------
$env:DO_NEW_STOREPASS = $newPwd
Write-Host ''
Write-Host '正在轮换 PKCS12 口令…' -ForegroundColor Yellow
& $keytool -storepasswd -keystore $keystore -storetype PKCS12 -storepass:env DO_OLD_STOREPASS -new:env DO_NEW_STOREPASS
if ($LASTEXITCODE -ne 0) {
    Clear-Secrets
    Write-Host ''
    Write-Host "keytool 轮换失败（退出码 $LASTEXITCODE）。" -ForegroundColor Red
    Write-Host '密钥库当前状态：不确定是否已改写。' -ForegroundColor Yellow
    Write-Host "恢复方法：Copy-Item '$backup' '$keystore' -Force" -ForegroundColor Yellow
    exit 1
}
Write-Host '口令已改写，正在校验…' -ForegroundColor Green

# ---------- 7. 新口令校验 ----------
$null = & $keytool -J-Duser.language=en -list -keystore $keystore -storetype PKCS12 -storepass:env DO_NEW_STOREPASS 2>&1
if ($LASTEXITCODE -ne 0) {
    Clear-Secrets
    Write-Host '用新口令无法读取密钥库。' -ForegroundColor Red
    Write-Host "恢复方法：Copy-Item '$backup' '$keystore' -Force（恢复后仍用原口令）" -ForegroundColor Yellow
    exit 1
}
$entry2 = & $keytool -J-Duser.language=en -list -alias $alias -keystore $keystore -storetype PKCS12 -storepass:env DO_NEW_STOREPASS 2>&1
if ($LASTEXITCODE -ne 0 -or -not ($entry2 -match 'PrivateKeyEntry')) {
    Clear-Secrets
    Write-Host "新口令可读库，但别名 $alias 或私钥条目异常。" -ForegroundColor Red
    Write-Host "恢复方法：Copy-Item '$backup' '$keystore' -Force" -ForegroundColor Yellow
    exit 1
}
Write-Host "新口令校验通过：库可读，别名 $alias 仍为 PrivateKeyEntry" -ForegroundColor Green

# ---------- 8. 写入配置并用 Properties 回读比对 ----------
$env:DO_STORE_FILE = ($keystore -replace '\\', '/')
$env:DO_STORE_PASS = $newPwd
$env:DO_KEY_ALIAS  = $alias
$env:DO_KEY_PASS   = $newPwd

& $javaExe $propsTool write $propsPath
if ($LASTEXITCODE -ne 0) {
    Clear-Secrets
    Write-Host '配置写入失败。' -ForegroundColor Red
    Write-Host '密钥库当前状态：口令已是新值，但 keystore.properties 未更新。' -ForegroundColor Yellow
    Write-Host '补救：重新运行本脚本并把【新口令】当作“当前口令”输入；或从备份恢复：' -ForegroundColor Yellow
    Write-Host "  Copy-Item '$backup' '$keystore' -Force" -ForegroundColor Yellow
    exit 1
}

Write-Host ''
Write-Host '回读比对（只显示字段名与长度，不显示口令）：' -ForegroundColor Cyan
& $javaExe $propsTool verify $propsPath
if ($LASTEXITCODE -ne 0) {
    Clear-Secrets
    Write-Host '配置回读比对未通过。' -ForegroundColor Red
    Write-Host '密钥库口令已是新值，配置文件与预期不一致，请勿直接构建，先人工核对 keystore.properties。' -ForegroundColor Yellow
    exit 1
}

# ---------- 9. Git 跟踪与忽略规则 ----------
Push-Location $repoRoot
try {
    $tracked = git ls-files --error-unmatch 'android/source/keystore.properties' 2>$null
    if ($tracked) {
        Write-Host '严重：keystore.properties 已被 Git 跟踪，口令存在泄露风险，请立即 git rm --cached 并检查历史。' -ForegroundColor Red
    } else {
        Write-Host '确认：keystore.properties 未被 Git 跟踪' -ForegroundColor Green
    }
    $ignoreRule = git check-ignore -v 'android/source/keystore.properties' 2>$null
    if ($ignoreRule) { Write-Host "忽略规则命中：$ignoreRule" -ForegroundColor Green }
    else { Write-Host '警告：.gitignore 未命中该文件，请补充规则后再提交。' -ForegroundColor Red }
} finally { Pop-Location }

Clear-Secrets

# ---------- 10. 收尾提示 ----------
Write-Host ''
Write-Host '口令轮换完成。' -ForegroundColor Green
Write-Host '提醒：keystore.properties 为本地明文文件（仅靠 .gitignore 隔离，未加密）。'
Write-Host "轮换前证书 SHA-256（重建后应完全一致）：$oldFp" -ForegroundColor Cyan
Write-Host ''
Write-Host '下一步：'
Write-Host '  1) 重建 Release：'
Write-Host '     $env:JAVA_HOME=''D:\AndroidDev\jdk17\jdk-17.0.20.1+1''; $env:ANDROID_HOME=''D:\AndroidDev\android-sdk'''
Write-Host '     & ''D:\AndroidDev\gradle\gradle-8.10.2\bin\gradle.bat'' -p ''D:\桌面\工作\解压工具\V5\android\source'' assembleRelease ''-Pandroid.overridePathCheck=true'''
Write-Host '  2) 核对指纹：'
Write-Host "     & '$apksigner' verify --print-certs '$apkPath'"
Write-Host '  3) 装到旧版设备上验证可覆盖安装（不卸载）。'
Write-Host ''
Write-Host "备份目录：$backupDir"
