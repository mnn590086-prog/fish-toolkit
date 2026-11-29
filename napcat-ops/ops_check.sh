#!/bin/bash
# ops_check.sh — 小鱼 Bot 一条命令全量巡检（纯只读：不重启、不改配置、不动远端插件）
#
# 用法: bash /root/.dsh/dsh_wechat/ops_check.sh
# 退出码: 0=PASS 1=WARN 2=FAIL
#
# 覆盖 6 段:
#   1. 三端口   AstrBot 6185 / 、NapCat 3000 / 、素材桥 8099 /health
#              proot 与容器共享同一个 loopback（不是两处独立证据），所以本机探测为主，
#              容器侧只作交叉核对，用来排除"本机探测工具本身坏了"这一类误判。
#              单次超时不判死：000 时隔 2 秒重测一次，两次都 000 才判挂。
#   2. 守护进程 读 .guard.pid → 核对 /proc/<pid>/cmdline 是否真是 napcat_guard.sh。
#              proot 看不到的 pid 不直接判死，改判"是否在履职"。
#   3. 远端 AstrBot  经 astr.sh → astrbot.log 最后一条 "AstrBot started"
#   4. 远端 ERRO     今日计数 + 最近 N 行计数
#   5. 磁盘余量      /
#   6. 永生包        yue-eternal-*.enc 份数 / 最新日期 / 与 .eternal_date 对账 / 今天该打没打
#
# 远端唯一入口: bash astr.sh "<命令>"（口令在脚本内读，不硬编码、不回显）
# astr.sh 会往 stderr 打 known_hosts 的 Warning，本脚本一律 2>/dev/null 过滤，不当错误。
#
# 阈值（要调就改这里）:
#   disk    <80% PASS, 80-89% WARN, >=90% FAIL
#   ERRO 今日 <30 PASS, 30-199 WARN, >=200 FAIL
#   永生包  份数 >=3 PASS, 1-2 WARN(留存未满,非故障), 0 FAIL；最新那份必须是今天的
set -u

H=/root/.dsh/dsh_wechat
ASTR=$H/astr.sh
BACKUP_DIR=/root/.dsh/backups
GUARD_LOG=$H/napcat_guard.log
GUARD_PIDFILE=$H/.guard.pid
ETERNAL_STAMP=$H/.eternal_date
REMOTE_LOG=/persistent/astrbot/data/logs/astrbot.log
DISK_WARN=80; DISK_FAIL=90
ERRO_WARN=30; ERRO_FAIL=200; ERRO_TAILLINES=800
KEEP_ETERNAL=3

