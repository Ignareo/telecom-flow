# 电信流量助手

**在一台 Android 手机上把中国电信的剩余流量、语音和欠费盯住**：定时拉取运营商数据，
在桌面、通知栏和首页三处展示，并给出日均可用与月底预测。
自用、侧载、单设备；没有服务器，没有统计 / 推送 / 广告 SDK。体积目标是 release APK ≤ 6 MB（M7 门禁，当前未达）。

```
 电脑端（一次性）                          手机端（常驻）
┌────────────────────────┐        ┌──────────────────────────────────────────┐
│ tools/get_token.py     │        │ 触发源：alarm / periodic / 开机 / 回连 /   │
│  服务密码 或 短信验证码 │        │        手动 / 回前台                       │
│  → RSA 登录            │        │        ▼                                 │
│  → token_v2.json + 终端 │        │ RefreshGate 唯一闸门（token/离线/防抖/静默）│
└───────────┬────────────┘        │        ▼ Run                             │
            │ 手动粘贴 JSON        │ RefreshCoordinator 唯一出网点 → 电信接口    │
            ▼                     │        ▼                                 │
┌────────────────────────┐        │ 缓存（DataStore）→ 首页 / 通知 / 小组件     │
│ App 导入页 → 校验 v2    │───────▶│ 三处展示只读缓存，绝不自己发请求            │
│ Keystore AES-GCM 加密   │        └──────────────────────────────────────────┘
└────────────────────────┘
```

## 功能

- **剩余通用流量一眼可见**：桌面小组件（2×1 / 4×1）、常驻通知、首页大字卡片三处同源。
- **完整用量视图**：通用/专用/定向流量包明细、通用语音与专用语音、欠费与余额、短信（运营商不提供时显示 `—`）。
- **日均可用与月底预测**：按中国电信自然月与分数化时间进度计算，给出「充裕 / 略快 / 偏快 / 已超量」四档状态。
- **刷新策略可控**：15 / 30 / 60 分钟三档、夜间静默 00:00–07:00、失败退避 1×/2×/4×、手动刷新 30 秒防抖。
- **token 失效可恢复**：`X201` 只提示一次重导入入口、不进入退避；电脑端脚本重跑即可换 token，不用重装。
- **无常驻前台服务**：刷新由 `AlarmManager` + `WorkManager` 双通道驱动，通知由 `NotificationManager` 维护。
- **隐私最小化**：凭据用 Android Keystore AES-GCM 存本机；`allowBackup=false` 且备份/迁移规则排除凭据。

## 快速开始

前置：Android SDK 含 `android-37`、一台 Android 16+ 真机（开发基线为 vivo `V2609A` / Android 17）、
Python 3.9+。本机没有 `gradle` 命令，统一用工具链入口：

```bash
# 1) 构建 + 装机
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleDebug
adb -s <serial> install -r <repo>/android/app/build/outputs/apk/debug/app-debug.apk

# 2) 电脑端拿 token（服务密码路线；政企号用 --sms 分步走）
export TELECOM_PHONE=<PHONE> TELECOM_PWD=<PASSWORD>
python3 tools/get_token.py          # 写 tools/token_v2.json（600）并打印同一份 JSON

# 3) App →「导入」页 → 粘贴上面打印的整份 JSON → 导入 → 回首页点「立即刷新」
```

`android/local.properties` 一般无需手工创建：`gw` 已导出 `ANDROID_HOME` / `ANDROID_SDK_ROOT`，AGP 会直接用它定位 SDK。只有在不经过 `gw` 的构建路径（如 Android Studio 直接打开工程）里，才需要写 `sdk.dir=$ANDROID_TOOLCHAIN_HOME/sdk`（该文件不入库）。

## 测试与验收

```bash
# 全量单测（闸门 / 写序 / 解析 / 快照 / 计算 / 格式化 / 缓存 …，数量以实际输出为准）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks

# 真机 instrumentation（通知开关、设置页 Intent、手动刷新共用 unique 链）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:connectedDebugAndroidTest

# 真实链路探针（默认 skip，需 token + 网络）
REAL_PROBE=1 $ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --tests "*.RealApiProbeTest"

# 发布构建 + 体积门禁（阈值 6 MiB，超限即不许发版）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleRelease && tools/check_size.sh
```

验收判据不是"测试全绿"，而是负向断言：**每条「应该跳过 / 不写入 / 不覆盖」的规则，
都要用执行前后的目标状态证明**（`schedule.preferences_pb` 字段对比、`auth.preferences_pb` 整文件 sha256、
`dumpsys alarm` 条目、`dumpsys notification` 活动段）。完整 S1–S17 与 N1–N13 见 `PLAN.md` §7.5 / §15.2。

## 文档地图

