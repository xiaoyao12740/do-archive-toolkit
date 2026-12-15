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

脚本执行的检查项（按执行顺序）：
 1. keytool / apksigner / java / PropsTool / 原 Release APK / 密钥库 / 配置目录 是否齐全
 2. 【修改密钥库之前】keystore.properties 未被 Git 跟踪，且 .gitignore 规则确实命中；
    任一条不满足立即中止，密钥库完全不动
 3. 备份后与原库 SHA-256 是否一致（不一致立即中止，原库不动）
 4. 能否读取轮换前 APK 的证书 SHA-256（读不到立即中止，不留空基准）
 5. 别名 xiaoyao12740 是否存在且为 PrivateKeyEntry
 6. 轮换后新口令能否读取密钥库、别名与私钥条目是否仍在
 7. 配置先写入临时文件，用 java.util.Properties 回读逐项比对，通过后才替换正式文件；
    替换后再回读一次。任何一步失败都不会留下半截配置
 8. 配置写入后【再】检查一次 Git 跟踪与忽略状态；失败则明确报“部分完成”，不打印成功

脚本不会自动执行 git rm、删除历史文件或改写 Git 历史，只报告问题与建议处理方式。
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
$propsRel  = 'android/source/keystore.properties'
$alias     = 'xiaoyao12740'

function Clear-Secrets {
    $env:DO_OLD_STOREPASS = $null
    $env:DO_NEW_STOREPASS = $null
    $env:DO_STORE_FILE    = $null
    $env:DO_STORE_PASS    = $null
    $env:DO_KEY_ALIAS     = $null
    $env:DO_KEY_PASS      = $null
}

# 密钥库尚未改动时使用
function Stop-Clean([string]$msg) {
    Clear-Secrets
    Write-Host ''
    Write-Host $msg -ForegroundColor Red
    Write-Host '密钥库当前状态：未修改（口令仍是原值）。可直接重新运行本脚本。' -ForegroundColor Yellow
    exit 1
}

# 密钥库已改动、后续步骤失败时使用：绝不打印“完成”
function Stop-Partial([string]$msg) {
    Clear-Secrets
    Write-Host ''
    Write-Host $msg -ForegroundColor Red
    Write-Host '本次结果：部分完成，不能当作成功。' -ForegroundColor Yellow
    Write-Host '密钥库当前状态：口令已是【新值】（storePassword 与私钥口令同时变更，PKCS12 不支持两者不同）。' -ForegroundColor Yellow
    Write-Host "配置文件状态：$propsPath —— 见上方提示，可能仍是旧口令或未更新。" -ForegroundColor Yellow
    Write-Host "从备份恢复（恢复后仍用原口令）：Copy-Item -LiteralPath '$backup' -Destination '$keystore' -Force" -ForegroundColor Yellow
    Write-Host "另一个选择：重新运行本脚本，把【新口令】当作“当前口令”输入，让配置对齐。" -ForegroundColor Yellow
    exit 1
}

