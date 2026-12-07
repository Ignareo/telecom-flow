# AGENTS.md —— 给 AI / 新接手者

本文件是**上手手册**，目标是：读完就能改代码，并且不踩契约。项目全貌见 [README.md](README.md)，
文档索引见 [docs/README.md](docs/README.md)，契约真源是 [PLAN.md](PLAN.md)。

## 0. commit 之前自检（原始约定，不可删）

1. 文档是否还有过时的、过程性的内容，请删除
2. 文档保持完备性，让后面的 AI 能快速理解项目并上手
3. 个人信息、敏感内容删除或 gitignore，密钥等重要信息放到 env 并设置权限，只允许用户编辑和查看值

## 1. 项目速览

自用 Android 电信套餐流量监控（原生 Kotlin / Compose / Glance）。定时拉取中国电信 `qryImportantData`，
展示剩余通用流量、流量包、通用语音、欠费、日均可用与月底预测；三处展示（首页 / 常驻通知 / 桌面小组件）。
登录在电脑端完成（`tools/get_token.py`），App 只消费导出的 token，手动粘贴导入后 Keystore AES-GCM 加密存储。

工程形态：`android/` 单模块 `:app`；`tools/` 电脑端脚本与 fixtures；契约 `PLAN.md`；
施工/取证细节以代码、`PLAN.md` 与 `docs/operations.md` 的命令为准，不另设施工文档。

## 2. 必读顺序（15 分钟）

1. 本文件（写域 + 不变量 + 检查清单）
2. [docs/onboarding.md](docs/onboarding.md)（命令与已知坑）
3. [docs/architecture.md](docs/architecture.md)（分层、四条数据流、关键类表）
4. 按任务选读：[docs/refresh-policy.md](docs/refresh-policy.md) / [docs/ui-spec.md](docs/ui-spec.md) /
   [docs/protocol.md](docs/protocol.md) / [docs/testing.md](docs/testing.md) / [docs/operations.md](docs/operations.md)
5. `PLAN.md` 里与你改动相关的章节（§5 协议 / §7 刷新 / §8 数据模型 / §9 显示 / §11 计算 / §15 断言 / §16 工程）

## 3. 命令入口（唯一）

本机**没有** `gradle` 命令，`./gradlew` 也不要直接敲：

```bash
# 所有 Gradle 操作统一走工具链入口（它自己 source env.sh，钉好 JDK 21 / ANDROID_HOME / GRADLE_USER_HOME）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android <task>

# 常用 task
:app:assembleDebug                      # 编译 debug
:app:testDebugUnitTest --rerun-tasks   # 全量单测
:app:testDebugUnitTest --tests "<FQCN>" # 单个测试类
:app:compileDebugAndroidTestKotlin      # 只编译 instrumentation
:app:connectedDebugAndroidTest          # 真机 instrumentation
:app:assembleReleaseLike                # 取证变体（debuggable=true、RAW_CACHE_ENABLED=false）
:app:assembleRelease                    # 发布产物（R8 + 资源裁剪；已签名，证书策略见 docs/operations.md §6.1）
tools/check_size.sh                     # 体积门禁：0 通过 / 1 超限 / 2 找不到 APK
```

设备侧：`adb -s <serial> install -r <apk>`、`adb -s <serial> shell "run-as com.keke.telecomflow sh -c '...'"`、
`python3 tools/pb_state.py <pb>`。`env.sh` 里的 `ANDROID_SERIAL` 可能指向别的设备，**一律显式 `-s`**。

## 4. 目录与写域

| 路径 | 归属 | 改动规则 |
|---|---|---|
| `android/app/src/main/java/com/keke/telecomflow/**` | 产品代码 | 跟随既有风格；不新增依赖；不改契约 |
| `android/app/src/test/**`、`androidTest/**` | 测试 | 断言落在**状态**上，不落在打印文案上 |
| `android/app/build.gradle.kts`、`gradle/libs.versions.toml` | 构建 | 改版本/依赖需说明体积影响 |
| `tools/**` | 电脑端脚本与 fixtures | fixtures 入库前必须脱敏 |
| `PLAN.md` | 契约真源 | 契约变更先改这里，再改代码与文档 |
| `docs/**`、`README.md`、`AGENTS.md` | 文档 | 与代码同步；不写绝对路径与真实凭据 |
| `evidence/`、`docs/shots/` | 本地证据 | gitignore，不入库 |

