# EMS 数据库备份轮转脚本（M4.3）
# 用途: pg_dump 全量备份 + 30 天保留轮转; 生产 cron/任务计划每日 02:00 调用
# 用法: .\backup-rotation.ps1 -PgDumpPath "C:\pg\bin\pg_dump.exe" -DbUrl "energy_ems" -BackupDir "D:\ems-backup"
# 注意: 凭据从环境变量 PGPASSWORD 读取, 不入脚本不入任务计划参数
param(
    [Parameter(Mandatory = $true)][string]$PgDumpPath,
    [Parameter(Mandatory = $true)][string]$DbUrl,
    [Parameter(Mandatory = $true)][string]$BackupDir,
    [int]$RetentionDays = 30
)

$ErrorActionPreference = "Stop"
if (-not $env:PGPASSWORD) {
    Write-Error "PGPASSWORD 未设置: 备份凭据须走环境变量, 不落脚本"
}

New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null

$stamp = Get-Date -Format "yyyyMMdd_HHmmss"
$file = Join-Path $BackupDir "ems_${stamp}.dump"

# 全量自定义格式 dump(可并行恢复, 支持单表抽取)
& $PgDumpPath -Fc -d $DbUrl -f $file
if ($LASTEXITCODE -ne 0) {
    Write-Error "pg_dump 失败 exit=$LASTEXITCODE"
}
$size = (Get-Item $file).Length
Write-Output "备份完成: $file ($([math]::Round($size/1MB,2)) MB)"

# 校验: dump 头部可读(pg_restore -l 不报错才算成功)
& ($PgDumpPath -replace 'pg_dump', 'pg_restore') -l $file > $null 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Error "备份校验失败(头不可读), 保留文件供人工检查: $file"
}

# 轮转: 超保留期的删除
$cutoff = (Get-Date).AddDays(-$RetentionDays)
Get-ChildItem $BackupDir -Filter "ems_*.dump" |
    Where-Object { $_.LastWriteTime -lt $cutoff } |
    ForEach-Object {
        Remove-Item $_.FullName
        Write-Output "过期清理: $($_.Name)"
    }

# 恢复演练提示(季度执行): pg_restore -d energy_ems_restore_test <file>
Write-Output "提示: 季度恢复演练 pg_restore 到临时库验证可恢复性"
