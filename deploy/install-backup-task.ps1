# EMS 数据库备份任务计划安装器（M4.3 补强，2026-11-21）
# 用途: 注册每日 02:00 的计划任务调用 backup-rotation.ps1，弥补"脚本有了但没人装"的缺口
# 用法: .\install-backup-task.ps1 -PgDumpPath "C:\pg\bin\pg_dump.exe" -DbUrl "energy_ems" `
#        -BackupDir "D:\ems-backup" -TaskUser "SYSTEM"
# 权限: 备份只需「读 PG + 写备份目录」。最小权限推荐 -TaskUser "LocalService"
#       （备份目录给 LocalService 写 ACL + PG 用只读备份角色）；SYSTEM 是全权限兜底，
#       会以 SYSTEM 级读 PGPASSWORD 环境变量，仅在内网受控主机且明确接受时使用。
# 编码: 本文件为 UTF-8 with BOM——Windows PowerShell 5.1 对无 BOM 的 UTF-8 按 ANSI
#       解析会碎在中文注释上（ParseFile UnexpectedToken），BOM 是 5.1/7 双兼容的前提。
# 凭据: 不接收任何密码参数。任务以 -TaskUser 身份运行，PGPASSWORD 须由该账户的用户级
#       环境变量提供（setx / 系统属性），计划任务继承用户环境。
# 卸载: Uninstall-ScheduledTask -TaskName "EMS-DB-Backup" 或 schtasks /Delete /TN EMS-DB-Backup /F
# 变更即决策门: 此脚本注册的是生产定时写操作（备份覆盖旧档），首次安装前应人工确认参数。
param(
    [Parameter(Mandatory = $true)][string]$PgDumpPath,
    [Parameter(Mandatory = $true)][string]$DbUrl,
    [Parameter(Mandatory = $true)][string]$BackupDir,
    [int]$RetentionDays = 30,
    # 运行账户：仅接受 SYSTEM/LocalService/NetworkService（ServiceAccount 登录类型的合法值，
    # 无凭据注册）。要用自己的域/本地账户请人工注册并处理凭据，本脚本不代管密码。
    [ValidateSet("SYSTEM", "LocalService", "NetworkService")][string]$TaskUser = "SYSTEM",
    [string]$TaskName = "EMS-DB-Backup",
    # 每日备份时刻（默认 02:00，与 platform-ops.md 约定一致）
    [ValidatePattern("^([01]\d|2[0-3]):[0-5]\d$")][string]$Time = "02:00"
)

$ErrorActionPreference = "Stop"

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$backupScript = Join-Path $scriptDir "backup-rotation.ps1"
if (-not (Test-Path $backupScript)) {
    Write-Error "找不到 $backupScript：安装器与备份脚本须同目录部署"
}

# 任务参数原样进 schtasks（不含任何密码）；PowerShell 适配器包装以支持 $LASTEXITCODE 语义
$actionArgs = "-NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$backupScript`" -PgDumpPath `"$PgDumpPath`" -DbUrl `"$DbUrl`" -BackupDir `"$BackupDir`" -RetentionDays $RetentionDays"

$action = New-ScheduledTaskAction -Execute "powershell.exe" -Argument $actionArgs
$trigger = New-ScheduledTaskTrigger -Daily -At $Time
# 电池/空闲不阻塞：服务器场景备份不能因电源策略跳过；错过窗口（关机）开机后尽快补跑
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 2)
$principal = New-ScheduledTaskPrincipal -UserId $TaskUser -LogonType ServiceAccount -RunLevel Limited

# 先完整构建任务对象、后落注册：参数校验或对象构造失败时，既有任务保持原样，
# 不会出现「旧任务已删、新任务没建成」的备份空窗。
try {
    Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger `
        -Settings $settings -Principal $principal -Description "EMS 数据库 pg_dump 每日备份 + 30 天轮转（deploy/backup-rotation.ps1）" -ErrorAction Stop | Out-Null
} catch [Microsoft.Management.Infrastructure.CimException] {
    # 已存在同名任务：Set-ScheduledTask 原地替换定义（保持已注册状态，失败不动旧任务）
    if ($_.Exception.Message -notmatch "already exists|已存在") { throw }
    Set-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger `
        -Settings $settings -Principal $principal | Out-Null
    Write-Output "已更新既有任务 $TaskName（参数变更，原地替换）"
}

Write-Output "已注册计划任务 $TaskName（每日 $Time，账户 $TaskUser）"
Write-Output "下一步（人工执行一次验证）: Start-ScheduledTask -TaskName $TaskName; 5 分钟后查看 $BackupDir"
Write-Output "注意: 运行账户须能读到 PGPASSWORD 环境变量（SYSTEM=系统级变量；普通账户=该账户用户级变量）"