多人并行时只碰自己的写域；需要跨域先同步，不要"先改了再说"。

## 5. 关键不变量（踩了就返工）

1. **唯一出网点**：所有网络请求只能来自 `worker/RefreshCoordinator.runOnce()`。
   receiver / Worker / 组件 / 通知 / UI **禁止**直接调 `TelecomApi`。
2. **唯一闸门**：`worker/RefreshGate.shouldRun()` 是唯一判定点；分支顺序
   token → 离线 → 防抖 → MANUAL 放行 → 静默期 → 退避 → 最小间隔，**不可重排**。
   它是纯函数：不读写状态、不发请求。
3. **写序**：`Run` → 先写 `lastAttemptAt` → 直接 POST（中间不再过闸）；
   成功 → 先写 `ScheduleState.lastSuccessAt` → 后写 `FlowSummary.fetchedAt`。**禁止反向**。
4. **Skip 零写**：任何 `Skip` 都不改 `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt`。
   唯一例外是 `NEEDS_REIMPORT`（立即落 `needsReimport = true`）。
5. **30 秒防抖**对所有触发源一致；`MANUAL` 是唯一跳过静默期 / 最小间隔 / 退避的触发源。
6. **X201 不计数、不退避**：`failStreak` 不变、`nextEligibleAt` 置 null、`reimportPrompted` 只 false→true 一次。
7. **显示口径唯一实现** `ui/Format.kt`：数值与单位**留一个空格**、≥1GB 两位小数去尾零、<1GB 整数 MB、
   金额去尾零、`null` → `—`。首页 / 通知 / 小组件共用，禁止各算一套。
8. **计算口径唯一实现** `plan/PlanCalculator`（等级 / 日均 / 预测）与 `data/SnapshotStore.SnapshotRules`
   （快照 / 趋势）：UI 只消费结果，不重算偏差。
9. **`null` ≠ `0`**：接口没给的字段落 `null`，禁止 0 兜底；0 只在接口明确给 0 或 `flowList` 分支②
   （文案明确「超出」）时出现。
10. **原始响应不落库**：只有 `RAW_CACHE_ENABLED=true`（debug）写 `cacheDir/last_raw.json`；
    release / releaseLike 均为 `false`。
11. **无前台服务**：刷新靠 alarm + WorkManager，通知用 `NotificationManager` + `setOngoing(true)`。
12. **时钟只用注入**：生产代码除 `core/AppClock.kt` 外不得出现 `Instant.now()`。
13. **N 系列不变量**（PLAN §15.2 N1–N18）：「默认跳过 / 不修改 / 拒绝删除 / 保留原样」的规则，
    必须有执行前后的状态断言；断言不落在退出码或文案上。

## 6. 敏感信息规则

| 对象 | 规则 |
|---|---|
| 手机号 / 序列号 / UDID | 文档与代码里只出现占位符 `<PHONE>`；真机序列号只留后 6 位 |
| token | 只出现在 `tools/token_v2.json`（600，gitignore）与 `datastore/auth.preferences_pb`（密文）；文档用 `<TOKEN>` |
| 服务密码 | 只从环境变量 / `tools/.env` / `getpass` 读；禁止命令行参数、日志、仓库文件 |
| `.env` / `.jks` / `keystore.properties` | 必须 gitignore，权限 600 |
| fixtures | 入库前脱敏；自检 `grep -c "1[3-9][0-9]\{9\}" tools/fixtures/*.json` 必须为 0 |
| `evidence/`、`docs/shots/`、`*.log`、`logcat*.txt` | 不入库（可能含设备序列号 / 桌面浮窗） |
| 文档链接 | 不写本机绝对路径（家目录形式）；命令用 `$ANDROID_TOOLCHAIN_HOME`、`<repo>`、相对路径 |

## 7. 验证矩阵（改哪跑哪）

