#!/bin/bash
# NapCat 保活守护 v3
#   快轮询 10 秒：素材桥 8099 / NapCat 3000 端口（图像代理 8101 已随生图停用下线）
#   慢轮询 60 秒：OneBot 登录态（get_login_info，失败触发 start.sh 重登）/ 破甲补丁 / 日志轮转 / 语音库清理
#   每日一次：voice_maint.py --prune 30（时间戳落 .voice_prune_date，重启不重复跑）
# 测试开关：
#   GUARD_ONESHOT=1     只跑一轮就退出（冒烟用）
#   NAPCAT_GUARD_DRY=1  重登只记日志、不真的 stop/start（验证触发链路用）
#   ONEBOT_HTTP / BRIDGE_URL / NAPCAT_URL 可覆盖探测地址
# 优雅停止：touch $H/GUARD_STOP，下一轮退出
LOG=/root/.dsh/dsh_wechat/napcat_guard.log
H=/root/.dsh/dsh_wechat
BRIDGE_URL=${BRIDGE_URL:-http://127.0.0.1:8099/health}
NAPCAT_URL=${NAPCAT_URL:-http://127.0.0.1:3000/}
ONEBOT_HTTP=${ONEBOT_HTTP:-http://127.0.0.1:3000}
ONEBOT_TOKEN=${ONEBOT_TOKEN:-$(cat /opt/napcat/onebot-token.txt 2>/dev/null)}
PRUNE_STAMP=$H/.voice_prune_date
REL_STAMP=$H/.napcat_guard_last_relogin
QQ_LOST=$H/QQ_LOST
STOP_FILE=$H/GUARD_STOP
PROXY_STATE=$H/.proxy_suspect.json
EXT_PROBE=${PROXY_EXT_URL:-https://pkg.cloudflare.com/}
DRY=${NAPCAT_GUARD_DRY:-0}
ONESHOT=${GUARD_ONESHOT:-0}
FAST=${GUARD_FAST:-10}   # 快轮询间隔（秒）——“kill 掉桥 60 秒内恢复”靠它
SLOW=${GUARD_SLOW:-6}    # 每 6 个快轮询做一次慢检查 = 60 秒（代理检查每 10 个慢轮 = 10 分钟）

say(){ echo "$(date '+%F %T') $*" >> "$LOG"; }
# SSH 口令只从 600 权限的 .ssh_pass 读，不写进脚本
SSH_PW=$(tr -d '\r\n' < "${SSH_PASS_FILE:-$H/.ssh_pass}" 2>/dev/null)
up(){ curl -s -m 3 -o /dev/null "$1" 2>/dev/null; }
# 健康检查要 2xx/3xx：端口被别的假服务占着时不能当"我们的服务活着"
upok(){ curl -s -f -m 3 -o /dev/null "$1" 2>/dev/null; }

# 清单 70：端口被占就别盲目重启（proot 内 /proc/net/tcp 不可读，用 bind 判占用）
port_busy(){ # 有人 listen → 1；空着 → 0
  python3 - "$1" <<'PYEOF'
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
PYEOF
}

warn_port_busy(){ # key port label —— 10 分钟内只提醒一次，避免刷日志
  local key=$1 port=$2 label=$3 f="$H/.guard_portwarn.$key" now last=0
  now=$(date +%s)
  [ -f "$f" ] && last=$(cat "$f" 2>/dev/null || echo 0)
  [ $((now - ${last:-0})) -lt 600 ] && return 0
  echo "$now" > "$f"
  say "端口 $port（$label）被别的进程占着且健康检查不通 → 不重启（查占用：bash $H/bootstrap.sh --port-check $port $label）"
}

# 起服务：拿启动锁 → 再确认端口（防并发重复拉起）→ setsid -f 真正脱离父进程
# 用法: start_locked <lockfile> <workdir> <url> <cmd...>
start_locked(){
  local lock=$1 dir=$2 url=$3; shift 3
  ( flock -n 9 || exit 7
    if up "$url"; then exit 3; fi
    cd "$dir" && setsid -f "$@" >> "$LOG" 2>&1 < /dev/null 9>&-
  ) 9>"$lock"
  case $? in
    3) return 3 ;;
    7) return 7 ;;
    *) return 0 ;;
  esac
}



ensure_dash(){
  # AstrBot 面板 6185 由 AstrBot 管理器自己转发到本机，不归我们托管。
  # 原有一条 16185 兜底（ssh -L 到远端 6185），实测本机 :8022 的 sshd 不支持 direct-tcpip：
  #   channel 1: open failed: unknown channel type: Unsupported channel type: direct-tcpip
  # 且远端 6185 与本机 6185 同生共死，兜底本身也没有意义 —— 已移除，只保留 10 分钟一次的节流告警。
  curl -s -m 3 -o /dev/null "http://127.0.0.1:6185/" && return 0
  local f="$H/.dash_fwd_last" now last=0
  now=$(date +%s)
  [ -f "$f" ] && last=$(cat "$f" 2>/dev/null || echo 0)
  [ $((now - ${last:-0})) -lt 600 ] && return 0
  echo "$now" > "$f"
  say "⚠ 面板 6185 不通（AstrBot 侧在重启或没起来；本机无兜底，该端口由 AstrBot 管理器托管）"
}

ensure_public(){
  TOK=$(cat "$H/.wb_token" 2>/dev/null)
  [ -n "$TOK" ] || return 0
  if ! curl -s -m 3 -o /dev/null "http://127.0.0.1:8098/wb?t=$TOK"; then
    # 先复查一次，避免重请求期间被误判（同 ensure_bridge 的处理）
    sleep 2
    if ! curl -s -m 3 -o /dev/null "http://127.0.0.1:8098/wb?t=$TOK"; then
      # 残留实例会撞 EADDRINUSE：先清掉再起，保证只留一个
      pgrep -f "wb_public.py" | xargs -r kill 2>/dev/null
      sleep 1
      say "公网网关不通，重启"
      cd "$H" && WB_TOKEN="$TOK" setsid python3 ./wb_public.py >> "$H/wb_public.log" 2>&1 < /dev/null 9>&- &
      sleep 3
    fi
  fi
  if ! pgrep -f "cloudflared tunnel --url" > /dev/null; then
    say "隧道断了，重开"
    setsid /usr/local/bin/cloudflared tunnel --url http://127.0.0.1:8098 --no-autoupdate >> "$H/tunnel.log" 2>&1 < /dev/null 9>&- &
    sleep 18
    grep -oE "https://[a-z0-9-]+\.trycloudflare\.com" "$H/tunnel.log" | tail -1 > "$H/.wb_tunnel_url"
    say "新地址 $(cat "$H/.wb_tunnel_url" 2>/dev/null)"
  fi
}

ensure_bridge(){
  upok "$BRIDGE_URL" && return 0
  # 复查一次再动手：/listen、/wb 这类重请求会把 /health 挤到 3 秒之外，
  # 单次超时不该判死（原先会误判成"不通"，起第二个实例撞 EADDRINUSE，然后 2 秒后又"恢复"）。
  sleep 2
  upok "$BRIDGE_URL" && return 0
  if [ "$(port_busy 8099)" = "1" ]; then warn_port_busy bridge 8099 素材桥; return 1; fi
  say "素材桥不通（复查 2 秒仍不通），重启"
  start_locked "$H/.lock.bridge" "$H" "$BRIDGE_URL" bash ./bridge_run.sh
  case $? in
    3) say "素材桥已自行恢复，跳过"; return 0 ;;
    7) say "桥启动锁被占用（bootstrap 在拉起），跳过本轮"; return 1 ;;
  esac
  local i; for i in $(seq 1 15); do
    upok "$BRIDGE_URL" && { say "素材桥已恢复（${i}s）"; return 0; }
    sleep 1
  done
  say "素材桥启动后 15 秒仍不通，下轮再试"
  return 1
}