pass_n=0; warn_n=0; fail_n=0
declare -a HINTS=()
info(){ printf '  [INFO] %s\n' "$1"; }
ok(){ printf '  [OK]   %s\n' "$1"; pass_n=$((pass_n+1)); }
wa(){ printf '  [WARN] %s\n' "$1"; warn_n=$((warn_n+1)); [ $# -gt 1 ] && HINTS+=("$1  ->  $2"); return 0; }
ng(){ printf '  [FAIL] %s\n' "$1"; fail_n=$((fail_n+1)); [ $# -gt 1 ] && HINTS+=("$1  ->  $2"); return 0; }

# 用 base64 传远端脚本体，绕开多层引号
remote_script(){
  local b64; b64=$(base64 -w0)
  bash "$ASTR" "echo $b64 | base64 -d | bash" 2>/dev/null
}
kv(){ printf '%s\n' "$1" | sed -n "s/^$2=//p" | head -1; }

TODAY=$(date +%F); NOW_H=$(date +%H)
echo "==================== 小鱼 Bot 巡检 $(date '+%F %T') ===================="
echo "本机 $(hostname 2>/dev/null)  目录 $H"
echo

# ------------------------------------------------ 0. 远端通道（先确认，后面几段都靠它）
remote_alive=0
if [ ! -r "$ASTR" ]; then
  ng "找不到远端入口 $ASTR" "确认 astr.sh 在 $H 下且可执行"
else
  CHK=$(printf 'echo PING_OK\n' | remote_script)
  case "$CHK" in *PING_OK*) remote_alive=1;; esac
  if [ "$remote_alive" = "1" ]; then
    ok "远端通道正常（$ASTR，SSH 8022）"
  else
    ng "远端通道不通：bash astr.sh 没回 PING_OK" "先手工验：bash $H/astr.sh 'hostname; ls /persistent/astrbot/data'"
  fi
fi
echo

# ------------------------------------------------ 1. 三端口（本机 + 容器 双侧核实）
echo "== 1. 端口与健康检查（本机为主，容器侧交叉核对；两侧同一 loopback）=="
PROBE=$(cat <<'PROBE_EOF'
for p in 6185 3000 3001 8099 8098; do
  path=/; [ "$p" = 8099 ] && path=/health
  code=$(curl -s -m 4 -o /dev/null -w '%{http_code}' "http://127.0.0.1:$p$path" 2>/dev/null)
  # 单次超时不判死：/listen、/wb 这类重请求会把面板挤到 4 秒之外（守护脚本里踩过同样的坑）
  if [ "${code:-000}" = "000" ]; then
    sleep 2
    code=$(curl -s -m 6 -o /dev/null -w '%{http_code}' "http://127.0.0.1:$p$path" 2>/dev/null)
  fi
  printf 'CURL_%s=%s\n' "$p" "${code:-000}"
done
for p in 6185 3000 3001 8099 8098; do
  st=$(python3 - "$p" <<'PY' 2>/dev/null
import socket,sys
p=int(sys.argv[1]); s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
try:
    s.bind(("127.0.0.1",p)); print("free")
except OSError:
    print("busy")
finally:
    s.close()
PY
)
  printf 'LISTEN_%s=%s\n' "$p" "${st:-unknown}"
done
PROBE_EOF
)
LOCAL_PROBE=$(printf '%s' "$PROBE" | bash 2>/dev/null)
if [ "$remote_alive" = "1" ]; then
  REMOTE_PROBE=$(printf '%s' "$PROBE" | remote_script)
else
  REMOTE_PROBE=""
fi

check_port(){
  local name=$1 port=$2 path=$3 strict=$4
  local lc rc ll rl
  lc=$(kv "$LOCAL_PROBE" "CURL_$port"); ll=$(kv "$LOCAL_PROBE" "LISTEN_$port")
  rc=$(kv "$REMOTE_PROBE" "CURL_$port"); rl=$(kv "$REMOTE_PROBE" "LISTEN_$port")
  lc=${lc:-000}; rc=${rc:-?}; ll=${ll:-unknown}; rl=${rl:-unknown}
  local desc="本机 $lc/$ll  容器 $rc/$rl"
  local alive=0
  case "$lc" in 2*|3*|401|403|404) case "$port" in 8099) [ "$lc" = "200" ] && alive=1;; *) alive=1;; esac;; esac
  if [ "$alive" = "1" ]; then
    ok "$name :$port$path 通（$desc）"
    return
  fi
  # 没通：双侧都说端口空着 → 核实为真挂
  if [ "$ll" = "free" ] && { [ "$rl" = "free" ] || [ "$rl" = "unknown" ]; }; then
    if [ "$rl" = "unknown" ]; then
      wa "$name :$port$path 不通，本机判定端口空着，容器侧未取到（通道问题，未完全核实）" "bash $H/bootstrap.sh"
    else
      # 下一步要准：先看守护活不活，再决定是"起守护"还是"守护没把这个服务拉起来"
      local gpid gtxt
      gpid=$(cat "$H/.guard.pid" 2>/dev/null | tr -dc '0-9')
      gtxt=""
      [ -n "$gpid" ] && [ -r "/proc/$gpid/cmdline" ] && tr '\0' ' ' < "/proc/$gpid/cmdline" 2>/dev/null | grep -q napcat_guard.sh && gtxt="guard_alive"
      if [ "$gtxt" != "guard_alive" ]; then
        ng "$name :$port$path 确认为挂：两次探测都 $lc，且端口空着；**守护也不在**（.guard.pid=${gpid:-缺失}）" "先起守护：bash $H/bootstrap.sh —— 守护起来才会去拉它，直接重启服务也没人看着"
      else
        ng "$name :$port$path 确认为挂：两次探测都 $lc，且端口空着；守护 $gpid 在跑，是它没把这个服务拉起来" "bash $H/bootstrap.sh；仍不起看 $H/napcat_guard.log 最后 20 行"
      fi
    fi
    return
  fi
  if [ "$ll" = "busy" ] || [ "$rl" = "busy" ]; then
    wa "$name :$port$path 端口被占但健康检查不通 $lc（可能别的进程占着，守护不会盲重启）" "查占用：bash $H/bootstrap.sh --port-check $port $name"
    return
  fi
  wa "$name :$port$path 未核实（本机 $lc/$ll，容器 $rc/$rl）" "手工复核：bash $H/astr.sh 'curl -s -o /dev/null -w %{http_code} -m4 http://127.0.0.1:$port$path'"
}
check_port "AstrBot 面板" 6185 "/" panel

