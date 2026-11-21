# Restore a PostgreSQL custom-format archive in a new loopback database cluster.
# Use PostgreSQL binaries and extensions matching the source. Supply -TimescaleVersion for TimescaleDB archives.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$PgBin,
    [Parameter(Mandatory)][string]$Archive,
    [Parameter(Mandatory)][string]$EvidenceDir,
    [Parameter(Mandatory)][ValidatePattern('^[0-9]+(\.[0-9]+)*$')][string]$ExpectedVersion,
    [ValidateRange(1024, 65535)][int]$Port = 15492,
    [ValidatePattern('^[0-9]+\.[0-9]+\.[0-9]+$')][string]$TimescaleVersion,
    [ValidatePattern('^[A-Za-z_][A-Za-z0-9_-]{0,62}$')][string[]]$SourceJobRole = @(),
    [string]$CheckSql
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$PgBin = (Resolve-Path -LiteralPath $PgBin).Path
$Archive = (Resolve-Path -LiteralPath $Archive).Path
$jobDir = Join-Path (Resolve-Path -LiteralPath $EvidenceDir).Path ('restore-' + [guid]::NewGuid().ToString('N'))
$cluster = Join-Path $jobDir 'pgdata'
$serverLog = Join-Path $jobDir 'postgres.log'
$restoreLog = Join-Path $jobDir 'restore.log'
$verifyLog = Join-Path $jobDir 'verify.log'
$role = 'postgres'
$db = 'archive_rehearsal'
$connection = @('-h', '127.0.0.1', '-p', $Port, '-U', $role, '-w')
if ($CheckSql) { $CheckSql = (Resolve-Path -LiteralPath $CheckSql).Path }

function Invoke-PgTool([string]$Tool, [string[]]$Arguments) {
    & (Join-Path $PgBin $Tool) @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Tool exited with code $LASTEXITCODE" }
}

function Invoke-LoggedPgTool([string]$Tool, [string[]]$Arguments, [string]$Log) {
    # Windows PowerShell can surface native stderr as ErrorRecord objects, even for progress.
    $ErrorActionPreference = 'Continue'
    & (Join-Path $PgBin $Tool) @Arguments 2>&1 |
        ForEach-Object { $_.ToString() } |
        Out-File -LiteralPath $Log -Append -Encoding UTF8 -ErrorAction Stop
    if ($LASTEXITCODE -ne 0) { throw "$Tool exited with code $LASTEXITCODE. See $Log" }
}

function Wait-PgReady {
    $readyLog = Join-Path $jobDir 'pg-isready.log'
    $ErrorActionPreference = 'Continue'
    for ($attempt = 0; $attempt -lt 20; $attempt++) {
        & (Join-Path $PgBin 'pg_isready.exe') -h 127.0.0.1 -p $Port -t 1 -U $role -d postgres 2>&1 |
            ForEach-Object { $_.ToString() } |
            Out-File -LiteralPath $readyLog -Append -Encoding UTF8 -ErrorAction Stop
        if ($LASTEXITCODE -eq 0) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "PostgreSQL on port $Port never became ready. See $jobDir"
}

New-Item -ItemType Directory -Path $jobDir | Out-Null
Invoke-PgTool 'initdb' @('-D', $cluster, '-U', $role, '-A', 'trust', '--encoding=UTF8', '--no-locale') | Out-File (Join-Path $jobDir 'initdb.log')
$pidFile = Join-Path $cluster 'postmaster.pid'
try {
    $serverOptions = "-h 127.0.0.1 -p $Port"
    if ($TimescaleVersion) { $serverOptions += ' -c shared_preload_libraries=timescaledb' }
    # The detached PostgreSQL server inherits pg_ctl's handles on Windows. Redirect to
    # files and probe readiness independently so waiting on the launcher cannot hang.
    $startArgs = @('start', '-D', ('"{0}"' -f $cluster), '-l', ('"{0}"' -f $serverLog),
        '-w', '-t', '20', '-o', ('"{0}"' -f $serverOptions))
    Start-Process -FilePath (Join-Path $PgBin 'pg_ctl.exe') -ArgumentList $startArgs `
        -NoNewWindow -RedirectStandardOutput (Join-Path $jobDir 'pg-ctl.log') `
        -RedirectStandardError (Join-Path $jobDir 'pg-ctl-error.log')
    Wait-PgReady
    $actualCluster = (Invoke-PgTool 'psql' ($connection + @('-X', '-d', 'postgres', '-Atq', '-c', 'SHOW data_directory'))).Trim()
    if ((Resolve-Path -LiteralPath $actualCluster).Path -ne (Resolve-Path -LiteralPath $cluster).Path) {
        throw "Port $Port does not belong to the rehearsal cluster"
    }
    Invoke-PgTool 'createdb' ($connection + @('--maintenance-db=postgres', $db))
    $psqlArgs = $connection + @('-X', '-d', $db, '-v', 'ON_ERROR_STOP=1')
    if ($TimescaleVersion) {
        # TimescaleDB stores original job owners as role names inside its catalog data.
        foreach ($jobOwner in ($SourceJobRole | Select-Object -Unique)) {
            if ($jobOwner -ceq $role) { continue }
            Invoke-PgTool 'psql' ($psqlArgs + @('-c', ('CREATE ROLE "' + $jobOwner + '" NOLOGIN'))) | Out-Null
        }
        Invoke-PgTool 'psql' ($psqlArgs + @('-c', "CREATE EXTENSION timescaledb VERSION '$TimescaleVersion'")) | Out-Null
        Invoke-PgTool 'psql' ($psqlArgs + @('-c', 'SELECT timescaledb_pre_restore()')) | Out-Null
    }
    $restoreArgs = $connection + @('-d', $db, '--no-owner', '--no-privileges', '--exit-on-error', '--verbose', $Archive)
    Invoke-LoggedPgTool 'pg_restore' $restoreArgs $restoreLog
    if ($TimescaleVersion) {
        Invoke-PgTool 'psql' ($psqlArgs + @('-c', 'SELECT timescaledb_post_restore()')) | Out-Null
    }
    $versionQuery = 'SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1'
    $actualVersion = (Invoke-PgTool 'psql' ($psqlArgs + @('-Atq', '-c', $versionQuery))).Trim()
    if ($actualVersion -ne $ExpectedVersion) { throw "Expected schema $ExpectedVersion, restored $actualVersion" }
    $failures = (Invoke-PgTool 'psql' ($psqlArgs + @('-Atq', '-c', 'SELECT count(*) FROM flyway_schema_history WHERE NOT success'))).Trim()
    if ($failures -ne '0') { throw 'Restored Flyway history contains failed migrations' }
    "flyway=$actualVersion failedMigrations=$failures" | Set-Content -LiteralPath $verifyLog -Encoding UTF8
    if ($CheckSql) {
        Invoke-LoggedPgTool 'psql' ($psqlArgs + @('-f', $CheckSql)) $verifyLog
    }
    "Archive restored and verified at schema $actualVersion. Evidence: $jobDir"
} finally {
    if (Test-Path -LiteralPath $pidFile) {
        Invoke-PgTool 'pg_ctl' @('stop', '-D', $cluster, '-m', 'fast', '-w', '-t', '20') | Out-Null
    }
}