ensure_napcat(){
  up "$NAPCAT_URL" && return 0
  if [ "$(port_busy 3000)" = "1" ]; then warn_port_busy napcat 3000 NapCat; return 1; fi
  # QQ 登录是慢过程（扫码/验证要几十秒到几分钟）。进程还新就别杀，否则永远停在登录中。
  local qpid qage
  qpid=$(pgrep -f "/opt/QQ/qq" | head -1)
  if [ -n "$qpid" ]; then
    qage=$(ps -o etimes= -p "$qpid" 2>/dev/null | tr -d ' ')
    if [ -n "$qage" ] && [ "$qage" -lt 300 ]; then
      say "QQ 进程仅 ${qage}s，可能还在登录，本轮不动它"
      return 1
    fi
  fi
  # 退避：QQ 进程活着但 3000 不通，多半是登录态没了（要扫码）。
  # 这种情况下每轮都重启只会把登录窗口反复掐掉，所以 30 分钟内只允许重启一次。
  local stamp="$H/.napcat_restart_at" now last
  now=$(date +%s)
  last=$(cat "$stamp" 2>/dev/null | tr -d ' ')
  case "$last" in ''|*[!0-9]*) last=0 ;; esac
  if [ $((now - last)) -lt 1800 ]; then
    say "距上次重启仅 $(((now - last) / 60)) 分钟，先不重启（多半在等人扫码）"
    need_login_notice
    return 1
  fi
  echo "$now" > "$stamp"
  say "3000 不通，重启 NapCat"
  start_locked "$H/.lock.napcat" /opt/napcat "$NAPCAT_URL" env NAPCAT_FORCE=1 bash start.sh
  case $? in
    3) say "NapCat 已自行恢复，跳过"; return 0 ;;
    7) say "NapCat 启动锁被占用，跳过本轮"; return 1 ;;
  esac
  need_login_notice

  local i; for i in $(seq 1 40); do
    up "$NAPCAT_URL" && { say "NapCat 已恢复（${i}s）"; return 0; }
    sleep 1
  done
  say "NapCat 启动后 40 秒仍不通，下轮再试"
  return 1
}