# --- NapCat / OneBot：3000=HTTP、3001=WS（配置见 napcat/config/onebot11_*.json）
#     单看 3000 会把"HTTP 面挂了但 WS 还通"误判成停机，所以两个口 + 登录态一起看。
OB_OK=0; OB_DESC=""
for p in 3000 3001; do
  c=$(kv "$LOCAL_PROBE" "CURL_$p"); r=$(kv "$REMOTE_PROBE" "CURL_$p")
  OB_DESC="$OB_DESC $p=$( [ "${c:-000}" = "000" ] && echo down || echo "$c")"
  [ "${c:-000}" != "000" ] && OB_OK=1
done
TOKEN_FILE=/opt/napcat/onebot-token.txt
LOGIN=""
if [ "$OB_OK" = "1" ] && [ -r "$TOKEN_FILE" ]; then
  LOGIN=$(curl -s -m 5 -H "Authorization: Bearer $(tr -d ' \r\n' < "$TOKEN_FILE")" \
    http://127.0.0.1:3000/get_login_info 2>/dev/null)
fi
QQNAME=$(printf '%s' "$LOGIN" | sed -n 's/.*"nickname":"\([^"]*\)".*/\1/p')
QQID=$(printf '%s' "$LOGIN" | sed -n 's/.*"user_id":\([0-9]*\).*/\1/p')
if [ "$OB_OK" = "1" ] && [ -n "$QQNAME" ]; then
  ok "NapCat OneBot 正常（$OB_DESC ）；QQ 已登录：$QQNAME/$QQID"
elif [ "$OB_OK" = "1" ]; then
  wa "NapCat 端口有响应（$OB_DESC ）但 get_login_info 拿不到登录态 → 可能掉线待扫码" "看 /opt/napcat/qq.log 尾部；扫码类操作交用户"
else
  QQLOG_AGE=99999
  [ -f /opt/napcat/qq.log ] && QQLOG_AGE=$(( ( $(date +%s) - $(stat -c %Y /opt/napcat/qq.log) ) / 60 ))
  if [ "$QQLOG_AGE" -lt 5 ]; then
    wa "NapCat 3000/3001 都无响应，但 qq.log ${QQLOG_AGE} 分钟内有写入 → 进程可能在动、端口没绑上（未核实是否停机）" "bash $H/bootstrap.sh"
  else
    ng "NapCat OneBot 链路断：3000/3001 都无响应，且 qq.log 已停 ${QQLOG_AGE} 分钟" "bash $H/bootstrap.sh"
  fi
fi

# --- 素材桥 8099：硬指标（/health 200 + 进程单实例）。它没有守护兜底，崩了就是静默死。
check_port "素材桥" 8099 "/health" strict
BR_CNT=$(ps -eo args= 2>/dev/null | grep -c '[a]sset_bridge\.py')
if [ "$BR_CNT" -gt 1 ]; then
  wa "素材桥有 $BR_CNT 个 asset_bridge.py 进程，可能互相抢 8099" "ps -eo pid,lstart,args | grep '[a]sset_bridge'；只留一个：kill <多余pid>"
elif [ "$BR_CNT" -eq 1 ]; then
  info "素材桥进程 1 个（$(ps -eo pid=,args= | grep '[a]sset_bridge' | awk '{print $1}')），单实例正常"
else
  info "素材桥进程在本机 proot 里看不到（只能靠 /health 判断）"
fi

# --- 8098 公网网关：bootstrap 不托管，没进程属"未启动"而不是故障
C8098=$(kv "$LOCAL_PROBE" "CURL_8098")
if [ -z "$C8098" ]; then
  C8098=$(curl -s -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:8098/ 2>/dev/null)
fi
if [ "${C8098:-000}" = "000" ]; then
  info "公网网关 8098 未启动（wb_public.py 未托管，bootstrap 不处理；不计入结论）"
else
  info "公网网关 8098 有响应（$C8098，未托管）"
fi
echo

# ------------------------------------------------ 2. 守护进程
echo "== 2. 守护进程 napcat_guard.sh =="
GUARD_PID=$(tr -dc '0-9' < "$GUARD_PIDFILE" 2>/dev/null)
PROC_STATE="unknown"      # live | stale | invisible | nopid
pid_cmd=""
if [ -z "${GUARD_PID:-}" ]; then
  PROC_STATE="nopid"
elif [ -d "/proc/$GUARD_PID" ]; then
  pid_cmd=$(tr '\0' ' ' < "/proc/$GUARD_PID/cmdline" 2>/dev/null)
  case "$pid_cmd" in *napcat_guard*) PROC_STATE="live";; *) PROC_STATE="stale";; esac
