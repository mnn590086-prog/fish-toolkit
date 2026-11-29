# fish-toolkit

两个自己用得上、顺手开源的小工具：给小米手环侧载快应用的管理器，和给 Starling（Minecraft Java 安卓启动器）做的简体中文补丁。

代码都是「先能用，再能看」的标准写的：有单测、有边界检查、失败时报出能看懂的原因，不搞黑盒。

---

## 1. banddock —— 小米手环快应用侧载管理器

给 `.rpk` 快应用做的装机工具。路线是 **无线 ADB → Mi Fitness 隐藏调试页 → 装快应用**，不拆机、不绕签名、不套壳别人的成品工具。

### 它解决什么

小米手环装第三方快应用是灰色地带：官方没开放入口，社区教程一堆，但每一步都要手工点、手工试。工具把这段流程固化下来，并且**把每一步的失败原因说清楚**，而不是让你对着黑屏猜。

### 关键设计

- **装机流程有闸门**：电量 ≥ 40%、sha256 复核、机型白名单（`designWidth` 比对）、校准坐标后才动手
- **失败自动回退**：任一步失败自动 `BACK` 回退并停住，不盲目重试
- **应用市场**：从目录 JSON 拉列表 → 下载 → 校验 → 入库，**入库后仍走原来的装机流程**，市场不绕开任何一道闸门
- **目录与包都当不可信输入**：缺字段 / sha256 非法 / url 非 https / id 重复 / 单条超 32MB，逐条丢弃并记录原因，不影响其他条目

### 结构

```
app/    Android：主页、装机、校准、蓝牙、应用市场
core/   纯 JVM：rpk 解析、ADB 协议、安装序列、市场目录与下载校验（有单测）
tools/  core 单测 runner、市场目录生成脚本
  market/gen_catalog.py   把一个目录的 .rpk 扫成 market.json（含 sha256）
  market/market.example.json
```

### 构建

```bash
# core 单测（任意 JDK 17+，不需要 Android SDK）
tools/run-core-tests.sh

# APK：Android Studio 打开本目录直接 Sync，或
gradle :app:assembleDebug
```

签名用环境变量，仓库里不放任何密钥：

```bash
export KEYSTORE_FILE=/path/to/release.jks
export KEYSTORE_PASS=********
```

### 自建应用市场

```bash
python3 tools/market/gen_catalog.py ./rpk "我的市场" https://cdn.example.com/band/ > market.json
```

把 `market.json` 和 `.rpk` 丢到任意静态托管，在应用里填市场地址即可。目录格式见 `tools/market/market.example.json`。

### 边界（重要）

- 侧载违反小米用户协议的可能性存在；固件 OTA 可能让流程失效，装之前先关手环自动更新
- 变砖、续航下降、兼容问题都是真实风险；白名单和电量守卫只是最低防线，不是免死金牌
- 只用于自有设备自用；不包含任何预装他人付费内容的能力

---

## 2. starling-zh —— Starling 启动器简体中文

