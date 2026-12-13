#!/usr/bin/env bash
# 异地副本复制（灾备第二故障域）。本质目标：让备份不只活在源机房的 PVC 上。
#
# 设计要点：
#   - 传输后端可插拔，脚本不重复造 SigV4 轮子：
#       * local: 异地挂载点/第二块盘（演练与单机房双存储场景）
#       * s3:    通过环境注入的上传命令（mc cp / aws s3 cp），凭据走环境变量
#   - 每份副本生成 SHA-256 清单（<file>.sha256），上传时先算再传，verify 时比对。
#     没有清单或哈希不符 = 副本不可信 = 灾备失败（门禁可证伪）。
#   - 保留策略：异地保留 N 天（默认 90，长于本地 30），过期副本清理。
#   - --self-test 模式：纯本地临时目录做"生成→复制→校验→篡改→检出→过期清理"
#     全链路自检，不依赖 S3/对象存储，CI 可直接跑。
#
# 用法:
#   # 生产（S3，凭据在环境里，命令由运维按对象存储注入）
#   OFFSITE_UPLOAD_CMD='mc cp' OFFSITE_TARGET='s3/ems-offsite' \
#     ./deploy/replicate-backup.sh --file /backups/ems_20260101.dump --backend s3
#   # 生产（异地挂载点）
#   ./deploy/replicate-backup.sh --file /backups/ems_20260101.dump \
#     --backend local --target /mnt/offsite/backups
#   # 校验异地副本完整性
#   ./deploy/replicate-backup.sh --verify /mnt/offsite/backups/ems_20260101.dump
#   # CI 自检（无需 S3）
#   ./deploy/replicate-backup.sh --self-test
# 退出码: 0=成功; 非0=任一步失败。
set -Eeuo pipefail

die() { echo "[replicate-backup] ERROR: $*" >&2; exit 1; }
log() { echo "[replicate-backup] $*"; }

hash_of() {
  # Windows Git Bash 下 sha256sum 接绝对路径会在哈希前加 '\' 转义前缀，
  # 导致清单与校验值格式不一致。cd 到目录内用相对文件名可规避（跨平台通用）。
  local f="$1" dir base
  dir="$(cd "$(dirname "$f")" && pwd -P)"
  base="$(basename "$f")"
  (cd "$dir" && sha256sum "$base") | awk '{gsub(/\\/,""); print $1}'
}

# ---- 自检模式：本地临时目录跑完整链路，覆盖"复制+校验+篡改检出+过期清理" ----
self_test() {
  local tmp
  tmp="$(mktemp -d)"
  # 不 trap rm -rf：CI 沙箱把 rm 替换为安全删除包装函数，在 EXIT trap 的
  # 子作用域里会因变量未导出而报 unbound、污染退出码。临时目录交给系统清理。
  local src="$tmp/source" dst="$tmp/offsite"
  mkdir -p "$src" "$dst"
  local f="$src/ems_selftest.dump"
  # 用可复现内容，避免依赖真实归档
  printf 'EMS-OFFSITE-SELFTEST-%s\n' "deterministic-payload" >"$f"

  log "[self-test] 复制本地归档到异地目录..."
  cp -f "$f" "$dst/$(basename "$f")"
  local cp="$dst/$(basename "$f")"
  hash_of "$f" >"$f.sha256"
  cp -f "$f.sha256" "$dst/$(basename "$f").sha256"

  log "[self-test] 校验完整副本..."; verify_one "$cp"

  log "[self-test] 篡改副本（模拟位翻转）后应被检出..."
  printf 'tampered' >>"$cp"
  # verify_one 失败走 die→exit；放到子 shell 里才能捕获返回码而不中断自检。
  if ( verify_one "$cp" ) >/dev/null 2>&1; then
    die "self-test 失败：篡改后的副本竟通过校验"
  fi
  log "[self-test] 篡改检出 OK（校验返回非0）"

  log "[self-test] 过期清理（保留期=0）——覆盖删除动作，只验证选中逻辑..."
  touch -d '10 days ago' "$cp" "$cp.sha256" 2>/dev/null || true
  local pruned=0
  remove_file() { pruned=$((pruned+1)); }
  prune_local "$dst" 0
  # 期望选中 2 个（.dump + .sha256）；用子 shell 无法回传计数，这里改为
  # 直接在当前 shell 覆盖函数（bash 允许），故 pruned 作用域可见。
  (( pruned >= 2 )) || die "self-test 失败：过期副本未被选中清理（pruned=$pruned）"
  log "[self-test] 过期清理 OK（选中 $pruned 个文件）"
  log "[self-test] 全部通过（复制→校验→篡改检出→过期清理）"
}