else
  PROC_STATE="invisible"   # proot 里看不到 ≠ 死，往下靠履职情况判
fi
# 本机 ps 只可见极少数进程，只能当辅助线索
PS_HINT=$(ps -eo pid=,args= 2>/dev/null | grep -F 'napcat_guard.sh' | grep -v grep | awk '{print $1}' | tr '\n' ' ')
VISIBLE_N=$(ls -d /proc/[0-9]* 2>/dev/null | wc -l)

case "$PROC_STATE" in
  live)
    ok "守护真活着：.guard.pid=$GUARD_PID，/proc/$GUARD_PID/cmdline 确认为 napcat_guard.sh"
    ;;
  stale)
    wa ".guard.pid 写的 $GUARD_PID 还在 /proc，但不是 napcat_guard.sh（pid 被复用）：$(printf '%s' "$pid_cmd" | cut -c1-60)" "让守护自愈：bash $H/bootstrap.sh"
    ;;
  invisible)
    # proot 看不到该 pid 时别急着判死，改看"是否在履职"：
    # napcat_guard.sh 的 ensure_napcat 只要 3000 不通且端口空着，每轮必写「3000 不通，重启 NapCat」。
    # 所以 3000 挂着 + 端口空着 + 日志停住 >=5 分钟 = 它的循环根本没在转。
    NAPCAT_C=$(kv "$LOCAL_PROBE" "CURL_3000"); NAPCAT_L=$(kv "$LOCAL_PROBE" "LISTEN_3000")
    BRIDGE_C=$(kv "$LOCAL_PROBE" "CURL_8099")
    LOG_AGE=99999
    [ -f "$GUARD_LOG" ] && LOG_AGE=$(( ( $(date +%s) - $(stat -c %Y "$GUARD_LOG") ) / 60 ))
    if [ "${NAPCAT_C:-000}" = "000" ] && [ "${NAPCAT_L:-unknown}" = "free" ] && [ "$LOG_AGE" -ge 5 ]; then
      ng ".guard.pid=$GUARD_PID 在 /proc 下查不到（proot 只见 $VISIBLE_N 个进程），而 3000 一直挂着、端口空着，按它的逻辑每轮必写「3000 不通，重启 NapCat」，可日志已停 ${LOG_AGE} 分钟 → 守护没在跑" "bash $H/bootstrap.sh"
      [ "${BRIDGE_C:-000}" != "000" ] && echo "         注：素材桥目前是通的，但不是守护拉起的（守护日志没有对应记录），别把它当守护活着的证据"
    elif [ "$LOG_AGE" -ge 10 ]; then
      wa ".guard.pid=$GUARD_PID 在 /proc 下查不到，守护日志已停 ${LOG_AGE} 分钟（当前服务是通的，但不能排除它卡住）" "补证：bash $H/astr.sh 'date'；确认后 bash $H/bootstrap.sh 让它自愈"
    else
      wa ".guard.pid=$GUARD_PID 在 /proc 下查不到，但日志 ${LOG_AGE} 分钟内有更新、服务也在，判定大概率活着（proot 看不到该 pid）" "无需处理"
    fi
    ;;
  nopid)
    ng ".guard.pid 缺失或为空，且本机 ps 看不到 napcat_guard.sh 进程" "bash $H/bootstrap.sh"
    ;;