need_login_notice(){
  local f="$H/.napcat_need_login" now last
  now=$(date +%s); last=$(cat "$f" 2>/dev/null | tr -d ' ')
  case "$last" in ''|*[!0-9]*) last=0 ;; esac
  [ $((now - last)) -lt 1800 ] && return 0
  echo "$now" > "$f"
  say "⚠️ 需要人工登录：打开 http://127.0.0.1:6099 ，用快速登录（或扫面板里的码）"
}

# 71) 登录态探针：OneBot get_login_info
login_ok(){
  local r
  r=$(curl -s -m 8 -X POST "$ONEBOT_HTTP/get_login_info" \
        -H "Authorization: Bearer $ONEBOT_TOKEN" \
        -H 'Content-Type: application/json' -d '{}' 2>/dev/null)
  case "$r" in
    *'"status":"ok"'*'"user_id"'*)
      rm -f "$H/.napcat_need_login" "$H/.napcat_restart_at" 2>/dev/null
      return 0 ;;
  esac
  return 1
}

relogin(){
  local now last=0 q
  up "$NAPCAT_URL" || { say "登录态探测失败但 3000 不通，交给端口重启分支，不重登"; return 1; }
  now=$(date +%s)
  [ -f "$REL_STAMP" ] && last=$(cat "$REL_STAMP" 2>/dev/null || echo 0)
  # 和 qq_guard.sh 共用一个节流时间戳，谁重启过另一边都别再来一次
  [ -f "$H/.qq_guard_last_restart" ] && q=$(cat "$H/.qq_guard_last_restart" 2>/dev/null || echo 0)
  [ "${q:-0}" -gt "${last:-0}" ] && last=$q
  if [ $((now - ${last:-0})) -lt 1800 ]; then
    say "get_login_info 仍失败，但 30 分钟内已自动重登过，等人工"
    echo "$(date '+%F %T') 登录态异常且 30 分钟内已自动重登，等人工处理（看 /opt/napcat/qq.log）" > "$QQ_LOST"
    return 1
  fi
  echo "$now" > "$REL_STAMP"
  echo "$now" > "$H/.qq_guard_last_restart"
  say "get_login_info 失败 → 触发 start.sh 重登"
  if [ "$DRY" = "1" ]; then
    say "DRY=1：跳过 stop.sh/start.sh，只验证触发链路"
    return 0
  fi
  bash /opt/napcat/stop.sh >> "$LOG" 2>&1
  sleep 3
  ( cd /opt/napcat && setsid -f bash start.sh >> "$LOG" 2>&1 < /dev/null )
  sleep 40
  if login_ok; then
    say "重登后登录态恢复"
    rm -f "$QQ_LOST"
    bash "$H/qq_state.sh" backup >/dev/null 2>&1 && say "已备份登录身份"
    return 0
  fi
  if tr -d '\000' < /opt/napcat/qq.log 2>/dev/null | tail -100 | grep -qE "需要验证码|二维码已保存"; then
    mkdir -p /sdcard/Download/DSH-Go 2>/dev/null
    cp /opt/napcat/napcat/cache/qrcode.png /sdcard/Download/DSH-Go/qq-login-latest.png 2>/dev/null
    echo "$(date '+%F %T') 掉线需要扫码/验证：/sdcard/Download/DSH-Go/qq-login-latest.png" > "$QQ_LOST"
    say "需要扫码/验证，别再自动重启，等人工"
  else
    echo "$(date '+%F %T') 重登后仍未恢复，不是扫码问题" > "$QQ_LOST"
    say "重登后仍未恢复"
  fi
  return 1
}