| 入口 | 内容 |
|---|---|
| [docs/README.md](docs/README.md) | 文档总索引 + 三条阅读路线（新人 / 改刷新链 / 改 UI） |
| [docs/onboarding.md](docs/onboarding.md) | 5 分钟跑起来、常用命令、已知坑 |
| [docs/architecture.md](docs/architecture.md) | 分层、三条数据流、关键类职责、存储布局 |
| [docs/refresh-policy.md](docs/refresh-policy.md) | 刷新链唯一契约（触发源、闸门、退避、alarm 闭环） |
| [docs/ui-spec.md](docs/ui-spec.md) | 显示口径 v1.5、页面结构、通知与小组件 |
| [docs/protocol.md](docs/protocol.md) | 查询接口、凯撒混淆、响应结构、token payload v2 |
| [docs/tools.md](docs/tools.md) | 电脑端脚本、退出码、fixtures 与脱敏规则 |
| [docs/testing.md](docs/testing.md) | 测试矩阵、命令、负向断言摘要、证据规范 |
| [docs/operations.md](docs/operations.md) | 真机取证、N6 步骤、体积门禁、故障排查 |
| [PLAN.md](PLAN.md) | 契约真源（协议 / 刷新 / 数据模型 / 显示与计算口径 / 验收） |
| [AGENTS.md](AGENTS.md) | 给 AI 接手者的写域、不变量与提交检查清单 |

## 项目状态

| 阶段 | 状态 |
|---|---|
| M0 协议 spike | 已完成：登录脚本跑通、真实响应落 fixtures、字段表与凯撒/时区单测 |
| M1 App 骨架 + 导入 | 已完成：手动粘贴导入、`AuthCredential` 有效值解析、启动恢复 |
| M2 调度链 | 已完成：闸门 / alarm / Worker / 静默期 / 常驻通知 / 退避 / X201 重导入 |
| M3 桌面小组件 | 已完成：Glance 2×1/4×1、主体与刷新键双热区 |
| M4 日均与预测 | 已完成：等级判定、月底预测、31 天快照与趋势提示 |
| M5 vivo 小组件与负一屏 | 待办：需真机验证负一屏是否收录第三方 AppWidget |
| M6 稳定性 | 待办：持续运行观察、OriginOS 白名单引导、real release 签名 |
| M7 发布门禁 | 待办：R8 + 单 ABI 后的体积实测与签名产物 |

## 安全与隐私

- **token 只在电脑端产生**：手机端不实现登录、不接触服务密码；服务密码只从环境变量 / `.env` / `getpass` 读取。
- **凭据加密落盘**：Keystore AES-GCM（别名 `telecom_flow_auth`）；解密失败不崩溃，清凭据并走重导入。
- **备份不带凭据**：`allowBackup="false"` + `dataExtractionRules` 同时排除 `cloud-backup` 与 `device-transfer`。
- **原始响应不落库**：只有 debug 变体（`RAW_CACHE_ENABLED=true`）写 `cacheDir/last_raw.json`，release / releaseLike 都不写。
- **仓库不含敏感信息**：`tools/token_v2.json`、`tools/.env`、`evidence/`、`docs/shots/`、`build/` 均已 gitignore；
  fixtures 入库前脱敏，真机日志与序列号只留后 6 位。
- **无云端依赖**：只用 OkHttp / Compose / WorkManager / DataStore / Glance 这类本地库，不集成统计、推送、广告或云端配置 SDK。

## 目录结构

```
telecom-flow/
├── docs/                 # 9 篇理解文档（入口 docs/README.md）
├── tools/                # 电脑端：登录脚本、抓样本、pb 解析、体积门禁、真机取证
│   └── fixtures/         # 脱敏后的真实响应样本 + 真机基线
├── android/              # Gradle 单模块 :app
│   └── app/src/
│       ├── main/java/com/keke/telecomflow/   # core / net / data / worker / alarm / plan / ui / notify / widget / cache
│       ├── main/res/                          # 主题、图标、widget-info、data-extraction-rules
│       ├── test/                              # JVM 单测
│       └── androidTest/                       # 真机 instrumentation
├── PLAN.md               # 契约真源
├── IMPLEMENTATION.md     # 施工细节（只读，不定义契约）
├── AGENTS.md             # AI 上手手册
└── README.md
```

## 已知限制

- **不承诺准点刷新**：非精确闹钟会被系统合并/延后，Doze 与厂商冻结下间隔会明显变长；
  本项目只保证"链路完整、无重复、无断链"，不保证"每 15 分钟一次"。
- **单设备自用**：只以一台 vivo `V2609A` / Android 17 为基线；`minSdk 36`，Android 15 及更低装不上，
  Android 16 只尽力安装、不做兼容验收。
- **只支持中国电信**：移动 / 联通不适用；接口字段变化时可能出现「—」，需按 `docs/protocol.md` §9 的流程跟进。
- **短信条数大概率不可得**：实测响应没有短信节点，App 显示「—」并标注运营商未提供。
- **只能手动粘贴导入**：不做扫码 / 深链 / 剪贴板自动读取；设备输入法的智能标点会让自动化导入不可靠。
- **负一屏未验证**：M5 尚未开始，桌面小组件已可用，但 vivo 负一屏是否收录第三方 AppWidget 需要真机确认。
- **没有多语言**：资源只保留 `zh`，界面文案为中文。
