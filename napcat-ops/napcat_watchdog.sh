#!/usr/bin/env bash
# 守护的守护：guard 自己也会被系统或引擎重启带走，这里每分钟自查一次。
# 为什么单独一个脚本：guard 负责业务（NapCat/桥/面板），watchdog 只负责
# "guard 还活着吗、素材桥还活着吗"，两者不互相依赖，任一个挂了另一个还能救。
H=/root/.dsh/dsh_wechat
LOG=$H/napcat_watchdog.log
say(){ echo "$(date '+%F %T') $*" >> "$LOG"; }

alive_guard(){ pgrep -f "napcat_gua[r]d" >/dev/null 2>&1; }
alive_bridge(){ curl -s -m 3 -o /dev/null "http://127.0.0.1:8099/health" 2>/dev/null; }

# 单实例：多个 watchdog 会同时重启 guard，反而打架
exec 9>"$H/.lock.watchdog"
if ! flock -n 9; then
  echo "$(date '+%F %T') 已有 watchdog 在跑，本次退出" >> "$LOG"
  exit 0
fi

say "watchdog 启动 (pid $$)"
while :; do
  if ! alive_guard; then
    say "guard 不在，拉起"
    ( cd "$H" && setsid nohup bash ./napcat_guard.sh > /dev/null 2>&1 & )
    sleep 5
  fi
  if ! alive_bridge; then
    say "素材桥不通，跑 bootstrap"
    ( cd "$H" && timeout 200 bash ./bootstrap.sh > /dev/null 2>&1 )
    sleep 10
  fi
  # 日志超过 2MB 就轮转，避免把磁盘写满
  if [ -f "$LOG" ] && [ "$(stat -c%s "$LOG" 2>/dev/null || echo 0)" -gt 2097152 ]; then
    mv "$LOG" "$LOG.1"; say "日志轮转"
  fi
  sleep 60
done