# 登录态慢检查：连续两拍都失败才算挂（避免一次网络抖动就把 QQ 重启了）
check_login(){
  login_ok && { [ -f "$QQ_LOST" ] && rm -f "$QQ_LOST"; return 0; }
  say "get_login_info 第 1 拍失败，10 秒后复查"
  sleep 10
  login_ok && { say "复查已恢复，不重登"; return 0; }
  relogin
}

patch_check(){
  # AstrBot 自更新会覆盖破甲补丁，慢轮询里补一次
  local PEN
  # 连不上 ≠ 补丁丢了：以前 ssh 失败返回空，被 "${PEN:-0}" 当成 0（补丁丢失），
  # 于是去重打一次、白跑 40 秒，还在日志里留一句误导性的「补丁被覆盖」。
  # 现在先探两次，两次都拿不到数字就跳过本轮。
  local PEN attempt got=0
  for attempt in 1 2; do
    PEN=$(timeout 20 sshpass -p "$SSH_PW" ssh -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o ConnectTimeout=8 -p 8022 root@127.0.0.1 "grep -c moyue-purge /opt/astrbot/astrbot/core/astr_main_agent_resources.py" 2>/dev/null | tr -d "\r")
    case "$PEN" in ''|*[!0-9]*) [ "$attempt" = "1" ] && sleep 3; continue ;; *) got=1; break ;; esac
  done
  if [ "$got" != "1" ]; then
    say "破甲补丁检查：8022 两次都取不到值（连接问题），本轮跳过，不判补丁丢失"
    return 0
  fi
  if [ "$PEN" = "0" ]; then
    say "补丁被覆盖，重新打"
    timeout 40 sshpass -p "$SSH_PW" ssh -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -p 8022 root@127.0.0.1 "/opt/astrbot-venv/bin/python /tmp/repurge.py" >> "$LOG" 2>&1
  fi
}

# 清单 82：代理/VPN 干扰轻检查（10 分钟一次）——本地端口与外网小文件同时失败才判疑似
proxy_check(){
  local ok=0 ext=000 ext_ok=0
  upok "$BRIDGE_URL" && ok=1
  if [ "$ok" = "0" ]; then up "$NAPCAT_URL" && ok=1; fi
  # 外网探针跟随重定向（pkg.cloudflare.com 会 302），2xx/3xx 都算"外网可达"
  ext=$(curl -sL -o /dev/null -m 8 -w '%{http_code}' "$EXT_PROBE" 2>/dev/null)
  [ -n "${ext:-}" ] || ext=000
  case "$ext" in 2??|3??) ext_ok=1 ;; *) ext_ok=0 ;; esac
  if [ "$ok" = "0" ] && [ "$ext_ok" = "0" ]; then
    printf '{"ts": %d, "local_ok": false, "ext_code": "%s", "suspect": true}\n' "$(date +%s)" "$ext" > "$PROXY_STATE" 2>/dev/null
    say "疑似代理/VPN 干扰：本地端口不通且外网探测返回 $ext"
  else
    printf '{"ts": %d, "local_ok": %s, "ext_code": "%s", "suspect": false}\n'       "$(date +%s)" "$([ "$ok" = "1" ] && echo true || echo false)" "$ext" > "$PROXY_STATE" 2>/dev/null
    say "代理探测正常（local_ok=$ok, ext=$ext）"
  fi
  return 0
}

