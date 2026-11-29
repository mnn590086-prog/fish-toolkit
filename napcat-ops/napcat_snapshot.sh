#!/usr/bin/env bash
# NapCat / QQ 登录态快照（清单 72）
# 为什么：环境重装/重置后 nt_db 与设备 GUID 一起丢，每次上号都被当成新设备、要扫码过短信。
# 做法：每天一个目录 /root/.dsh/napcat_snapshot/<YYYY-MM-DD>/，只拷登录相关小文件（不含媒体缓存），
#      保留最近 KEEP 天；bootstrap.sh 发现当天快照缺失会自动跑一次 backup 并提示。
# 用法：
#   napcat_snapshot.sh backup [YYYY-MM-DD]   # 备份（默认今天，同日重跑=覆盖重建）
#   napcat_snapshot.sh status                # 看有哪些快照
#   napcat_snapshot.sh restore [YYYY-MM-DD|latest]  # 恢复（原文件先存 .before-restore-<时间>）
#   napcat_snapshot.sh check                 # 当天快照是否齐全（bootstrap 用，缺就退出 1）
set -uo pipefail
ROOT=${SNAP_ROOT:-/root/.dsh/napcat_snapshot}
KEEP=${SNAP_KEEP:-7}
LOG=/root/.dsh/dsh_wechat/napcat_snapshot.log
Q=/root/.dsh/qq-moony
QQ=/root/.config/QQ
say(){ echo "$(date '+%F %T') $*" >> "$LOG"; }

# 只收登录相关：快速登录凭据、钉死的设备身份、账号、以及 QQ 的受信任设备库
FILES=(
  "$Q/quicklogin.env|qq-moony/quicklogin.env"
  "$Q/quicklogin.env.off|qq-moony/quicklogin.env.off"
  "$Q/guid_pin.env|qq-moony/guid_pin.env"
  "/opt/napcat/qq-number|opt-napcat/qq-number"
  "/etc/machine-id|etc/machine-id"
  "$QQ/machine-info|QQ/machine-info"
  "$QQ/global/nt_data/msf/machine-info|QQ/global-nt_data-msf-machine-info"
)
DIRS=(
  "$QQ/global/nt_db|QQ/global/nt_db"
  "$QQ/NapCat/data|QQ/NapCat/data"
)