function Read-Secret([string]$prompt) {
    $sec = Read-Host -AsSecureString $prompt
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

# 返回问题清单（空数组 = 安全）。git 不可用也算问题，按失败关闭处理。
function Get-ConfigGitIssues {
    $issues = New-Object System.Collections.ArrayList
    Push-Location $repoRoot
    try {
        git ls-files --error-unmatch $propsRel *> $null
        if ($LASTEXITCODE -eq 0) {
            [void]$issues.Add("keystore.properties 已被 Git 跟踪（口令会随提交外泄到远端）")
        }
        git check-ignore -q $propsRel *> $null
        if ($LASTEXITCODE -ne 0) {
            [void]$issues.Add(".gitignore 未命中 $propsRel（文件可能被误提交）")
        }
    } catch {
        [void]$issues.Add("无法执行 git（$($_.Exception.Message)），不能在改动密钥库前确认配置隔离状态")
    } finally { Pop-Location }
    return @($issues)
}

function Show-GitIssues([string[]]$issues) {
    foreach ($i in $issues) { Write-Host "  ✘ $i" -ForegroundColor Red }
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

# ---------- 0.5 Git 隔离检查（必须在改动密钥库之前） ----------
$gitIssues = Get-ConfigGitIssues
if ($gitIssues.Count -gt 0) {
    Write-Host ''
    Write-Host '中止：配置文件的 Git 隔离不可靠，不能开始口令轮换。' -ForegroundColor Red
    Show-GitIssues $gitIssues
    Write-Host '建议处理（本脚本不会自动执行，请人工确认后再操作）：' -ForegroundColor Yellow
    Write-Host "  1) 若已被跟踪：git rm --cached $propsRel （只取消跟踪，保留本地文件），然后提交并推送" -ForegroundColor Yellow
    Write-Host '  2) 若已被跟踪且曾推送过：口令已进入远端历史，需按泄露处理——换口令后清理历史或改用新密钥库' -ForegroundColor Yellow
    Write-Host '  3) 若忽略规则未命中：在 .gitignore 补充 android/source/keystore.properties 并确认 git check-ignore 有输出' -ForegroundColor Yellow
    Stop-Clean ''
}
Write-Host 'Git 隔离检查通过：keystore.properties 未被跟踪，忽略规则已命中' -ForegroundColor Green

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
    Write-Host "恢复方法：Copy-Item -LiteralPath '$backup' -Destination '$keystore' -Force" -ForegroundColor Yellow
    exit 1
}
Write-Host '口令已改写，正在校验…' -ForegroundColor Green

# ---------- 7. 新口令校验 ----------
$null = & $keytool -J-Duser.language=en -list -keystore $keystore -storetype PKCS12 -storepass:env DO_NEW_STOREPASS 2>&1
if ($LASTEXITCODE -ne 0) {
    Stop-Partial '用新口令无法读取密钥库。'
}
$entry2 = & $keytool -J-Duser.language=en -list -alias $alias -keystore $keystore -storetype PKCS12 -storepass:env DO_NEW_STOREPASS 2>&1
if ($LASTEXITCODE -ne 0 -or -not ($entry2 -match 'PrivateKeyEntry')) {
    Stop-Partial "新口令可读库，但别名 $alias 或私钥条目异常。"
}
Write-Host "新口令校验通过：库可读，别名 $alias 仍为 PrivateKeyEntry" -ForegroundColor Green

# ---------- 8. 配置：临时文件写入 → 回读比对 → 替换正式文件 → 再回读 ----------
$env:DO_STORE_FILE = ($keystore -replace '\\', '/')
$env:DO_STORE_PASS = $newPwd
$env:DO_KEY_ALIAS  = $alias
$env:DO_KEY_PASS   = $newPwd

$tmpProps = "$propsPath.tmp$PID"
if (Test-Path -LiteralPath $tmpProps) { Remove-Item -LiteralPath $tmpProps -Force }

& $javaExe $propsTool write $tmpProps
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $tmpProps)) {
    if (Test-Path -LiteralPath $tmpProps) { Remove-Item -LiteralPath $tmpProps -Force }
    Stop-Partial '配置临时文件写入失败，正式配置文件保持原样未动。'
}

Write-Host ''
Write-Host '临时配置回读比对（只显示字段名与长度，不显示口令）：' -ForegroundColor Cyan
& $javaExe $propsTool verify $tmpProps
if ($LASTEXITCODE -ne 0) {
    Remove-Item -LiteralPath $tmpProps -Force
    Stop-Partial '临时配置回读比对未通过，已删除临时文件，正式配置文件保持原样未动。'
}

try {
    Move-Item -LiteralPath $tmpProps -Destination $propsPath -Force
} catch {
    if (Test-Path -LiteralPath $tmpProps) { Remove-Item -LiteralPath $tmpProps -Force }
    Stop-Partial "临时配置已校验通过，但替换正式文件失败（$($_.Exception.Message)）。"
}

Write-Host ''
Write-Host '正式配置回读比对：' -ForegroundColor Cyan
& $javaExe $propsTool verify $propsPath
if ($LASTEXITCODE -ne 0) {
    Stop-Partial '正式配置文件回读未通过（文件已写入但内容与预期不一致），请先人工核对再构建。'
}
Write-Host '配置文件已更新并通过逐项比对' -ForegroundColor Green

# ---------- 9. Git 隔离复查（写入之后） ----------
$gitIssues2 = Get-ConfigGitIssues
if ($gitIssues2.Count -gt 0) {
    Write-Host ''
    Show-GitIssues $gitIssues2
    Stop-Partial '配置写入后 Git 隔离检查未通过。'
}
Write-Host 'Git 复查通过：配置文件未被跟踪，忽略规则仍命中' -ForegroundColor Green

Clear-Secrets

# ---------- 10. 收尾提示 ----------
Write-Host ''
Write-Host '口令轮换完成（全部检查通过）。' -ForegroundColor Green
Write-Host '提醒：keystore.properties 为本地明文文件（仅靠 .gitignore 隔离，未加密，未做任何加密处理）。'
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