esac
[ -n "${PS_HINT// /}" ] && echo "         本机 ps 命中守护 pid: $PS_HINT"
if [ -f "$GUARD_LOG" ]; then
  echo "         守护日志最后写入 $(date -r "$GUARD_LOG" '+%F %T')，最后一行："
  echo "           $(tail -1 "$GUARD_LOG" 2>/dev/null | cut -c1-100)"
fi
[ -f "$H/GUARD_STOP" ] && wa "存在 GUARD_STOP 文件，守护下一轮会主动退出" "确认后删：rm -f $H/GUARD_STOP"
echo

# ------------------------------------------------ 2b. 其他常驻进程（pid 文件 + /proc + 心跳）
# 「报完就没了」的假运行比没起更坑：pid 文件在、进程不在，一律不认。
echo "== 2b. 其他常驻进程 =="
check_daemon(){
  local pf=$1 pat=$2 log=$3 stale=$4 name=$5
  local pid
  pid=$(cat "$pf" 2>/dev/null | tr -dc '0-9')
  if [ -z "$pid" ]; then
    # 没有 pid 文件不等于没在跑（守护拉起的进程一般不写 pid 文件），退回按进程名查
    local found
    found=$(pgrep -f "$pat" 2>/dev/null | grep -vx "$$" | head -1)
    if [ -n "$found" ]; then
      info "$name 没有 pid 文件，但进程在（pid=$found）——规范起见让它把 pid 写进 $pf"
    else
      info "$name 未见 pid 文件，也没查到进程（$pat）——若本该常驻，这就是没起来"
    fi
    return
  fi
  if [ -r "/proc/$pid/cmdline" ] && tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null | grep -q "$pat"; then
    if [ -f "$log" ]; then
      local age=$(( ( $(date +%s) - $(stat -c %Y "$log") ) / 60 ))
      if [ "$age" -ge "$stale" ]; then
        wa "$name pid=$pid 活着，但日志已停 ${age} 分钟（可能空转）" "看 $log 最后 20 行，必要时 setsid nohup 重起"
      else
        ok "$name 真活着 pid=$pid（/proc 确认，日志 ${age} 分钟内有写）"
      fi
    else
      ok "$name 真活着 pid=$pid（/proc 确认，无日志文件）"
    fi
  else
    ng "$name pid=$pid 在 /proc 里查不到——报过「已在跑」但进程已回收" "重起：setsid nohup bash $H/${pat} ... >> $log 2>&1 < /dev/null &，并把 pid 写进 $pf"
  fi
}
# QA 检查不再起常驻进程，改成挂在守护慢循环里跑一次（--tick），所以这里不查 pid，
# 查两件事：接线还在不在、以及最近有没有真的跑过。测试实例（QA_CHECK=/tmp/...）不算数。
if grep -q 'qa_watch.sh" --tick' "$H/napcat_guard.sh" 2>/dev/null; then
  # 认 .qa_tick.stamp 而不是 .qa_watch.log：后者人工手跑也会写，会把自测实例当成生产
  if [ -f "$H/.qa_tick.stamp" ]; then
    QA_AGE=$(( ( $(date +%s) - $(stat -c %Y "$H/.qa_tick.stamp") ) / 60 ))
    if [ "$QA_AGE" -le 90 ]; then ok "QA tick 已接进守护慢循环，守护上次跑在 ${QA_AGE} 分钟前（$(tail -1 "$H/.qa_tick.stamp" | cut -c1-60)）"
    else wa "QA tick 接线在，但守护已 ${QA_AGE} 分钟没跑过（慢循环没到点或没在转）" "看 $H/napcat_guard.log 最后几行、确认守护还活着"; fi
  else
    info "QA tick 已接线，但守护还没跑过一次（.qa_tick.stamp 未生成；改完守护要重启才生效）"
  fi
