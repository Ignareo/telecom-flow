# onboarding：5 分钟把这个项目跑起来

## 1. 这是什么

一台自用 Android 手机上的**电信套餐流量监控 App**（原生 Kotlin / Compose，单设备、侧载安装、不上架）。
它定时拉取中国电信的套餐查询结果，在**首页 / 常驻通知 / 桌面小组件**三处展示：
剩余通用流量、流量包明细、通用语音、当前欠费、余额、日均可用与月底预测。

数据链路只有两段：

```
[电脑端] tools/get_token.py ──登录(RSA)──▶ token_v2.json + 终端打印同一份 JSON
                                              │ 用户手动粘贴
[手机端] 导入页 ──校验 v/必填/at──▶ Keystore AES-GCM ──▶ DataStore(auth)
                                            定时/Wi-Fi/手动触发 ──▶ 唯一出网点 ──▶ 电信查询接口
```

为什么登录放电脑端：登录要 RSA 加密服务密码并处理「设备信任 / 短信验证」，
而查询只需要一个长效 token。把一次性登录挪到电脑端后，App 端不需要 RSA、不需要服务器、不需要账号密码。

## 2. 这不是什么（避免误投入）

- **不是多账号 / 家庭套餐管理工具**：数据结构预留 `phone`，UI 不做多账号切换。
- **不是通用运营商监控**：只对接中国电信 `qryImportantData`，不兼容移动 / 联通。
- **不支持低版本 Android**：`minSdk 36`（Android 16 仅尽力安装，Android 15 及更低装不上）。
- **没有后台前台服务、不做秒级轮询**：刷新间隔由系统调度器（alarm + WorkManager）决定，
  App 不承诺准点；Doze / 厂商冻结下间隔会变长，这是设计取舍，不是缺陷。
- **不上报任何数据**：无统计 / 推送 / 广告 SDK，无自建服务器。
- **不做写操作**：不充值、不办理、不变更套餐。

## 3. 一页架构

```
                 ┌──────────────────────────── 触发源（5 类）────────────────────────────┐
                 │ SCHEDULED: alarm setAndAllowWhileIdle + PeriodicWorkRequest(15/30/60)  │
                 │ BOOT: BOOT_COMPLETED / MY_PACKAGE_REPLACED                             │
                 │ MANUAL: 下拉/按钮/组件刷新键/通知 action                               │
                 │ RESUME_UNLOCK: 冷启动/回前台                                           │
                 │ CONNECTIVITY: 回连（仅进程活着）                                       │
                 └───────────────────────────────┬──────────────────────────────────────┘
                                                 ▼
                          RefreshGate.shouldRun()  ← 唯一判定点（token→离线→防抖→…）
                                                 ▼ Run
                     WorkManager unique work（refresh-once，KEEP / APPEND_OR_REPLACE）
                                                 ▼
                  RefreshCoordinator.runOnce()  ← 唯一出网点；写 lastAttemptAt → 直接 POST
                                                 ▼
              OkHttpTelecomApi → qryImportantData → ApiClassifier → FlowParser
                                                 ▼ 成功
       ScheduleState.lastSuccessAt（先） → FlowSummary.fetchedAt（后） → 快照 → 通知 → 小组件
                                                 ▼ 失败/失效
       nextEligibleAt 退避 / needsReimport 重导入（不计数、不退避）
                                                 ▼ 收尾
                          AlarmScheduler.schedule()  ← 唯一 alarm 出口，重算下次候选时刻
```

三处展示（首页 / 通知 / 组件）**只读缓存，绝不自己发请求**。这是全项目最重要的一条设计约束。

## 4. 目录速览

