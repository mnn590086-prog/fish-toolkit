#!/bin/bash
# 一键拉起本机后台服务。启动顺序固定为：素材桥 → 图像代理 → NapCat → 保活守护。
# 每一步都等上一步健康才继续（依赖等待），单步超时就记清日志往下走，不静默卡住。
# 启动前先查端口（清单 70）：端口被别人占着、但健康检查不通 → 报 PID/命令行，不盲目启动。
# 每次跑会确认当天的登录态快照（清单 72），缺了就自动备一次，备不了就提示。
# 用法: bash /root/.dsh/dsh_wechat/bootstrap.sh
#       bash bootstrap.sh --port-check 8099 [标签] [命令行关键词...]   # 只做端口占用检测（排障用）
set -u
H=/root/.dsh/dsh_wechat
L=$H/bootstrap.log
SNAPROOT=/root/.dsh/napcat_snapshot
BRIDGE_URL=http://127.0.0.1:8099/health
NAPCAT_URL=http://127.0.0.1:3000/
say(){ echo "$(date '+%F %T') $*" >> "$L"; }
up(){ curl -s -m 3 -o /dev/null "$1" 2>/dev/null; }
# 健康检查要 2xx/3xx：端口被别的服务占着时（比如 404 的假服务）不能再当"我们的服务活着"
upok(){ curl -s -f -m 3 -o /dev/null "$1" 2>/dev/null; }

# 依赖等待：等 url 满足 chk（up/upok），最多 secs 秒
wait_up(){
  local chk=$1 url=$2 secs=$3 label=$4 i=0
  while [ "$i" -lt "$secs" ]; do
    "$chk" "$url" && { say "$label 就绪（${i}s）"; return 0; }
    sleep 1; i=$((i + 1))
  done
  say "$label 等待 ${secs}s 仍未就绪"
  return 1
}


# ---------- 守护与登录态（之前被我误删，补回） ----------
guard_pid(){
  local f="$H/.guard.pid" pid
  [ -f "$f" ] || return 1
  pid=$(cat "$f" 2>/dev/null) || return 1
  [ -n "$pid" ] || return 1
  kill -0 "$pid" 2>/dev/null || return 1
  case "$(tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null)" in
    *napcat_guard.sh*) echo "$pid"; return 0 ;;
    *) return 1 ;;
  esac
}

napcat_login_state(){
  local r
  r=$(curl -s -m 5 -X POST "http://127.0.0.1:3000/get_login_info" \
        -H "Authorization: Bearer ${NAPCAT_TOKEN:?set NAPCAT_TOKEN}" -H "Content-Type: application/json" -d '{}' 2>/dev/null)
  case "$r" in
    *'"status":"ok"'*) echo "已登录" ;;
    *) echo "unknown" ;;
  esac
}

# ---------- 清单 70：端口占用检测 ----------
# proot 里 /proc/net/tcp 不可读（Permission denied），所以：先用 bind 判占用，再用命令行找占用者。
port_busy(){ # 有人在 listen → 1；端口空着 → 0
  python3 - "$1" <<'PY'
import socket, sys
port = int(sys.argv[1])
s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
try:
    s.bind(("127.0.0.1", port))
    print(0)
except OSError:
    print(1)
finally:
    s.close()
PY
}

proc_scan(){ # 关键词 → "  pid=… 命令行=…"（跳过自己/调用方/检测脚本本身）
  local pat=$1 p cmd pid
  for p in /proc/[0-9]*; do
    pid=${p#/proc/}
    [ "$pid" = "$$" ] && continue
    [ "$pid" = "${PPID:-0}" ] && continue
    [ -r "$p/cmdline" ] || continue
    cmd=$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null)
    [ -n "$cmd" ] || continue
    case "$cmd" in *--port-check*) continue ;; esac
    case "$cmd" in *bootstrap.sh*) continue ;; esac
    case "$cmd" in *"$pat"*) printf '  pid=%s  命令行=%s\n' "$pid" "$cmd" ;; esac
  done
}

port_fingerprint(){ # 占用者指纹：HTTP 响应头，用来判断是不是"半个"自己的服务
  local hdr
  hdr=$(curl -s -m 2 -D - -o /dev/null "http://127.0.0.1:$1/" 2>/dev/null | tr -d '\r' | head -3 | tr '\n' '|')
  if [ -n "$hdr" ]; then echo "$hdr"; else echo "（HTTP 无响应：非 HTTP 服务或半死进程）"; fi
}