else
  wa "守护脚本里没有 qa_watch --tick 调用，插件变更不会自动触发 QA 检查" "确认 napcat_guard.sh 第 343 行附近"
fi
check_daemon "$H/.wb_public.pid" "wb_public.py" "$H/wb_public.log" 60 "公网网关 wb_public"
echo

# ------------------------------------------------ 3 & 4. 远端 AstrBot
echo "== 3. 远端 AstrBot 是否 started =="
if [ "$remote_alive" != "1" ]; then
  ng "远端通道不通，AstrBot 启动状态与 ERRO 均未核实" "bash $H/astr.sh 'hostname' 先修通道"
else
  RINFO=$(cat <<RI_EOF | remote_script
F=$REMOTE_LOG
if [ ! -f "\$F" ]; then echo "LOG_MISSING=1"; exit 0; fi
echo "LOG_SIZE=\$(stat -c %s "\$F" 2>/dev/null)"
echo "LOG_MTIME=\$(date -r "\$F" '+%F %T' 2>/dev/null)"
echo "STARTED=\$(grep -a 'AstrBot started' "\$F" 2>/dev/null | tail -1 | cut -c1-60)"
echo "ERRO_TODAY=\$(grep -a '\[ERRO\]' "\$F" 2>/dev/null | grep -ac "\$(date +%F)")"
echo "ERRO_TAIL=\$(tail -n $ERRO_TAILLINES "\$F" 2>/dev/null | grep -ac '\[ERRO\]')"
echo "LAST_ERRO=\$(grep -a '\[ERRO\]' "\$F" 2>/dev/null | tail -1 | cut -c1-130)"
echo "PLUGINS=\$(ls -1 /persistent/astrbot/data/plugins 2>/dev/null | wc -l)"
RI_EOF
)
  if [ -n "$(kv "$RINFO" LOG_MISSING)" ]; then
    ng "远端日志不存在 $REMOTE_LOG" "核对 AstrBot 安装路径"
  else
    echo "         日志 $(kv "$RINFO" LOG_SIZE) 字节，最后写入 $(kv "$RINFO" LOG_MTIME)"
    PL=$(kv "$RINFO" PLUGINS); [ -n "$PL" ] && echo "         远端插件目录 $PL 个"
    STARTED=$(kv "$RINFO" STARTED)
    if [ -z "$STARTED" ]; then
      ng "远端日志里找不到 \"AstrBot started\"" "远端确认进程后重启 AstrBot"
    else
      SDATE=$(printf '%s' "$STARTED" | grep -oE '[0-9]{4}-[0-9]{2}-[0-9]{2}' | head -1)
      if [ "$SDATE" = "$TODAY" ]; then
        ok "远端 AstrBot 已启动：$(printf '%s' "$STARTED" | cut -c1-38)"
      else
        wa "远端最后一条启动记录是 $SDATE（不是今天，可能没重启过或日志已轮转）" "bash $H/astr.sh 'pgrep -af astrbot'"
      fi
    fi
    echo
    echo "== 4. astrbot.log 最近 ERRO =="
    E_TODAY=$(kv "$RINFO" ERRO_TODAY); E_TAIL=$(kv "$RINFO" ERRO_TAIL)
    E_TODAY=${E_TODAY:-0}; E_TAIL=${E_TAIL:-0}
    MSG="今日 $E_TODAY 条，最近 $ERRO_TAILLINES 行内 $E_TAIL 条"
    if [ "$E_TODAY" -ge "$ERRO_FAIL" ]; then
      ng "$MSG（>= $ERRO_FAIL，量明显偏大）" "bash $H/astr.sh \"grep '\\[ERRO\\]' $REMOTE_LOG | tail -20\""
    elif [ "$E_TODAY" -ge "$ERRO_WARN" ]; then
      wa "$MSG（>= $ERRO_WARN，值得看一眼）" "bash $H/astr.sh \"grep '\\[ERRO\\]' $REMOTE_LOG | tail -20\""
    else
      ok "$MSG"
    fi
    LE=$(kv "$RINFO" LAST_ERRO); [ -n "$LE" ] && echo "         最后一条：$(printf '%s' "$LE" | cut -c1-118)"
  fi