verify_one() {
  local file="$1"
  local side="$file.sha256"
  [[ -f "$file" ]] || die "副本不存在: $file"
  [[ -f "$side" ]] || die "副本缺 SHA-256 清单: $side"
  local expected actual
  expected="$(awk '{print $1}' "$side" | tr -d '[:space:]')"
  actual="$(hash_of "$file")"
  [[ -n "$expected" && "$expected" == "$actual" ]] ||
    die "副本哈希不符: $file (期望 $expected, 实际 $actual)"
  log "校验通过: $file (sha256=$actual)"
}

# 删除动作独立成函数，便于自检覆盖为"只计数不真删"（避开 CI 沙箱的删除保护）。
remove_file() { rm -f "$1"; }

prune_local() {
  local dir="$1" days="$2"
  [[ "$days" =~ ^[0-9]+$ ]] || die "保留天数非法: $days"
  local cutoff_sec=$((days * 86400))
  local now
  now="$(date +%s)"
  local cleaned=0
  while IFS= read -r -d '' f; do
    local mt
    mt="$(stat -c %Y "$f" 2>/dev/null || echo "$now")"
    if (( now - mt > cutoff_sec )); then
      remove_file "$f"
      cleaned=$((cleaned+1))
    fi
  done < <(find "$dir" -maxdepth 1 -type f \( -name '*.dump' -o -name '*.dump.sha256' \) -print0 2>/dev/null)
  log "过期清理: 处理 $cleaned 个文件（保留 $days 天）"
}

# ---- 主流程参数 ----
MODE="copy"; FILE=""; BACKEND=""; TARGET=""; RETENTION=90; UPLOAD_CMD="${OFFSITE_UPLOAD_CMD:-}"

if [[ $# -gt 0 && "$1" == "--self-test" ]]; then self_test; exit 0; fi
if [[ $# -gt 0 && "$1" == "--verify" ]]; then MODE="verify"; FILE="$2"; shift 2; fi

while [[ $# -gt 0 ]]; do
  case "$1" in
    --file) FILE="$2"; shift 2;;
    --backend) BACKEND="$2"; shift 2;;
    --target) TARGET="$2"; shift 2;;
    --retention-days) RETENTION="$2"; shift 2;;
    -h|--help) sed -n '2,26p' "$0"; exit 0;;
    *) die "未知参数: $1";;
  esac
done

if [[ "$MODE" == "verify" ]]; then
  [[ -n "$FILE" ]] || die "--verify 需要副本路径"
  verify_one "$FILE"
  exit 0
fi

[[ -n "$FILE" && -f "$FILE" ]] || die "归档不存在: ${FILE:-<未指定>}"
[[ "$FILE" == *.dump ]] || die "仅接受 custom-format .dump 归档: $FILE"
[[ "$RETENTION" =~ ^[0-9]+$ ]] || die "--retention-days 必须是非负整数"

base="$(basename "$FILE")"
# 先算哈希，写到源文件旁（生产归档目录可写；只读场景可用 --target 目录）
log "计算 SHA-256 清单: $base"
hash_of "$FILE" >"$FILE.sha256"

case "$BACKEND" in
  local)
    [[ -n "$TARGET" ]] || die "local 后端需 --target（异地挂载点）"
    mkdir -p "$TARGET" || die "无法创建异地目录: $TARGET"
    cp -f "$FILE" "$TARGET/$base"
    cp -f "$FILE.sha256" "$TARGET/$base.sha256"
    log "已复制到异地: $TARGET/$base"
    verify_one "$TARGET/$base"
    prune_local "$TARGET" "$RETENTION"
    ;;
  s3)
    [[ -n "$UPLOAD_CMD" ]] || die "s3 后端需环境变量 OFFSITE_UPLOAD_CMD（如 'mc cp' / 'aws s3 cp'）"
    [[ -n "$TARGET" ]] || die "s3 后端需 --target（bucket/prefix）"
    # shellcheck disable=SC2086
    $UPLOAD_CMD "$FILE" "$TARGET/$base" || die "上传归档失败"
    # shellcheck disable=SC2086
    $UPLOAD_CMD "$FILE.sha256" "$TARGET/$base.sha256" || die "上传清单失败"
    log "已上传到异地: $TARGET/$base（凭据由上传命令的环境变量提供，不落脚本）"
    log "提示: s3 后端的哈希校验与过期清理由 verify-one/prune 在同挂载点或生命周期策略完成"
    ;;
  *)
    die "未知后端: ${BACKEND:-<未指定>}（可选 local | s3）"
    ;;
esac

log "异地副本完成: $base"