do_backup(){
  local day mf line src rel size cnt=0 miss=0
  day=${1:-$(date +%F)}
  local dst="$ROOT/$day"
  mkdir -p "$dst" || { echo "建目录失败: $dst"; return 1; }
  chmod 700 "$ROOT" "$dst" 2>/dev/null
  mf="$dst/MANIFEST.txt"
  {
    echo "# NapCat 登录态快照 $day  $(date '+%F %T')"
    echo "# 只含登录相关文件；恢复用 napcat_snapshot.sh restore $day"
    echo "# 状态  大小  快照内路径  ← 源路径"
  } > "$mf"
  for line in "${FILES[@]}"; do
    src=${line%%|*}; rel=${line##*|}
    if [ -f "$src" ]; then
      mkdir -p "$dst/$(dirname "$rel")"
      if cp -a "$src" "$dst/$rel" 2>/dev/null; then
        size=$(stat -c %s "$dst/$rel" 2>/dev/null || echo 0)
        chmod 600 "$dst/$rel" 2>/dev/null
        echo "OK    ${size}B  $rel  ← $src" >> "$mf"; cnt=$((cnt+1))
      else
        echo "FAIL        $rel  ← $src" >> "$mf"; miss=$((miss+1))
      fi
    else
      echo "SKIP        $rel  ← $src（源不存在）" >> "$mf"; miss=$((miss+1))
    fi
  done
  for line in "${DIRS[@]}"; do
    src=${line%%|*}; rel=${line##*|}
    if [ -d "$src" ]; then
      mkdir -p "$dst/$rel"
      if cp -a "$src/." "$dst/$rel/" 2>/dev/null; then
        size=$(du -sh "$dst/$rel" 2>/dev/null | cut -f1)
        echo "OK    ${size}  $rel/  ← $src/" >> "$mf"; cnt=$((cnt+1))
      else
        echo "FAIL        $rel/  ← $src/" >> "$mf"; miss=$((miss+1))
      fi
    else
      echo "SKIP        $rel/  ← $src/（源不存在）" >> "$mf"; miss=$((miss+1))
    fi
  done
  # 每个账号一个 nt_db（nt_qq_<hash>/nt_db）
  local d name
  for d in "$QQ"/nt_qq_*/nt_db; do
    [ -d "$d" ] || continue
    name=$(basename "$(dirname "$d")")
    mkdir -p "$dst/QQ/$name"
    if cp -a "$d" "$dst/QQ/$name/nt_db" 2>/dev/null; then
      size=$(du -sh "$dst/QQ/$name/nt_db" 2>/dev/null | cut -f1)
      echo "OK    ${size}  QQ/$name/nt_db/  ← $d/" >> "$mf"; cnt=$((cnt+1))
    else
      echo "FAIL        QQ/$name/nt_db/  ← $d/" >> "$mf"; miss=$((miss+1))
    fi
  done
  chmod 600 "$mf" 2>/dev/null
  # 只保留最近 KEEP 个日期目录
  local old
  ls -1d "$ROOT"/[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9] 2>/dev/null | sort | head -n -"$KEEP" | while read -r old; do
    rm -rf "$old"; say "清理旧快照 $(basename "$old")"
  done
  local total; total=$(du -sh "$dst" 2>/dev/null | cut -f1)
  say "快照完成 $day：$cnt 项成功 / $miss 项跳过或失败，体积 $total"
  echo "快照目录: $dst"
  echo "成功 $cnt 项 / 跳过或失败 $miss 项，体积 $total"
  echo "--- MANIFEST ---"; cat "$mf"
  [ "$cnt" -gt 0 ] || { echo "没有可备份的登录文件，检查 $Q 与 $QQ 是否存在"; return 1; }
  return 0
}

do_status(){
  local d
  echo "快照根目录: $ROOT"
  if ! ls -1d "$ROOT"/*/ >/dev/null 2>&1; then echo "（还没有快照）"; return 1; fi
  for d in $(ls -1d "$ROOT"/[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9] 2>/dev/null | sort); do
    printf '%s  %s  %s 项\n' "$(basename "$d")" "$(du -sh "$d" 2>/dev/null | cut -f1)" "$(grep -c '^OK' "$d/MANIFEST.txt" 2>/dev/null || echo 0)"
  done
}

do_restore(){
  local day=${1:-latest} dst
  if [ "$day" = "latest" ]; then
    dst=$(ls -1d "$ROOT"/[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9] 2>/dev/null | sort | tail -1)
  else
    dst="$ROOT/$day"
  fi
  [ -n "${dst:-}" ] && [ -d "$dst" ] || { echo "找不到快照：${day}"; return 2; }
  echo "从 $dst 恢复登录态"
  local ts; ts=$(date +%Y%m%d-%H%M%S)
  local rel
  # 先把现有文件挪一份 .before-restore，再覆盖
  for rel in qq-moony/quicklogin.env qq-moony/quicklogin.env.off qq-moony/guid_pin.env; do
    [ -f "$dst/$rel" ] || continue
    local tgt="/root/.dsh/$rel"
    [ -f "$tgt" ] && cp -a "$tgt" "$tgt.before-restore-$ts" 2>/dev/null
    mkdir -p "$(dirname "$tgt")" && cp -a "$dst/$rel" "$tgt" && echo "恢复 $tgt"
  done
  [ -f "$dst/opt-napcat/qq-number" ] && { cp -a /opt/napcat/qq-number /opt/napcat/qq-number.before-restore-$ts 2>/dev/null; cp -a "$dst/opt-napcat/qq-number" /opt/napcat/qq-number && echo "恢复 /opt/napcat/qq-number"; }
  [ -f "$dst/etc/machine-id" ] && { cp -a /etc/machine-id /etc/machine-id.before-restore-$ts 2>/dev/null; cp -a "$dst/etc/machine-id" /etc/machine-id && echo "恢复 /etc/machine-id"; }
  for rel in machine-info global-nt_data-msf-machine-info; do
    [ -f "$dst/QQ/$rel" ] || continue
    if [ "$rel" = "machine-info" ]; then tgt="$QQ/machine-info"; else tgt="$QQ/global/nt_data/msf/machine-info"; fi
    mkdir -p "$(dirname "$tgt")" && cp -a "$tgt" "$tgt.before-restore-$ts" 2>/dev/null; cp -a "$dst/QQ/$rel" "$tgt" && echo "恢复 $tgt"
  done
  local d
  for d in "$dst"/QQ/nt_qq_*/nt_db; do
    [ -d "$d" ] || continue
    local name; name=$(basename "$(dirname "$d")")
    mkdir -p "$QQ/$name"
    [ -d "$QQ/$name/nt_db" ] && cp -a "$QQ/$name/nt_db" "$QQ/$name/nt_db.before-restore-$ts" 2>/dev/null
    cp -a "$d" "$QQ/$name/nt_db" && echo "恢复 $QQ/$name/nt_db"
  done
  [ -d "$dst/QQ/global/nt_db" ] && {
    mkdir -p "$QQ/global"
    [ -d "$QQ/global/nt_db" ] && cp -a "$QQ/global/nt_db" "$QQ/global/nt_db.before-restore-$ts" 2>/dev/null
    cp -a "$dst/QQ/global/nt_db" "$QQ/global/nt_db" && echo "恢复 $QQ/global/nt_db"
  }
  [ -d "$dst/QQ/NapCat/data" ] && { mkdir -p "$QQ/NapCat/data"; cp -a "$dst/QQ/NapCat/data/." "$QQ/NapCat/data/" && echo "恢复 $QQ/NapCat/data"; }
  say "登录态恢复完成（来源 $dst）"
  echo "完成。恢复后先跑 qq_guid_check.sh 再启 NapCat。"
}

case "${1:-status}" in
  backup)  do_backup "${2:-}" ;;
  status)  do_status ;;
  restore) do_restore "${2:-latest}" ;;
  check)
    d="$ROOT/$(date +%F)"
    if [ -d "$d" ] && [ -s "$d/MANIFEST.txt" ]; then
      echo "今日快照存在：$d（$(grep -c '^OK' "$d/MANIFEST.txt" 2>/dev/null || echo 0) 项）"; exit 0
    fi
    echo "今日快照缺失：$d"; exit 1 ;;
  *) echo "用法: napcat_snapshot.sh backup|status|restore|check [YYYY-MM-DD]" ;;
esac