fi
echo

# ------------------------------------------------ 环境：容器 DNS
echo "== 环境：容器 DNS =="
DNS_R=$(bash "$ASTR" 'getent hosts api.soulter.top 2>/dev/null | head -1' 2>/dev/null)
DNS_L=$(getent hosts api.soulter.top 2>/dev/null | head -1)
if [ -n "$DNS_R" ] && [ -n "$DNS_L" ]; then
  ok "两侧都能解析 api.soulter.top（容器/本机一致），DNS 正常"
elif [ -n "$DNS_R" ]; then
  wa "容器能解析、本机不能（本机 DNS 单独有问题）" "cat /etc/resolv.conf"
elif [ -n "$DNS_L" ]; then
  wa "本机能解析、容器不能（容器 DNS 坏，AstrBot 外网调用会报 Temporary failure in name resolution）" "看 /etc/resolv.conf 与 Android 网络"
else
  ng "两侧都解析不了 api.soulter.top，容器外网不可用" "先修 DNS：cat /etc/resolv.conf"
fi
echo

# ------------------------------------------------ 行为：@全体 被拦频率
# 被拦不是故障，是设计：她在没有管理员权限的群里试图 @全体，平台会拒。
# 但要能看见频率——一天十几次说明她的提示词在催她用这个措辞，该改提示词而不是改代码。
echo "== 行为：@全体 被拦频率 =="
TODAY_D=$(date +%F)
BLOCKED=$(bash "$ASTR" "grep -a '@全体被拦' $REMOTE_LOG 2>/dev/null | grep -ac '$TODAY_D'" 2>/dev/null | tr -dc '0-9')
ALLOWED=$(bash "$ASTR" "grep -a '@全体放行' $REMOTE_LOG 2>/dev/null | grep -ac '$TODAY_D'" 2>/dev/null | tr -dc '0-9')
BLOCKED=${BLOCKED:-0}; ALLOWED=${ALLOWED:-0}
if [ "$BLOCKED" -eq 0 ] && [ "$ALLOWED" -eq 0 ]; then
  info "今天还没有 @全体 的放行/被拦记录（她没试过，或提示词里没这个措辞）"
elif [ "$BLOCKED" -lt 10 ]; then
  ok "今天 @全体 放行 $ALLOWED 次 / 被拦 $BLOCKED 次（被拦是设计，不是故障）"
else
  wa "今天 @全体 被拦 $BLOCKED 次、放行 $ALLOWED 次——偏多，说明提示词在催她 @全体" "改她的提示词措辞，不要改 gate 判据：bash astr.sh \"grep -a '@全体被拦' $REMOTE_LOG | tail -5\""
fi
echo

# ------------------------------------------------ 5. 磁盘
echo "== 5. 磁盘余量 =="
DF_LINE=$(df -P / 2>/dev/null | awk 'NR==2{print $3" "$2" "$4" "$5}')
if [ -z "${DF_LINE:-}" ]; then
  wa "df 读不到 / 的用量" "手工 df -h /"
else
  PCT=$(printf '%s' "$DF_LINE" | awk '{print $4}' | tr -d '%')
  HUMAN=$(df -h / 2>/dev/null | awk 'NR==2{print "已用 "$3" / "$2"，余 "$4}')
  if [ "${PCT:-100}" -ge "$DISK_FAIL" ]; then
    ng "根分区 ${PCT}%（$HUMAN）" "清旧包/日志：du -sh /root/.dsh/* 2>/dev/null | sort -h | tail"
  elif [ "${PCT:-100}" -ge "$DISK_WARN" ]; then
    wa "根分区 ${PCT}%（$HUMAN）" "盯一下：du -sh /root/.dsh/* /var/log 2>/dev/null | sort -h | tail"
  else
    ok "根分区 ${PCT}%（$HUMAN）"
  fi
fi
echo