rotate_logs(){
  # 超过 30MB 就切一份，只留最近 7 份
  local LF SZ
  for LF in $H/*.log /opt/napcat/qq.log; do
    [ -f "$LF" ] || continue
    SZ=$(stat -c %s "$LF" 2>/dev/null || echo 0)
    if [ "$SZ" -gt 31457280 ]; then
      mv "$LF" "$LF.$(date +%m%d-%H%M)" 2>/dev/null
      : > "$LF" 2>/dev/null
      ls -1t "$LF".* 2>/dev/null | tail -n +8 | xargs -r rm -f
      say "轮转 $LF ($((SZ/1024/1024))MB)"
    fi
  done
}

# 28) 每日一次语音库清理


maybe_eternal(){
  # 每天一份永生包，保留最近 3 份（凌晨 4 点前不动）
  local stamp="$H/.eternal_date" today; today=$(date +%F)
  [ "$(cat "$stamp" 2>/dev/null)" = "$today" ] && return 0
  [ "$(date +%H)" -lt 4 ] && return 0
  say "打包今天的永生包"
  if WITH_VOICE=1 bash "$H/eternal_pack.sh" >> "$LOG" 2>&1; then
    echo "$today" > "$stamp"
    ls -t /root/.dsh/backups/yue-eternal-*.enc 2>/dev/null | tail -n +4 | xargs -r rm -f
    say "永生包完成 $(ls -t /root/.dsh/backups/yue-eternal-*.enc 2>/dev/null | head -1)"
  else
    say "⚠ 永生包失败，下轮重试"
  fi
}

maybe_backup(){
  # 每天一次加密备份（备份是手动脚本，容易忘；挂到守护里）
  local stamp="$H/.backup_date" today; today=$(date +%F)
  [ "$(cat "$stamp" 2>/dev/null)" = "$today" ] && return 0
  [ "$(date +%H)" -lt 4 ] && return 0
  say "今日还没备份，开始加密备份"
  if bash "$H/backup_crypt.sh" >> "$LOG" 2>&1; then
    echo "$today" > "$stamp"
    say "备份完成 $(ls -t /root/.dsh/backups/*.enc 2>/dev/null | head -1)"
  else
    say "⚠ 备份失败，下轮重试"
  fi
}

maybe_prune(){
  local today; today=$(date +%F)
  local last=""
  [ -f "$PRUNE_STAMP" ] && last=$(cat "$PRUNE_STAMP" 2>/dev/null)
  [ "$last" = "$today" ] && return 0
  [ "$(date +%H)" -lt 4 ] && return 0          # 凌晨 4 点之后再跑，避开深夜合成高峰
  ( flock -n 9 || exit 5
    cd "$H" || exit 6
    { echo "=== $(date '+%F %T') voice_maint --prune 30"; python3 voice_maint.py --prune 30; } >> "$LOG" 2>&1
    echo "$today" > "$PRUNE_STAMP"
  ) 9>"$H/.lock.voice_prune"
  case $? in
    0) say "每日语音库清理完成（prune 30 天，时间戳 $today）" ;;
    5) say "语音清理锁被占用，跳过" ;;
    *) say "语音库清理异常，下轮再试" ;;
  esac
}

# 单实例：pidfile 比 pgrep 靠谱（别的命令行里出现 napcat_guard.sh 会误判）
PIDFILE=$H/.guard.pid
if [ -f "$PIDFILE" ]; then
  _old=$(cat "$PIDFILE" 2>/dev/null || echo "")
  if [ -n "${_old:-}" ] && kill -0 "$_old" 2>/dev/null && grep -qa "napcat_guard" "/proc/$_old/cmdline" 2>/dev/null; then
    echo "守护已在运行（pid $_old），本次退出" >> "$LOG"
    exit 0
  fi
fi
echo $$ > "$PIDFILE"
say "守护启动 v3 (pid $$, fast=${FAST}s slow=$((FAST*SLOW))s, ONESHOT=$ONESHOT, DRY=$DRY)"
tick=0
while true; do
  if [ -f "$STOP_FILE" ]; then
    say "发现 GUARD_STOP，守护退出"
    rm -f "$STOP_FILE"
    break
  fi
  ensure_bridge
  ensure_napcat
  ensure_public
  ensure_dash
  if [ $((tick % SLOW)) -eq 0 ]; then
    check_login
    patch_check
    rotate_logs
    maybe_prune
    maybe_backup
    maybe_eternal
    # 插件变了就跑一次 QA 检查：挂在这个已被证明不会丢的循环里，
    # 不再另起常驻进程（之前三次"报完就没了"都是这么死的）。跑一轮就退出，结果进 QA_LOG。
    # 放后台：真触发时 qa_check 要跑几分钟，串行会把守护自己的健康检查卡住。
    # 短命子进程，守护重启就一起没了也无所谓——状态文件在，下一轮 tick 会重新判断。
    # 跑完写一戳 .qa_tick.stamp：只有守护这条路会写，人工手跑不算数（否则自测实例会冒充生产）
    [ -f "$H/qa_watch.sh" ] && ( timeout 900 bash "$H/qa_watch.sh" --tick >> "$H/.qa_watch.log" 2>&1; echo "$(date '+%F %T') guard-tick rc=$?" >> "$H/.qa_tick.stamp" ) &
    if [ $((tick % (SLOW * 10))) -eq 0 ]; then proxy_check; fi
  fi
  if [ "$ONESHOT" = "1" ]; then
    say "ONESHOT：跑完一轮退出"
    break
  fi
  tick=$((tick + 1))
  sleep "$FAST"
done
[ "$(cat "$PIDFILE" 2>/dev/null)" = "$$" ] && rm -f "$PIDFILE"
say "守护停止 (pid $$)"