```
<repo>/
├── PLAN.md              # 契约真源：协议、刷新策略、数据模型、显示与计算口径、验收断言
├── AGENTS.md            # AI 上手手册：写域、不变量、提交检查清单
├── README.md            # GitHub 落地页
├── docs/                # 本目录：9 篇理解文档（入口 docs/README.md）
├── tools/               # 电脑端：get_token.py / fetch_sample.py / pb_state.py / fixtures / 取证脚本
├── evidence/            # 本地复核报告（.gitignore，不入库）
└── android/             # Gradle 单模块 :app
    ├── settings.gradle.kts / gradle/libs.versions.toml / app/build.gradle.kts
    └── app/src/
        ├── main/java/com/keke/telecomflow/   # 见下方分层
        ├── main/res/xml/                     # data_extraction_rules.xml、flow_widget_info.xml
        ├── test/                             # JVM 单测（数量以 gw 实际输出为准）
        └── androidTest/                      # 真机 instrumentation（通知开关 / 设置 Intent / 唯一链）
```

代码分层（`android/app/src/main/java/com/keke/telecomflow/`）：

| 目录 | 内容 |
|---|---|
| 根 | `TelecomFlowApp.kt`（进程入口）、`AppGraph.kt`（手写装配）、`MainActivity.kt`（三页宿主） |
| `core/` | `Consts.kt`（常量唯一出处）、`TimeUtil.kt`（CN_ZONE / 静默期 / 凯撒）、`AppClock.kt`、`NetworkState.kt` |
| `net/` | `RequestBuilder.kt`、`TelecomApi.kt`、`ApiOutcome.kt`（分类器）、`NetworkMonitor.kt` |
| `data/` | `AuthStore`、`PayloadParser`、`FlowParser`、`FlowStore`、`ScheduleStateStore`、`SnapshotStore`、`DataStores`、`model/`、`serial/` |
| `worker/` | `RefreshGate`、`RefreshCoordinator`、`RefreshWorker`、`WorkEnqueuer`、`Backoff` |
| `alarm/` | `AlarmScheduler`、`AlarmReceiver`、`BootReceiver`、`ManualRefreshReceiver`、`ExactAlarmPermissionReceiver`、`ReceiverJobs` |
| `ui/` | `AppRoot`、`HomeScreen`、`ImportScreen`、`SettingsScreen`、`Format`、`SettingsIntents`、`Theme` |
| `notify/` | `RefreshNotifier`（接口 + `notifyAction`）、`OngoingNotifier` |
| `widget/` | `FlowWidget`、`FlowWidgetReceiver`、`WidgetRefreshCallback` |
| `plan/` | `PlanCalculator`（等级 / 日均 / 预测 / 文案） |
| `cache/` | `RawCache`（debug 原始响应旁路，受 `RAW_CACHE_ENABLED`） |

## 5. 必备环境

| 项 | 说明 |
|---|---|
| 构建工具链 | 本机**没有** `gradle` 命令。统一入口 `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android <task>`，它会自己 `source env.sh`（钉好 JDK 21 / `ANDROID_HOME=$ANDROID_TOOLCHAIN_HOME/sdk` / `GRADLE_USER_HOME`） |
| SDK | `$ANDROID_HOME/platforms` 需含 `android-37.2`（compileSdk 37 + minor 2；`android-37` 只是 37.0 软链，缺 37.2 会报 minCompileSdk 37.1） |
| 真机 | vivo `V2609A` / Android 17（SDK 37），USB 调试已开；`env.sh` 里的 `ANDROID_SERIAL` 可能是别的机器，命令里**显式 `-s <serial>`** |
| Python | `python3` ≥ 3.9（脚本纯标准库，不用 3.10+ 语法） |
| SDK 定位 | 一般无需 `android/local.properties`：`gw` 已导出 `ANDROID_HOME`/`ANDROID_SDK_ROOT`。只在绕过 `gw`（如 Android Studio 直开工程）时才写 `sdk.dir=$ANDROID_TOOLCHAIN_HOME/sdk`（该文件已 gitignore） |
| Kotlin 插件形态 | **AGP 9 内置 Kotlin**：`org.jetbrains.kotlin.android` 已不能再应用（捆上即报 `no longer required since AGP 9.0`），所以 catalog 里只剩 `org.jetbrains.kotlin.plugin.compose` / `...plugin.serialization` 两个编译器子插件需要版本，且**必须同版本** |

`gw` 的作用等价于：`source $ANDROID_TOOLCHAIN_HOME/env.sh && cd <repo>/android && ./gradlew <task>
--project-cache-dir <toolchain>/project-cache/telecom-flow`。