# ------------------------------------------------ 6. 永生包
echo "== 6. 永生包（每天一份，保留 $KEEP_ETERNAL 份）=="
mapfile -t ENCS < <(ls -1t "$BACKUP_DIR"/yue-eternal-*.enc 2>/dev/null)
CNT=${#ENCS[@]}
STAMP=$(tr -d ' \r\n' < "$ETERNAL_STAMP" 2>/dev/null)
if [ "$CNT" -eq 0 ]; then
  ng "备份目录 $BACKUP_DIR 里没有任何 yue-eternal-*.enc" "WITH_VOICE=1 bash $H/eternal_pack.sh"
else
  LATEST=${ENCS[0]}
  LDATE=$(basename "$LATEST" | sed -e 's/^yue-eternal-//' -e 's/\.enc$//')
  LSIZE=$(stat -c %s "$LATEST" 2>/dev/null || echo 0)
  echo "         最新 $(basename "$LATEST")  $((LSIZE/1024/1024))MB  mtime $(date -r "$LATEST" '+%F %T')"
  echo "         份数 $CNT/$KEEP_ETERNAL，时间戳 .eternal_date=${STAMP:-<空>}"
  for f in "${ENCS[@]}"; do
    printf '           - %s  %sMB\n' "$(basename "$f")" "$(( $(stat -c %s "$f" 2>/dev/null || echo 0)/1024/1024 ))"
  done

  if [ "$LDATE" = "$TODAY" ]; then
    ok "今天的永生包已生成（$LDATE）"
  elif [ -n "$STAMP" ] && [ "$STAMP" = "$TODAY" ]; then
    ng "时间戳说今天($TODAY)打过，但目录里没有今天的文件，最新是 $LDATE —— 时间戳被写脏了" "WITH_VOICE=1 bash $H/eternal_pack.sh"
  elif [ "${NOW_H:-0}" -lt 4 ]; then
    wa "今天还没打（现在 ${NOW_H} 点，守护 4 点后才打，属正常）" "4 点后仍没有：WITH_VOICE=1 bash $H/eternal_pack.sh"
  else
    ng "今天($TODAY)该打但没打，最新还停在 $LDATE" "先修守护 bash $H/bootstrap.sh，再补一份 WITH_VOICE=1 bash $H/eternal_pack.sh"
  fi

  [ "$LSIZE" -lt 1048576 ] && ng "最新包只有 $((LSIZE/1024))KB，疑似打包不完整（正常约 19MB）" "WITH_VOICE=1 bash $H/eternal_pack.sh 重打并看日志"

  if [ "$CNT" -ge "$KEEP_ETERNAL" ]; then
    ok "份数 $CNT/$KEEP_ETERNAL，留存达标"
  else
    wa "份数 $CNT/$KEEP_ETERNAL，留存未满（历史天数不够，非故障）" "不用处理，等每天自动累积"
  fi

  if [ -n "$STAMP" ]; then
    LAG=$(( ( $(date -d "$TODAY" +%s) - $(date -d "$STAMP" +%s) ) / 86400 ))
    [ "$LAG" -gt 1 ] && wa "时间戳停在 $STAMP，已 $LAG 天没更新 → 自动打包没在跑" "bash $H/bootstrap.sh 修守护"
  fi

  # 自动打包挂在守护里，守护不履职则明天也不会打
  case "$PROC_STATE" in
    live) : ;;
    *) wa "自动打包靠守护的 maybe_eternal 触发，守护状态为 $PROC_STATE，明天可能不会自动打" "bash $H/bootstrap.sh" ;;
  esac
fi
echo

# ------------------------------------------------ 结论
echo "==================== 总结 ===================="
printf '通过 %d 项 / 警告 %d 项 / 失败 %d 项\n' "$pass_n" "$warn_n" "$fail_n"
if [ "$fail_n" -gt 0 ]; then VERDICT=FAIL; RC=2
elif [ "$warn_n" -gt 0 ]; then VERDICT=WARN; RC=1
else VERDICT=PASS; RC=0; fi
echo "结论: $VERDICT"
if [ ${#HINTS[@]} -gt 0 ]; then
  echo; echo "下一步:"
  i=0
  for h in "${HINTS[@]}"; do i=$((i+1)); printf '  %d) %s\n' "$i" "$h"; done
else
  echo "全绿，无需处理。"
fi
exit $RC
