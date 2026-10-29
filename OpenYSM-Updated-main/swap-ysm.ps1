# 切换用户 26.3-瑶光天工 实例里的 OpenYSM 版本(只重命名和复制,绝不删除任何用户文件)。
#   .\swap-ysm.ps1                              2.6.6.14 -> 2.6.6.16
#   .\swap-ysm.ps1 -Rollback                    2.6.6.16 -> 2.6.6.14 (旧版以 .jar.off 保留,改回原名即可)
#   .\swap-ysm.ps1 -From 2.6.6.11 -To 2.6.6.12  任意两个版本(From 必须是 mods 里当前启用的版本)
#   .\swap-ysm.ps1 -Wait                        游戏仍在运行时不报错,等它完全退出后立刻切换
#   .\swap-ysm.ps1 -VersionName '26.3-Fabric 0.19.5'   切换另一个实例(默认 26.3-瑶光天工)
# 必须先完全退出游戏(Windows 下运行中的 jar 被占用)。游戏仍在运行且没加 -Wait 时,脚本会拒绝执行。
param(
    [string]$From = '2.6.6.14',
    [string]$To = '2.6.6.16',
    [string]$VersionName = '26.3-瑶光天工',
    [switch]$Rollback,
    [switch]$Wait
)
$ErrorActionPreference = 'Stop'
$verDir = Join-Path 'F:\我的世界主客户端\3Wind客户端\.minecraft\versions' $VersionName
$mods   = Join-Path $verDir 'mods'
$pubDir = 'E:\开发项目\瑶光\CSGO专属\构建'
function JarName([string]$v) { "[O][YSM模型]OpenYSM-fabric-$v-mc26.3.jar" }
$oldName = JarName $From
$newName = JarName $To
$newSrc  = Join-Path $pubDir $newName
$old = Join-Path $mods $oldName
$new = Join-Path $mods $newName

# 第二道守卫，和进程命令行无关：Java 在 Windows 上打开 jar 时带了"允许删除"的共享标志，所以游戏开着时改名并不会失败，
# 而且按 --gameDir 找进程偶尔会漏掉（2026-10-17 就漏过一次，切换发生在游戏运行期间）。
# 以独占方式打开当前启用的那个 jar：只要任何进程还开着它，这里就会失败。
function Test-JarInUse([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return $false }
    try {
        $fs = [System.IO.File]::Open($path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
        $fs.Close()
        return $false
    } catch {
        return $true
    }
}
# 回退时当前启用的是 $new，正向切换时是 $old
$activeJar = if ($Rollback) { $new } else { $old }

function Get-GameProcs {
    # 只认 --gameDir 指向这个实例的 java 进程(其他实例/测试客户端不受影响)
    @(Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
        Where-Object { $_.CommandLine -and $_.CommandLine.Contains('--gameDir ' + $verDir + ' ') })
}

# 注意：函数只返回一个进程时 PowerShell 会把单元素数组展开成标量，CimInstance 上的 .Count 是 $null，
# 守卫就失效了。所以每次调用都要再套一层 @()。
$running = @(Get-GameProcs)
$jarBusy = Test-JarInUse $activeJar
if ($running.Count -gt 0 -or $jarBusy) {
    $who = if ($running.Count -gt 0) { "PID " + ($running.ProcessId -join ',') } else { "没找到进程，但 $activeJar 被某个进程打开着" }
    if (-not $Wait) { throw ("$VersionName 还在运行 ($who)。请先完全退出游戏,或加 -Wait 等它退出后自动切换。") }
    Write-Host ("等待游戏退出 ($who) ...")
    while (@(Get-GameProcs).Count -gt 0 -or (Test-JarInUse $activeJar)) { Start-Sleep -Seconds 2 }
    Start-Sleep -Seconds 3   # 让文件句柄彻底释放
}

if (-not $Rollback) {
    if (-not (Test-Path -LiteralPath $newSrc)) { throw "找不到 $newSrc" }
    if (-not (Test-Path -LiteralPath $old))    { throw "mods 里没有 $oldName,当前状态不是预期的 $From,已中止" }
    if (Test-Path -LiteralPath $new)           { throw "mods 里已经有 $newName,已中止" }
    Rename-Item -LiteralPath $old -NewName ($oldName + '.off')
    Copy-Item -LiteralPath $newSrc -Destination $new
    "已切换到 $To (旧版保留为 $oldName.off)"
} else {
    # 回退:To 是当前部署的版本,From 是要回到的版本
    if (-not (Test-Path -LiteralPath ($old + '.off'))) { throw "找不到 $oldName.off,无法回退" }
    if (Test-Path -LiteralPath $new) { Remove-Item -LiteralPath $new }   # 只删 mods 里的副本;发布目录里的原件还在
    Rename-Item -LiteralPath ($old + '.off') -NewName $oldName
    "已回退到 $From"
}
"当前 mods 里的 YSM: " + ((Get-ChildItem -LiteralPath $mods -File | Where-Object { $_.Name -like '*OpenYSM*' } | ForEach-Object { $_.Name }) -join ', ')
