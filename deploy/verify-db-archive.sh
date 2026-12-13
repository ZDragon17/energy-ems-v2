#!/usr/bin/env bash
# 归档恢复演练（跨平台 bash 版，与 verify-db-archive.ps1 等价，CI/Linux/macOS 可用）。
#
# 本质目标：证明"备份能被还原成可用系统"，而不是"备份文件存在"。
# 做法：initdb 一个只监听本机的隔离临时集群 → pg_restore 完整归档 →
#       TimescaleDB pre/post_restore → 校验 Flyway 版本/失败记录/业务断言。
# 为什么必须隔离集群而不是 in-place --clean：TimescaleDB  hypertable 的
#       _timescaledb_internal._hyper_* chunk 触发器在 --clean 重建时会大量报
#       "relation does not exist"（实测 164 处），并最终导致 flyway 历史与
#       schema 状态撕裂。全新集群 + timescaledb_pre_restore 才是官方恢复路径。
#
# 用法:
#   ./deploy/verify-db-archive.sh \
#       --pgbin /usr/lib/postgresql/16/bin \
#       --archive /backups/ems_20260101.dump \
#       --evidence-dir /tmp/restore-evidence \
#       --expected-version 87 \
#       --timescale-version 2.32.0 \
#       [--check-sql deploy/restore-check.sql] [--source-job-role energy] [--port 15492]
#
# --source-job-role 必须给出归档内 TimescaleDB 后台作业引用的所有角色名（不含 postgres）。
#   遗漏会导致 pg_restore 在 COPY bgw_job 时以 `role "xxx" does not exist` 失败
#   （实测：energy 库归档缺 energy 角色 → restore 卡死/退出）。角色以 NOLOGIN 创建即可。
# 退出码: 0=恢复并校验通过; 非0=任一步失败（脚本会打印证据目录）。
set -Eeuo pipefail

die() { echo "[verify-db-archive] ERROR: $*" >&2; exit 1; }
log() { echo "[verify-db-archive] $*"; }

PGBIN=""; ARCHIVE=""; EVIDENCE_DIR=""; EXPECTED_VERSION=""; CHECK_SQL=""; TIMESCALE_VERSION=""
SOURCE_JOB_ROLES=()
PORT=15492; ROLE=postgres; DB=archive_rehearsal

while [[ $# -gt 0 ]]; do
  case "$1" in
    --pgbin) PGBIN="$2"; shift 2;;
    --archive) ARCHIVE="$2"; shift 2;;
    --evidence-dir) EVIDENCE_DIR="$2"; shift 2;;
    --expected-version) EXPECTED_VERSION="$2"; shift 2;;
    --timescale-version) TIMESCALE_VERSION="$2"; shift 2;;
    --check-sql) CHECK_SQL="$2"; shift 2;;
    --source-job-role) SOURCE_JOB_ROLES+=("$2"); shift 2;;
    --port) PORT="$2"; shift 2;;
    -h|--help) sed -n '2,20p' "$0"; exit 0;;
    *) die "未知参数: $1";;
  esac
done

[[ -n "$PGBIN" && -n "$ARCHIVE" && -n "$EVIDENCE_DIR" && -n "$EXPECTED_VERSION" ]] ||
  die "必填参数缺失: --pgbin --archive --evidence-dir --expected-version"
[[ "$EXPECTED_VERSION" =~ ^[0-9]+$ ]] || die "--expected-version 必须是纯数字"
[[ "$PORT" =~ ^[0-9]+$ ]] && (( PORT >= 1024 && PORT <= 65535 )) || die "--port 必须在 1024..65535"
[[ -d "$PGBIN" ]] || die "PGBIN 目录不存在: $PGBIN"
[[ -f "$ARCHIVE" ]] || die "归档不存在: $ARCHIVE"
mkdir -p "$EVIDENCE_DIR"
EVIDENCE_DIR="$(cd "$EVIDENCE_DIR" && pwd -P)"
ARCHIVE="$(cd "$(dirname "$ARCHIVE")" && pwd -P)/$(basename "$ARCHIVE")"

for tool in initdb pg_ctl pg_isready createdb psql pg_restore; do
  [[ -x "$PGBIN/$tool" || -x "$PGBIN/$tool.exe" ]] || die "缺少 PG 工具: $PGBIN/$tool"
done
[[ -n "$CHECK_SQL" && ! -f "$CHECK_SQL" ]] && die "校验 SQL 不存在: $CHECK_SQL"

JOB_DIR="$EVIDENCE_DIR/restore-$(date +%s%N)"
CLUSTER="$JOB_DIR/pgdata"
mkdir -p "$JOB_DIR"
log "证据目录: $JOB_DIR"

CONN=(-h 127.0.0.1 -p "$PORT" -U "$ROLE" -w)
PSQL=("$PGBIN/psql" "${CONN[@]}" -X -v ON_ERROR_STOP=1)

cleanup() {
  if [[ -f "$CLUSTER/postmaster.pid" ]]; then
    "$PGBIN/pg_ctl" -D "$CLUSTER" stop -m fast -w -t 20 >"$JOB_DIR/pg-stop.log" 2>&1 || true
  fi
}
trap cleanup EXIT

pgtool() {
  local tool="$1"; shift
  "$PGBIN/$tool" "$@"
}

log "初始化隔离集群 (initdb -A trust, UTF8)..."
initdb_extra=()
if [[ "$PORT" == "15492" && -n "${PGDATA_LOCALE:-}" ]]; then initdb_extra+=(--locale="$PGDATA_LOCALE"); fi
pgtool initdb -D "$CLUSTER" -U "$ROLE" -A trust --encoding=UTF8 --no-locale "${initdb_extra[@]}" \
  >"$JOB_DIR/initdb.log" 2>&1 || die "initdb 失败，见 $JOB_DIR/initdb.log"