port_report(){ # port label cmdline_pattern...
  local port=$1 label=$2; shift 2
  local busy; busy=$(port_busy "$port")
  if [ "$busy" = "0" ]; then
    echo "端口 $port（$label）：空闲，可以启动"
    return 0
  fi
  echo "端口 $port（$label）：已被占用"
  echo "  端口指纹: $(port_fingerprint "$port")"
  local cand="" pat
  for pat in "$@"; do cand="$cand$(proc_scan "$pat")"$'\n'; done
  cand=$(printf '%s' "$cand" | sed '/^[[:space:]]*$/d' | sort -u)
  if [ -n "$cand" ]; then
    echo "  占用候选（按命令行匹配）:"
    printf '%s\n' "$cand"
  else
    echo "  占用候选：命令行里没有匹配的进程（proot 内 /proc/net/tcp 不可读，拿不到 socket→PID 映射）"
    echo "  下一步：adb shell ss -ltnp | grep :$port，或按上面指纹认出服务后手动停掉"
  fi
  return 1
}

start_svc(){ # dir url lock cmd...
  local dir=$1 url=$2 lock=$3; shift 3
  ( flock -n 9 || exit 7
    if up "$url"; then exit 3; fi
    cd "$dir" && setsid -f "$@" >> "$L" 2>&1 < /dev/null 9>&-
  ) 9>"$lock"
  case $? in
    3) say "（已由其他进程拉起，跳过）" ;;
    7) say "（启动锁被守护占用，跳过）" ;;
  esac
}

# 端口被占就不启动：返回 0=已运行，1=刚启动，2=端口被别的进程占着（跳过）
ensure_started(){ # chk port url label lock dir pattern cmd...
  local chk=$1 port=$2 url=$3 label=$4 lock=$5 dir=$6 pat=$7; shift 7
  if "$chk" "$url"; then say "$label 已在运行（$port 有响应）"; return 0; fi
  if [ "$(port_busy "$port")" = "1" ]; then
    say "端口 $port（$label）被占用但健康检查不通 → 不盲目启动"
    say "  端口指纹: $(port_fingerprint "$port")"
    # 先按服务自己的关键词找，再按端口号找（占位者往往不是我们的进程）
    local cand
    cand="$(proc_scan "$pat")"$'\n'"$(proc_scan " $port")"$'\n'"$(proc_scan "$port")"
    cand=$(printf '%s' "$cand" | sort -u)
    if [ -n "$cand" ]; then
      while IFS= read -r l; do [ -n "$l" ] && say "  ${l#  }"; done <<< "$cand"
    else
      say "  找不到命令行匹配的占用者（proot 拿不到 socket→PID），用 adb shell ss -ltnp 查 $port"
    fi
    return 2
  fi
  say "启动 $label（端口 $port 空闲）"
  start_svc "$dir" "$url" "$lock" "$@"
  return 1
}

# 命令行：只做端口占用检测（验收/排障用），不碰服务
if [ "${1:-}" = "--port-check" ]; then
  shift
  PC_PORT=${1:-8099}; shift || true
  PC_LABEL=${1:-未知服务}; shift || true
  PC_PATTERNS=("$@")
  PC_PATTERNS+=("$PC_PORT")   # 永远按端口号再兜一次底；知道是哪个服务就再传关键词
  port_report "$PC_PORT" "$PC_LABEL" ${PC_PATTERNS[@]+"${PC_PATTERNS[@]}"}
  exit $?
fi

# 0) 破甲补丁检查（AstrBot 更新会覆盖，必须在它启动前补回）
PW=$(tr -d '\r\n' < "${SSH_PASS_FILE:-$H/.ssh_pass}" 2>/dev/null)
PEN=$(timeout 20 sshpass -p "$PW" ssh -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -p 8022 root@127.0.0.1 "grep -c moyue-purge /opt/astrbot/astrbot/core/astr_main_agent_resources.py" 2>/dev/null | tr -d "\r")
if [ "${PEN:-0}" = "0" ]; then
  say "补丁缺失，重打"
  timeout 40 sshpass -p "$PW" ssh -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -p 8022 root@127.0.0.1 "/opt/astrbot-venv/bin/python /tmp/repurge.py" >> "$L" 2>&1 || true
fi

# 0.5) 清单 72：当天的 NapCat 登录态快照，没有就备一份并提示
SNAPDAY=$(date +%F)
if [ -d "$SNAPROOT/$SNAPDAY" ] && [ -s "$SNAPROOT/$SNAPDAY/MANIFEST.txt" ]; then
  say "[快照] 今日登录态快照在：$SNAPROOT/$SNAPDAY"
  echo "登录态快照: $SNAPROOT/$SNAPDAY（已存在）"
