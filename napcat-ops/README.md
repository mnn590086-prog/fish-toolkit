# napcat-ops

QQ 机器人（NapCat + OneBot）在 Android 上的保活脚本组。为「手机当机器人宿主、没人守着」这个场景写的。

## 问题是什么

NapCat 跑在手机上，靠 `QQ` 进程 + OneBot 端口对外服务。真实运行里会遇到的坑：

1. **QQ 掉登录**：离线几天后凭据失效，重登要扫码。此时端口 3000 一直空着
2. **守护把登录踢掉**：巡检脚本看到 3000 不通就重启 QQ，扫码扫码到一半被重启，永远登不上
3. **守护自己被杀**：Android 后台清理、引擎重启都会带走它，然后全链路静默失效
4. **重启后没人拉**：手机重启，所有服务都不会自己起来

## 四个脚本怎么配合

| 脚本 | 职责 |
|---|---|
| `bootstrap.sh` | 一次性拉起全栈：消息通道、素材桥、面板、守护、看门狗，并做体检 |
| `napcat_guard.sh` | 主守护：探端口 → 不通就按规则重启 → 退避 → 记录 |
| `napcat_watchdog.sh` | 守护的守护：guard 挂了拉回来，桥挂了补一次 bootstrap，单实例 flock |
| `napcat_snapshot.sh` | 登录态快照：把小体积的登录凭据/设备标识备份下来，环境重置后能恢复 |
| `ops_check.sh` | 体检报告：各项端口、登录态、磁盘、守护状态，一条结论 |

## 两个关键设计（都是踩坑换来的）

**1. 登录宽限期**

QQ 进程刚起来时 3000 必然不通，这不是故障。守护会把「进程年龄 < 300 秒」视为登录中，**不重启**：

```bash
qage=$(ps -o etimes= -p "$qpid" | tr -d ' ')
if [ -n "$qage" ] && [ "$qage" -lt 300 ]; then
  say "QQ 进程仅 ${qage}s，可能还在登录，本轮不动它"; return 1
fi
```

**2. 重启退避**

登录态没了、要人扫码时，反复重启毫无意义，只会把登录窗口反复掐掉。所以 30 分钟内只允许重启一次，其余轮次只写日志 + 提醒人工：

```bash
if [ $((now - last)) -lt 1800 ]; then
  say "距上次重启仅 $(((now - last) / 60)) 分钟，先不重启（多半在等人扫码）"
  need_login_notice; return 1
fi
```

登录成功后自动清掉退避戳和提醒标记，恢复正常节奏。

## 配置

脚本不含任何密钥，全部从环境变量或 600 权限的文件读：

```bash
export NAPCAT_TOKEN=your-onebot-token        # OneBot HTTP 鉴权
export SSH_PASS_FILE=$HOME/.ssh_pass         # 容器 SSH 口令（600 权限）
export WB_TOKEN=your-gateway-token           # 公网网关
```

## 边界

- 这套东西**只解决「进程掉了拉回来」**，解决不了「登录态过期需要人扫码」——那一步只能人工
- 手机开机会把进程全清掉，除非有系统级自启（前台服务/开机广播），否则重启后仍需手动跑一次 `bootstrap.sh`
- 不要在生产群里盲测 QQ 接口：`set_group_leave`、`set_group_whole_ban` 这类调用会造成真实后果

## License

MIT