## 6. 5 分钟跑起来

### 6.1 构建 + 装到真机

```bash
# 1) 构建 debug APK
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleDebug

# 2) 确认设备
adb devices                      # 必须是 device 状态，不能是 unauthorized / offline

# 3) 安装（显式 -s，避免装到别的设备）
adb -s <serial> install -r <repo>/android/app/build/outputs/apk/debug/app-debug.apk

# 4) 启动
adb -s <serial> shell am start -n com.keke.telecomflow/.MainActivity
```

### 6.2 拿 token（电脑端，一次性）

```bash
# 服务密码路线：密码只从环境变量 / tools/.env / getpass 读，禁止命令行参数
export TELECOM_PHONE=<PHONE>
export TELECOM_PWD=<PASSWORD>       # 或写进 tools/.env（600）
python3 tools/get_token.py          # 写 tools/token_v2.json（600）并在终端打印同一份 JSON

# 政企号（客户密码不在自己手上）：短信验证码路线，分步执行
python3 tools/get_token.py --sms --status
```

### 6.3 导入（App 内唯一路径：手动粘贴）

1. App → 底部「导入」页 → 粘贴上一步终端打印的整份 JSON（不是文件路径）。
2. 点「导入」：校验 `v == 2`、必填字段齐全、`at` 是带 offset 的 ISO-8601；
   任一致命项失败整体拒绝，**不覆盖旧凭据**（旧文件逐字节不变）。
3. 成功显示「已导入号码」+ 可点「首页 → 立即刷新」。

### 6.4 验证链路

```bash
# 手动刷新后看日志（成功会写 lastSuccessAt 并刷新通知/组件）
adb -s <serial> logcat -s RefreshCoordinator:I RefreshWorker:I AlarmScheduler:W

# 看调度状态（debug 可 run-as）
adb -s <serial> shell "run-as com.keke.telecomflow sh -c 'ls -l files/datastore'"
adb -s <serial> shell "run-as com.keke.telecomflow sh -c 'cat files/datastore/schedule.preferences_pb'" \
  > /tmp/schedule.pb && python3 tools/pb_state.py /tmp/schedule.pb

# 看 alarm 是否真的排上（唯一外部真源）
adb -s <serial> shell dumpsys alarm | grep -A3 telecomflow

# 看常驻通知（只读活动通知段）
adb -s <serial> shell dumpsys notification --noredact | grep -A6 telecomflow
```

读到 `nextAlarmAt` 非空且 `dumpsys alarm` 有对应条目，说明调度链是活的。

## 7. 常用命令表

| 目的 | 命令 |
|---|---|
| 编译 debug | `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleDebug` |
| 全量单测 | `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks` |
| 单个测试类 | `... :app:testDebugUnitTest --rerun-tasks --tests "com.keke.telecomflow.gate.RefreshGateTest"` |
| 真实接口探针（默认跳过） | `REAL_PROBE=1 $ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --tests "*.RealApiProbeTest"` |
| 真机 instrumentation | `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:connectedDebugAndroidTest` |
| 打 releaseLike（取证用变体） | `... :app:assembleReleaseLike` |
| 打 release + 体积门禁 | `... :app:assembleRelease && tools/check_size.sh` |
| 取真实响应样本 | `python3 tools/fetch_sample.py`（脱敏后写 `tools/fixtures/`） |
| 解析 DataStore pb | `python3 tools/pb_state.py <pb 文件或目录> [--file schedule] [--field lastSuccessAt]` |
| 真机只读取证 | `tools/probe_device.sh --dry-run` 先看命令，再去掉 `--dry-run` |

## 8. 已知坑（每条都真实踩过）