[Starling](https://github.com/starling-client/starling) 是 Minecraft Java 版在 Android 上的原生移植（Rust + Vulkan）。它的界面文案是硬编码英文，仓库里没有 i18n 键，所以改资源文件没用，只能改源码。

*（游戏内界面本来就有中文，项目自带 `zh_cn.json`，进游戏 `Options → Language` 选简体中文即可。这里补的是**启动器外壳**。）*

### 包含什么

```
zh-launcher.patch                     标准 diff，git apply 直接用
values-zh-rCN-strings.xml             诊断弹窗那批文案的中文语言包（可直接提上游）
```

补丁改动两个文件、42 处：

| 位置 | 例子 |
|---|---|
| 侧边栏 | `Play → 游玩`、`Mods → 模组`、`Shaders → 光影`、`Skins → 皮肤` |
| 设置分类 | `画面设置`、`启动器设置`、`主题外观`、`操作与界面布局`、`诊断与日志` |
| 主界面 | `Your Java worlds, on Android → 你的 Java 世界，装在安卓上`、`Set up Starling → 初始化 Starling` |
| 排序项 | `排序：名称 / 类型 / 大小 / 状态` |

### 怎么用

```bash
git clone https://github.com/starling-client/starling.git
cd starling && git checkout v0.9.0
git apply /path/to/zh-launcher.patch
```

编译按上游要求走（NDK 28.2 + Rust + cargo-ndk，CI 大约 2 小时、16GB 内存）：

```bash
python3 packaging/android/build_apk.py --abi arm64-v8a --profile quick
```

### 说明

- 只翻了启动器外壳。**游戏内触控布局编辑器**的文案编译在 Rust 二进制里（字符串长度固定），不重编译动不了，所以没碰
- `MOD / PACK / SHADER` 这类格式标记保持英文，翻成中文反而看不懂
- 欢迎直接把这个补丁提给上游——加一个语言包目录就能生效，比我改 APK 有价值

---

## 3. dsh-plugin —— 小鱼总控（服务自愈）

DSH 手机端的本地小插件：一个状态条 + 一个面板，把本机几个常驻服务（素材桥、消息网关、守护进程）的健康状态摆到台面上，掉了自动拉起。

- 每 3 分钟自检一次；守护进程被杀会重新拉起
- 面板里能给五个服务各自的状态，并且一键启动
- 全部逻辑在本机，不联网、不上报

---

## 4. napcat-ops —— QQ 机器人保活脚本组

NapCat + OneBot 跑在 Android 上的运维脚本：主守护、守护的守护、登录态快照、体检。

针对的是真实会发生的四种故障：**QQ 掉登录、守护把登录踢掉、守护自己被系统杀、手机重启后没人拉**。两个关键设计是踩坑换来的：

- **登录宽限**：QQ 进程起来 300 秒内 3000 不通属正常，不重启（否则扫码扫到一半被掐）
- **重启退避**：登录态没了要人工扫码，30 分钟内只许重启一次，其余只写日志 + 提醒

详见 [napcat-ops/README.md](napcat-ops/README.md)。脚本不含任何密钥，全部走环境变量或 600 权限文件。


---

## 5. notes —— 踩坑笔记

[notes/踩坑笔记.md](notes/踩坑笔记.md)

做上面这些工具时撞过的墙，按「现象 → 原因 → 做法」写。挑几条最反直觉的：

- 安装报 `-124`：不是包坏了，是 `resources.arsc` 没按 Android 11+ 的要求**不压缩 + 4 字节对齐**
- proot 报 `execve("/bin/sh"): No such file or directory`：文件在，是 **loader 路径写死**或者**绝对软链落到了宿主机**
- `File.exists()` 会把好的软链判成不存在（它跟着软链走）
- OneBot 的 `3000` 返回 **403 是正常的**，那是鉴权通过的标志，不是挂了
- Rust 程序的界面文案**没法二进制汉化**（`&str` 长度固定），声称能做到的多半是假的
- 中转站的「满血」模型单价可以是普通模型的 **16 倍**，跟强弱无关

比代码更值钱的部分在这里。


---

## 6. fishdock —— 本机服务遥控器（Android）

一个玻璃风格的控制面板：把本机几个常驻服务（素材桥 / 消息网关 / 面板 / 守护 / QQ）的状态摆到台面上，一键拉起。

- 状态卡 4 秒轮询，红点会呼吸提醒
- 卡片错峰淡入、按钮按下回弹
- 只对本机回环放行明文 HTTP，公网强制 https（`network_security_config`）
- **不含任何密钥**：签名走环境变量，SSH 口令运行时随机生成

**注意**：仓库里不含内嵌内核资源（proot + rootfs，约 4MB）。需要时自行准备放进 `assets/rootfs/` 与 `jniLibs/`，命名规则见代码注释。


---

## 7. docs —— 给别人用的操作文档

三份面向「完全不会」的人的文档，都是在真实求助场景里写出来的：

| 文件 | 场景 |
|---|---|
| `00-给赵一峻-Claude与加速器安装.txt` | macOS 装 Claude 桌面版 + Clash Verge，含「无法验证开发者」怎么处理 |
| `01-给赵一峻-ClashVerge后续操作.txt` | 装好了但界面空白：导入订阅、选节点、开系统代理、验证、六个常见故障 |
| `02-给赵一峻-文件校验.txt` | 判断 DMG 有没有在传输中损坏（`shasum` 三步） |
| `03-starling汉化-编译说明.txt` | 汉化补丁有了之后怎么编出 APK（Actions / 本地两条路） |

**写这类文档的原则**：按「他现在屏幕上看到什么」来组织，不按功能分类；每个报错都写「现象 → 怎么办」，不解释原理。


---

## 关于这些代码

都是给自己用的工具，先解决具体问题，没有为了"好看"过度抽象。测试覆盖的是**容易出错的地方**（协议帧、签名填充、目录校验、解压顺序），不是凑覆盖率。

发现坑基本都写进了注释，包括踩过的错：例如 Android 11+ 要求 `resources.arsc` 未压缩且 4 字节对齐、Rust `&str` 长度固定导致二进制汉化不可行、Termux 版 proot 的 loader 路径被编译死。这些注释比代码本身更省后来人的时间。

## License

各子项目按其来源分别遵守：`banddock` 为本仓库原创（MIT）；`starling-zh` 的补丁与语言包按上游 Starling 的许可证使用。