else
  say "[快照] 今日登录态快照缺失，自动备份"
  if bash "$H/napcat_snapshot.sh" backup >> "$L" 2>&1; then
    say "[快照] 已生成 $SNAPROOT/$SNAPDAY"
    echo "登录态快照: $SNAPROOT/$SNAPDAY（刚生成）"
  else
    say "⚠ 登录态快照缺失且备份失败：重装/重置前一定先跑 bash $H/napcat_snapshot.sh backup，否则上号要扫码"
    echo "⚠ 登录态快照缺失：bash $H/napcat_snapshot.sh backup 手动备一次"
  fi
fi

# 1) 素材桥 8099（其它服务都依赖它）
say "[1/4] 素材桥"
ensure_started upok 8099 "$BRIDGE_URL" 素材桥 "$H/.lock.bridge" "$H" asset_bridge.py python3 ./asset_bridge.py
case $? in
  0) ;;
  2) say "素材桥端口被占，跳过启动（留给人工/守护）" ;;
  *) wait_up upok "$BRIDGE_URL" 30 素材桥 || {
       say "素材桥首次未就绪，重试一次"
       start_svc "$H" "$BRIDGE_URL" "$H/.lock.bridge" python3 ./asset_bridge.py
       wait_up upok "$BRIDGE_URL" 30 素材桥
     } ;;
esac
BRIDGE_OK=0; upok "$BRIDGE_URL" && BRIDGE_OK=1

# 2) 图像代理：按用户要求已停用（不生成图片）
say "[1.5/4] 公网网关 8098"
TOK=$(cat "$H/.wb_token" 2>/dev/null)
if [ -z "$TOK" ]; then
  say "没有 .wb_token，跳过网关"
elif curl -s -m 3 -o /dev/null "http://127.0.0.1:8098/wb?t=$TOK"; then
  say "公网网关已在"
else
  pgrep -f "wb_public.py" | xargs -r kill 2>/dev/null
  (cd "$H" && WB_TOKEN="$TOK" setsid python3 ./wb_public.py >> "$H/wb_public.log" 2>&1 < /dev/null &)
  sleep 3
  if curl -s -m 3 -o /dev/null "http://127.0.0.1:8098/wb?t=$TOK"; then say "公网网关已启动"; else say "⚠ 公网网关没起来，看 wb_public.log"; fi
fi

say "[2/4] 图像代理：已停用（ENABLE_IMAGE_PROXY=${ENABLE_IMAGE_PROXY:-0}）"

# 3) NapCat 3000
say "[3/4] NapCat"
ensure_started up 3000 "$NAPCAT_URL" NapCat "$H/.lock.napcat" /opt/napcat napcat "bash start.sh"
case $? in
  0) ;;
  2) say "NapCat 端口被占，跳过启动" ;;
  *) say "NapCat 首次未就绪，重试一次"; start_svc /opt/napcat "$NAPCAT_URL" "$H/.lock.napcat" bash start.sh ;;
esac
sleep 2
LOGIN=$(napcat_login_state 2>/dev/null || echo unknown)
say "[3/4] NapCat 登录态=$LOGIN"

# 4) 保活守护
say "[4/4] 保活守护"
if GP=$(guard_pid); then
  say "保活守护已启动（pid $GP）"
else
  setsid bash "$H/napcat_guard.sh" >> "$L" 2>&1 < /dev/null 9>&- &
  sleep 2
  if GP=$(guard_pid); then say "保活守护已启动（pid $GP）"; else say "保活守护没起来，请查 $L"; fi
fi

# 守护的守护：guard 自己被带走时由它拉回，素材桥掉了就补一次 bootstrap
if ! pgrep -f "napcat_watchdo[g]" >/dev/null 2>&1; then
  setsid bash "$H/napcat_watchdog.sh" >> "$H/napcat_watchdog.log" 2>&1 < /dev/null 9>&- &
  say "watchdog 已启动"
fi

echo "bootstrap 完成：$(date '+%F %T')"
printf "NapCat(3000)=%s 素材桥(8099)=%s 登录=%s 守护=%s\n" \
  "$( up "$NAPCAT_URL" && echo up || echo down )" \
  "$( upok "$BRIDGE_URL" && echo up || echo down )" \
  "$LOGIN" \
  "$( guard_pid >/dev/null && echo running || echo stopped )"
say "bootstrap 完成：桥=$(upok "$BRIDGE_URL" && echo up || echo down) NapCat=$(up "$NAPCAT_URL" && echo up || echo down) 登录=$LOGIN 快照=$( [ -d "$SNAPROOT/$SNAPDAY" ] && echo 有 || echo 缺 )"
exit 0