| 坑 | 现象 | 正确做法 |
|---|---|---|
| 直接敲 `gradle` / `./gradlew` | `command not found` / JDK 版本报错 | 一律用 `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android <task>` |
| 首构建报错看不懂 | 见下方「首构建报错关键字」表 | 按表从上到下逐条排除，别先改依赖版本 |
| `connectedDebugAndroidTest --offline` 首次失败 | 缺 UTP 工件 `android-test-engine` / `test-result-proto:1.0.8` | 联网跑一次（去掉 `--offline`）把工件进缓存，之后可离线 |
| 跑完 instrumentation 后设备凭据没了 | App 被卸载重装，`datastore/auth.preferences_pb` 与 Keystore 一起清空 | 跑测试前记录「当前已导入」，跑完**重新粘贴导入**一次 |
| 自动化导入 token 不稳 | 设备输入法（WeType）把粘贴 JSON 的 `"` `:` 换成智能标点（`{"v":2` → `{"“V：2`）；`adb shell cmd clipboard` 在本机「No shell command implementation」 | 不要指望脚本化粘贴；人工导入，或改用 instrumentation 直调 `PayloadParser` + `AuthStore` 断言 |
| 设备序列号外泄 | 日志 / dumpsys 输出里带完整序列号 | 正文只留后 6 位脱敏；`*.log` / `logcat*.txt` 已 gitignore |
| `build/`、`evidence/`、`docs/shots/` 被误提交 | — | 三者均已在 `.gitignore`；`tools/token_v2.json`、`tools/.env` 同样不入库 |
| 把 `cacheDir/last_raw.json` 当成产品行为 | release 上找不到该文件就以为坏了 | 它是 **debug only** 的排障旁路（`RAW_CACHE_ENABLED=false` 于 release / releaseLike） |
| 以为通知关了就不刷新 | — | 通知开关只影响展示层；调度与小组件照常（`ScheduleState.notificationsEnabled` 不参与闸门） |

## 9. 下一步读什么

- 要改刷新/调度：[refresh-policy.md](refresh-policy.md) → `worker/RefreshGate.kt` / `worker/RefreshCoordinator.kt`
- 要改界面/文案：[ui-spec.md](ui-spec.md) → `ui/Format.kt` / `ui/HomeScreen.kt`
- 要动协议/解析：[protocol.md](protocol.md) → `net/RequestBuilder.kt` / `data/FlowParser.kt`
- 要跑验收/取证：[testing.md](testing.md)、[operations.md](operations.md)
- 交接前必读：[`../AGENTS.md`](../AGENTS.md)

### 8.1 首构建报错关键字（从上到下逐条排除）

| 报错关键字 | 原因 | 处理 |
|---|---|---|
| `Failed to find target with hash string 'android-37'` | 平台目录不在 `$ANDROID_HOME/platforms` | 核对 `platforms/` 有 `android-37.2`（`android-37` 只是 37.0 软链，缺 37.2 会报 minCompileSdk 37.1） |
| `SDK location not found` | `local.properties` 缺失或 `sdk.dir` 指错 | 写 `sdk.dir=$ANDROID_TOOLCHAIN_HOME/sdk`（该文件不入库） |
| `Unsupported class file major version` / `requires Java ...` | 没 `source env.sh`，用了系统 JDK | `source $ANDROID_TOOLCHAIN_HOME/env.sh` 后用 `gw`（JDK 21） |
| `compileSdk 37 requires AGP ...` | AGP 太旧 | 提升 catalog 的 `agp`；AGP 9.x 必须配 Gradle 9.8.0 |
| `Could not find androidx.glance:glance-appwidget` | catalog 版本写错或仓库未命中 | 确认 `google()` 在 `settings.gradle.kts` 内，核对该版本是否已发布 |
| `Unresolved reference: actionRunCallback` / `ActionCallback` | Glance 版本 < 1.0 或跨大版本 API 改名 | 升到约束允许的最新稳定线 |
| `gradlew: command not found` / `Permission denied` | wrapper 丢失或不可执行 | 重新生成 wrapper（`--gradle-version 9.8.0`）；`gw` 用 `sh ./gradlew` 调用，不依赖可执行位 |
| 构建卡在下载 | 无网络或代理 | `gradle-9.8.0-bin` 已在 `$GRADLE_USER_HOME/wrapper/dists` 缓存，可先加 `--offline` 验证配置 |

首构建通过判据：APK 产出存在、`adb install -r` 成功、冷启动进首页不崩。