log "启动临时集群 (port=$PORT, 仅 127.0.0.1)..."
server_opts="-h 127.0.0.1 -p $PORT"
if [[ -n "$TIMESCALE_VERSION" ]]; then server_opts+=" -c shared_preload_libraries=timescaledb"; fi
pgtool pg_ctl -D "$CLUSTER" -l "$JOB_DIR/postgres.log" -w -t 20 -o "$server_opts" start \
  >"$JOB_DIR/pg-ctl.log" 2>&1 || die "pg_ctl start 失败，见 $JOB_DIR/pg-ctl.log"

log "等待集群就绪并确认端口归属..."
ready=0
for _ in $(seq 1 40); do
  if pgtool pg_isready -h 127.0.0.1 -p "$PORT" -t 1 -U "$ROLE" -d postgres >"$JOB_DIR/pg-isready.log" 2>&1; then ready=1; break; fi
  sleep 0.25
done
(( ready == 1 )) || die "集群未就绪，见 $JOB_DIR/pg-isready.log"
actual_data_dir="$(pgtool psql "${CONN[@]}" -X -d postgres -Atq -c 'SHOW data_directory')"
[[ "$(cd "$actual_data_dir" && pwd -P)" == "$(cd "$CLUSTER" && pwd -P)" ]] ||
  die "端口 $PORT 不属于本次演练集群（实际 data_directory=$actual_data_dir），拒绝继续以免污染其它库"

pgtool createdb "${CONN[@]}" --maintenance-db=postgres "$DB" || die "createdb 失败"

if [[ -n "$TIMESCALE_VERSION" ]]; then
  [[ "$TIMESCALE_VERSION" =~ ^[0-9]+(\.[0-9]+)*$ ]] || die "--timescale-version 格式非法"
  log "准备 TimescaleDB $TIMESCALE_VERSION 恢复上下文..."
  # 归档内 bgw_job 等目录表以角色名存 owner；缺角色会让 pg_restore COPY 失败。
  # 去重后逐个以 NOLOGIN 建出（与 verify-db-archive.ps1 的 -SourceJobRole 等价）。
  for r in "${SOURCE_JOB_ROLES[@]}"; do
    [[ "$r" =~ ^[A-Za-z_][A-Za-z0-9_-]{0,62}$ ]] || die "角色名非法: $r"
    [[ "$r" == "$ROLE" ]] && continue
    "${PSQL[@]}" -d "$DB" -c "CREATE ROLE \"$r\" NOLOGIN" >/dev/null 2>&1 \
      && log "  已建归档作业角色: $r" \
      || log "  角色 $r 已存在或跳过（继续）"
  done
  "${PSQL[@]}" -d "$DB" -c "CREATE EXTENSION timescaledb VERSION '$TIMESCALE_VERSION'" >"$JOB_DIR/extension.log" 2>&1 \
    || die "CREATE EXTENSION timescaledb 失败，见 $JOB_DIR/extension.log"
  "${PSQL[@]}" -d "$DB" -c 'SELECT timescaledb_pre_restore()' >>"$JOB_DIR/extension.log" 2>&1 \
    || die "timescaledb_pre_restore 失败，见 $JOB_DIR/extension.log"
fi

log "执行 pg_restore（--exit-on-error, no-owner, no-privileges）..."
# 注意：归档路径 "$ARCHIVE" 必须作为最后一个位置参数传入——漏传会让 pg_restore
# 转而从 stdin 读取、表现为"进程在跑但无任何输出"的假死（开发中实测踩过）。
# 输出经管道到 tail 消费，避免 Windows Git Bash 下直接写文件的缓冲问题。
if ! pgtool pg_restore "${CONN[@]}" -d "$DB" --no-owner --no-privileges --exit-on-error "$ARCHIVE" 2>&1 | tail -n 20; then
  die "pg_restore 失败（见上方输出）"
fi

if [[ -n "$TIMESCALE_VERSION" ]]; then
  "${PSQL[@]}" -d "$DB" -c 'SELECT timescaledb_post_restore()' >>"$JOB_DIR/extension.log" 2>&1 \
    || die "timescaledb_post_restore 失败，见 $JOB_DIR/extension.log"
fi

log "校验 Flyway 版本与失败迁移..."
actual_version="$("${PSQL[@]}" -d "$DB" -Atq -c \
  'SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1')"
[[ "$actual_version" == "$EXPECTED_VERSION" ]] ||
  die "Flyway 版本不符: 期望 $EXPECTED_VERSION, 实际 $actual_version"
failed="$("${PSQL[@]}" -d "$DB" -Atq -c 'SELECT count(*) FROM flyway_schema_history WHERE NOT success')"
[[ "$failed" == "0" ]] || die "恢复后存在 $failed 条失败迁移"

if [[ -n "$CHECK_SQL" ]]; then
  log "执行业务断言: $CHECK_SQL"
  "${PSQL[@]}" -d "$DB" -f "$CHECK_SQL" >"$JOB_DIR/verify.log" 2>&1 \
    || die "业务断言失败，见 $JOB_DIR/verify.log"
fi

printf 'flyway=%s failedMigrations=%s\n' "$actual_version" "$failed" >"$JOB_DIR/summary.txt"
log "归档恢复并校验通过: flyway=$actual_version, 证据目录=$JOB_DIR"