| 改动范围 | 必跑 |
|---|---|
| 闸门 / 退避 / 协调器 / Worker | `gate.RefreshGateTest`、`worker.CoordinatorFlowTest`、`worker.BackoffTest`、`worker.WorkEnqueuerPolicyTest` |
| alarm / 候选时刻 / 静默期 | `alarm.AlarmCandidateTest`，真机 `dumpsys alarm` 对账 |
| 解析 / payload / 模型 | `data.FlowParserTest`、`data.PayloadParserTest`、`data.FlowSummaryCompatTest` |
| 凭据 / 导入写序 / UA 校验 | `data.AuthStoreTest`、`data.PayloadParserTest`、`core.HttpHeaderTest`、`data.ScheduleStateStoreTest`、`ui.ImportScreenTest` |
| 快照 / 趋势 | `data.SnapshotStoreTest` |
| 计算 / 文案 / 格式化 | `plan.PlanCalculatorTest`、`ui.FormatTest` |
| 通知 / 设置跳转 | `notify.NotifyActionTest`、`ui.NotificationPromptTest` + 真机 `device.NotifyPermissionTest`、`device.SettingsEntryTest` |
| 缓存开关 | `cache.RawCacheTest`；releaseLike 真机 `run-as` 断言文件不存在（N6） |
| 构建 / 依赖 / 体积 | `assembleRelease` + `tools/check_size.sh`（阈值 6291456 字节） |
| 本机 / 今日口径 | `local.LocalUsageRulesTest`、`local.LocalUsageWindowTest`、`local.LocalDailyUsageTest`、`local.LocalUsageReconcileTest`、`local.TodayUsageRulesTest`、`local.TodayLocalGapRulesTest`、`data.LocalUsageStoreTest`、`data.LocalDailyUsageStoreTest`、`data.TodayLocalGapStoreTest`、`ui.LocalUsageCardStateTest`、`ui.TodayLocalUsageHolderTest`、`ui.TodayUsageCaptionTest`、`ui.TrendSeriesTest`、`widget.WidgetModelTest`、`worker.CoordinatorGapSamplingTest` |

提交前最小集：`$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks` 全绿，
且 `git status` 里没有 `build/`、`evidence/`、`token_v2.json`、`.env`。

## 8. 提交检查清单

- [ ] 改动只在写域内，`git diff --stat` 无越界文件
- [ ] 跑过最小验证集，结果可复查（命令 + 关键输出）
- [ ] 契约有变 → `PLAN.md` 与 `docs/` 同批更新
- [ ] 新增/修改的「跳过 / 拦截 / 不写入」规则有负向用例，断言落在状态上
- [ ] 无新增硬编码常量（进 `core/Consts.kt` 或 `ImportDefaults`）
- [ ] 无 `Instant.now()`（除 `core/AppClock.kt`）、无 UI 侧格式化、无 0 兜底
- [ ] 文档无敏感信息、无绝对路径、无过程性叙述
- [ ] 文档内相对链接可解析（新增文件必须被 docs/README.md 索引）

## 9. 常见坑

| 坑 | 处置 |
|---|---|
| `gradle` / `./gradlew` 直接跑报错 | 用 `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android <task>` |
| `connectedDebugAndroidTest --offline` 首次失败缺 UTP 工件 | 联网跑一次（`android-test-engine` / `test-result-proto:1.0.8` 进缓存），之后可离线 |
| instrumentation 后设备凭据消失 | 跑测试会卸载 App → 跑完重新粘贴导入 token |
| 自动化导入 token 不可靠 | 设备输入法智能标点会改 `"` `:`；`cmd clipboard` 在本机无实现；用人工导入或 instrumentation 直调 |
| 单测里 `android.util.Log` 报未实现 | `testOptions { unitTests.isReturnDefaultValues = true }` 必须保留 |
| `nextAlarmAt` 与 `dumpsys alarm` 偶尔不等 | 可能落在两次写之间的窗口；复跑一次，不以单次不一致判缺陷 |
| 把 15 分钟当准点门禁 | 非精确闹钟会被合并/延后；只验证链路完整与间隔分布 |
| 改完 UI 发现通知文案没变 | 显示口径在 `ui/Format.kt`，通知与组件已共用；改口径要同时改 `FormatTest` |

## 10. 文档地图

- 对外：[README.md](README.md)
- 索引与路线：[docs/README.md](docs/README.md)
- 上手：[docs/onboarding.md](docs/onboarding.md)｜架构：[docs/architecture.md](docs/architecture.md)
- 刷新：[docs/refresh-policy.md](docs/refresh-policy.md)｜界面：[docs/ui-spec.md](docs/ui-spec.md)
- 协议：[docs/protocol.md](docs/protocol.md)｜脚本：[docs/tools.md](docs/tools.md)
- 测试：[docs/testing.md](docs/testing.md)｜运维：[docs/operations.md](docs/operations.md)
- 契约：[PLAN.md](PLAN.md)
