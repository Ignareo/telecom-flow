# testing：测试矩阵、命令与负向断言

本文只讲"怎么证明它是对的"。契约条文（S1–S17 / N1–N18 全表）在 `PLAN.md` §7.5 与 §15.2，
本文给**摘要 + 指针**；改刷新链或解析层前，先读对应断言原文。

## 1. 测试矩阵

| 层 | 内容 | 入口 | 是否需要设备/网络 |
|---|---|---|---|
| JVM 单测 | 闸门、退避、协调器写序、解析、快照、计算、格式化、缓存、入队策略、候选时刻 | `:app:testDebugUnitTest` | 否 |
| 真实链路探针 | 用真实 token 打一次生产接口，断言首页格式化口径 | `REAL_PROBE=1 ... --tests "*.RealApiProbeTest"` | 是（token + 网络），**默认 skip** |
| 真机 instrumentation | 通知开关、设置页跳转 Intent、手动刷新共用 unique 链 | `:app:connectedDebugAndroidTest` | 是 |
| Release 负向 | `RAW_CACHE_ENABLED=false`、`allowBackup=false`、R8 后序列化存活、体积门禁 | `assembleRelease` / `assembleReleaseLike` + `tools/check_size.sh` | 否 |
| 人工真机验收 | alarm 间隔分布、Doze、静默期零出网、重启恢复 | [operations.md](operations.md) 的取证命令 | 是 |

用例数量会随修复增长，**不写死数字**：以 `gw` 输出的 `tests/failures/skipped` 为准
（唯一 skip 是受 `REAL_PROBE` 门控的探针，属正常；具体数字以实际输出为准）。

## 2. 命令

```bash
# 全量单测（唯一可信来源）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks

# 单个类 / 单个方法
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks \
  --tests "com.keke.telecomflow.gate.RefreshGateTest"
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks \
  --tests "com.keke.telecomflow.gate.RefreshGateTest.quietHours_blocksScheduled_allowsManual"

# 编译 androidTest（不连设备也能先确认编译通过）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:compileDebugAndroidTestKotlin --offline

# 真机 instrumentation（ManualAppendTest / NotifyPermissionTest / SettingsEntryTest）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:connectedDebugAndroidTest

# 真实链路探针
REAL_PROBE=1 $ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks \
  --tests "com.keke.telecomflow.data.RealApiProbeTest"

# release 变体 + 体积门禁
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleRelease
tools/check_size.sh            # 退出码 0 通过 / 1 超限 / 2 找不到 APK
```

看测试报告：

- 单测 XML：`android/app/build/test-results/testDebugUnitTest/TEST-*.xml`
- instrument 结果：`android/app/build/outputs/androidTest-results/connected/**`
- 体积：`tools/check_size.sh` 直接打印字节数与 MiB

## 3. 离线注意事项

| 现象 | 原因 | 处置 |
|---|---|---|
| `connectedDebugAndroidTest --offline` 首次失败，报缺 UTP 工件 | 首次跑 instrumentation 需要从 Maven 取 `android-test-engine` / `test-result-proto:1.0.8` 等 UTP 依赖 | **联网跑一次**（去掉 `--offline`）把这些工件进 Gradle 缓存，之后可离线 |
| `--offline` 下依赖解析失败 | 本地缓存缺其它工件 | 同上：先联网跑一次同 task |
| 探针一直 skip | 没设 `REAL_PROBE=1` 或没有可用 token | 这是设计行为（`assumeTrue` 门控），不是失败 |

调试构建时优先 `--offline`（快且稳定），只在首次 instrumentation 或改依赖时才联网。

## 4. 单测覆盖地图（按文件，便于定位回归）

| 测试类 | 覆盖 |
|---|---|
| `core.ShiftTest` | 凯撒 +2 编码/解码、长度、8 个 `2`、空串 |
| `core.TimestampTest` | 14 位 `yyyyMMddHHmm00`、秒位恒 0、CN 时区固定 +08:00 |
| `core.HttpHeaderTest` | UA 可见 ASCII（11 例）：`0x20–0x7E` 边界、控制符 / 制表 / 非 ASCII 拒绝、`sanitize` 回落、默认 UA 自身合法、真实 `query()` 非法 UA 不抛穿透 |
| `gate.RefreshGateTest` | 闸门 6 个 Reason 全覆盖、顺序、纯函数不写状态、首装 null、时钟回拨、MANUAL 例外 |
| `worker.BackoffTest` | 1×/2×/4× 上限、`onSuccess` 清退避、X201 不计数并退出退避 |
| `worker.CoordinatorFlowTest` | 初判 vs 权威判定、Skip 零写、写序（attempt→POST→success→summary）、快照与组件顺序、X201 只提示一次；**重排单点**：Run / Skip / API 抛异常都恰好重排一次，接收器两段预算 ≤ `goAsync` 边界 |
| `worker.WorkEnqueuerPolicyTest` | `MANUAL`=APPEND_OR_REPLACE、其余 KEEP、unique 名、periodic 15 分钟下限、trigger 往返 |
| `alarm.AlarmCandidateTest` | 候选时刻取更晚门槛、静默期推到 07:00、`MIN_ALARM_LEAD` 下界 |
| `data.FlowParserTest` | 四分支、字符串数值、空串≠0、缺节点 null、语音通用/专用、欠费回落 |
| `data.PayloadParserTest` | `v` 缺失/非 2/字符串、必填缺失、`at` 无 offset、可选字段回落、`importId` 每次新值；`userAgent` 非法（换行 / 制表 / 控制符 / 非 ASCII / 空串）回落默认值并带 warning |
| `data.ScheduleStateStoreTest` | 启动恢复幂等、`markAuthCorrupted`、同/新 `importId` 行为、字段往返；`onCredentialImported()` 失效进程内标志后 `load()` 不再短路、`notificationPermissionAsked` 往返 |
| `data.AuthStoreTest` | 密文结构损坏（12 例）：AES-GCM 打包/解包逐字节往返、空 IV / 截断密文 / 非法 Base64 → `read()` 返回 null 且清凭据 + `needsReimport`（N7 后台分支）；密文键被写成 `ByteArray`（`byteArrayPreferencesKey` 同名键）→ 捕获 `ClassCastException` 走同一损坏恢复、清键后不重复回调 |
| `data.SnapshotStoreTest` | first-of-day 不可变、跨月清空、套餐变更、31 条上限、趋势判定；`SnapshotUpdate.Unchanged` 时不改键值（`daily.preferences_pb` 字节逐字节不变、内存缓冲仍是原值） |
| `data.FlowSummaryCompatTest` | 旧 JSON（缺新字段）解码为 null、新字段往返 |
| `plan.PlanCalculatorTest` | 等级优先级、阈值边界、`total` null/0 分流、预测分支、文案用 v1.5 口径；`ForecastState.Exhausted` 优先于日期类分支、判定顺序 |
| `ui.FormatTest` | GB/MB 边界、0 → `0GB`、null → `—`、金额去尾零、分钟无空格、陈旧度桶、`pctText` / `signedPctText` / `smsText` / `detailLine` |
| `ui.NotificationPromptTest` | 权限门矩阵（6 例）：五条件全满足才请求；状态未加载 / 无成功数据 / 已授权 / 开关关 / 已问过 → 一律不请求 |
| `ui.ImportScreenTest` | 剪贴板安全清理（3 例）：`SecurityException` / 运行时异常 / 系统服务不可用都不覆盖「导入成功」文案 |
| `cache.RawCacheTest` | 禁用/空串不写、覆盖写、不可写不抛且无 `.tmp` 残留 |
| `notify.NotifyActionTest` | 通知三态（关 / 开且有权限 / 开但被拒）；`cancelIdsFor` 撤销 id：`SHOW` → 只撤 `1002`，`CANCEL` / 权限被拒 → 撤 `1001` + `1002` |
| `net.ConnectivityDispatcherTest` | 回连抖动只请求一次、异常不卡死在途标志 |
| `data.RealApiProbeTest` | 真实响应 → 与首页格式化一致（默认 skip） |
| `local.LocalUsageRulesTest` / `local.LocalUsageWindowTest` / `local.LocalUsageReconcileTest` / `local.LocalDailyUsageTest` | 本机窗口与覆盖度、写判定（`Recorded`/`Kept`）、对账差值、逐日聚合（N14/N16） |
| `data.LocalUsageStoreTest` / `data.LocalDailyUsageStoreTest` | `local_usage_v1` / `local_usage_daily_v1` 落盘：`Kept` 字节不变、损坏按 null（N14/N16） |
| `local.TodayUsageRulesTest` / `ui.TodayUsageCaptionTest` / `ui.TodayLocalUsageHolderTest` | 今日已用四级降级链、口径文案、静默期探针（超时 / 节流 / 取消 / stale 覆盖） |
| `local.TodayLocalGapRulesTest` / `data.TodayLocalGapStoreTest` / `worker.CoordinatorGapSamplingTest` | 补量段 `local_today_gap_v1`：`matchesDay`/`decide`、字节级零写、Skip/失败分支不采样（N18） |
| `ui.LocalUsageCardStateTest` / `ui.TrendSeriesTest` / `widget.WidgetModelTest` | 本机卡片状态映射、折线窗口与命中、组件模型口径 |

真机 instrumentation：

| 类 | 断言 |
|---|---|
| `device.ManualAppendTest` | 两次 `MANUAL` 入队共用一个 unique 链（前后 id 差集） |
| `device.NotifyPermissionTest` | 通知开关关 → `cancel` 且不发通知；`notifyAction` 跟随真实权限状态 |
| `device.SettingsEntryTest` | 精确闹钟 Intent 带 `package:` Uri、通知设置页带 `EXTRA_APP_PACKAGE`、白名单走系统列表页（**不静默申请**）、回落应用详情页可解析 |

## 5. 负向断言清单（摘要 + 指针）

原则：**"没变"必须用执行前后的目标状态证明**，退出码与打印文案不算证据；
状态读取统一走 `run-as` + `tools/pb_state.py`；整文件 sha256 比对**只用于 N8 的 auth**。

### 5.1 运行状态矩阵 S1–S17（`PLAN.md` §7.5 全表）

| 编号 | 一句话 | 主要证据 |
|---|---|---|
| S1 | 通知开 → 建常驻通知 + 「刷新」action，且 MANUAL 在防抖窗外可越过最小间隔执行 | 活动通知段 + 请求计数 |
| S2 | 通知关 → 不建/取消通知，定时刷新与组件继续 | `dumpsys notification` 活动段 + 调度记录 |
| S3 | 静默期内定时类 Skip、MANUAL 放行 | 单测注入 00:30 + `lastAttemptAt` 不变 |
| S4 | 静默期外按间隔刷新；改间隔 periodic 用 `UPDATE` 重排 | `dumpsys alarm` 触发记录 |
| S5 | 离线 → `Skip(OFFLINE)`，`failStreak`/三个时间字段不变 | `schedule.preferences_pb` 字段解析前后对比 |
| S6 | X201 → 停止本周期重试、只提示一次、不退避 | `failStreak` 不变、`nextEligibleAt` 变 null、`reimportPrompted` false→true 一次 |
| S7 | 电池白名单有无 → 间隔差异但功能不中断 | 间隔分布 + 不崩溃 |
| S8 | 前台/后台/深睡 → 只有后台依赖 alarm/periodic，无自建服务 | `dumpsys activity services` 无条目 |
| S9 | 总量 `0` 与 `null` 都不做除法、不画环 | 两种输入无 `NaN`/`Infinity`，原值可区分 |
| S10 | 通知权限允许/拒绝 | 无崩溃 + 降级提示 |
| S11 | 首装三个时间字段为 null 不参与时间运算 | 首刷前后 `schedule.preferences_pb` 可解析 |
| S12 | 未知字段落 null 不写 0，公式输入不齐则不算 | UI「—」+ 存储为 null |
| S13 | 精确闹钟未授权/被撤销 → 回落，链不断 | `nextAlarmAt` 非空且与 `dumpsys alarm` 对应 |
| S14 | 进程死亡后回连不承诺即时补刷 | 恢复网络后无立即出网记录 |
| S15 | 在途任务保留原 trigger；MANUAL 追加入链尾并再过闸 | 在途不中断 + 是否多一次 POST |
| S16 | 无效导入原子拒绝 | `auth.preferences_pb` sha256 前后一致 |
| S17 | 早触发 ≤5s 不判 TOO_SOON；回拨不锁死；重排 ≥30s | 单测三例 + `dumpsys alarm` 单条 |

### 5.2 契约加固项断言（凭据 / 导入 / 权限 / UA / 通知 / 重排 / 快照）

| 契约项 | 断言（落在状态上） | 对应测试 |
|---|---|---|
| 凭据损坏 | 坏密文 / 截断 / 非法 Base64 → `AuthStore.read()` 返回 null、auth 文件被清、`needsReimport = true`、`failStreak = 0`，不崩溃（N7） | `data.AuthStoreTest` |
| 导入写序 | 三步（auth → schedule 复位 + `acknowledgedImportId` → 重排）在 `NonCancellable` 中完成；写序中断后 `load()` 仍以新 `importId` 复位 | `data.ScheduleStateStoreTest`、`data.PayloadParserTest` |
| 权限门 | 五条件全部成立才请求；申请前先置 `notificationPermissionAsked`（会话内内存标志立即生效、异步落盘，跨进程去重读持久化字段而非 `rememberSaveable`） | `ui.NotificationPromptTest` |
| UA 校验 | 非法 `userAgent` 导入时回落默认值；旧凭据非法值在请求构造时同样回落，异常不穿透 `TelecomApi.query()` | `core.HttpHeaderTest`、`data.PayloadParserTest` |
| 通知撤销 | `SHOW` 只撤 `1002`；`CANCEL` / 权限被拒撤 `1001` + `1002` | `notify.NotifyActionTest` |
| 重排单点 | 一次 `runOnce()` 恰好一次 `set*`；`Run` / 各 `Skip` / API 抛异常三条路径都覆盖；`RefreshWorker` 不重复重排；`RECEIVER_BUDGET_MS + RESCHEDULE_BUDGET_MS ≤ 10 000` | `worker.CoordinatorFlowTest` |
| 快照零写 | `SnapshotUpdate.Unchanged` 不改键值（文件字节逐字节不变、缓冲原值保留）；不把"字节未变"推广成"任何路径都零磁盘写" | `data.SnapshotStoreTest` |

### 5.3 负向断言 N1–N18（`PLAN.md` §15.2 全表）

| 编号 | 断言（要点） |
|---|---|
| N1 | 静默期 00:00–07:00 内定时类**零**出站请求，`lastAttemptAt` 不因这类触发推进（MANUAL 例外） |
| N2 | 通知开关关闭时**不创建**常驻通知、**不启动**前台服务，但定时刷新与小组件继续 |
| N3 | Gate 执行**前**已离线时零请求，`failStreak`/`lastAttemptAt`/`lastSuccessAt`/`nextEligibleAt` 四字段不变 |
| N4 | X201 停止本周期重试、只发一次重导入入口、**不进入**退避，并退出已有退避窗口 |
| N5 | `commonTotalKb` 为 `null` 与 `0` 都不做除法、无崩溃；派生字段「—」；原值分别为「—」与 `0` |
| N6 | 原始 JSON **不写入** DataStore 主对象；且只在 `RAW_CACHE_ENABLED=true`（debug）写 `cacheDir/last_raw.json` |
| N7 | `allowBackup=false` 时备份/迁移不含凭据；Keystore 解密失败不崩溃，走清凭据 + 重导入 |
| N8 | 无效导入（`v` 非整数/≠2、必填缺失、`at` 非法）不覆盖旧凭据、不生成 `importId`、不写任何文件 |
| N9 | 任何 `Skip` 都不更新 `lastAttemptAt`，但 `nextAlarmAt` 必须有效且 alarm 链不断（含 BOOT 在 Skip 下也重建） |
| N10 | 未知字段落 `null` 不被写成 0；0 与 null 在 UI/公式中表现不同；分支② 的推导零不得扩散到缺节点场景 |
| N11 | `SCHEDULED` 早触发 ≤5s 不判 `TOO_SOON`；重排 `nextAlarmAt - now >= 30s`；回拨不锁死；alarm 无重复条目 |
| N12 | 启动恢复**不依赖** Activity：只走后台路径仍完成复位并写 `acknowledgedImportId` |
| N13 | 超量优先级：`used=1000/balance=0/over=500` → 已超量；`over=0` 不得判「已超量」 |
| N14 | 未授予「使用情况访问」或本机读数不可信时**零写**本机键，界面不出现 `0 GB` |
| N15 | 本机采样失败不改 `RunReport.Success` 与成功路径写序；`Skip`/`X201`/`HttpError` 不采样不写 |
| N16 | 跨月**不重用**上月本机值、不写 0、不删除旧键 |
| N17 | 覆盖不足不宣称整月：同时给出「实际可读时长」与「本月已过时长」 |
| N18 | 今日已用补量段（`local_today_gap_v1`）的四条拦截规则都零写：读数不可信 / 窗口跨开机点 / 同日同端点已有值 / `Skip`·`X201`·`HttpError`·`ParseError` 分支不采样；首页静默期探针无写入者 |

N14–N18 的可跑入口（改本机 / 今日口径时必跑）：`local.LocalUsageRulesTest`（N14/N16）、`data.LocalUsageStoreTest`（N14/N16 落盘字节）、`worker.CoordinatorFlowTest`（N15 写序）、`local.TodayLocalGapRulesTest`（N18 四条拦截）、`data.TodayLocalGapStoreTest`（N18 字节级零写）、`worker.CoordinatorGapSamplingTest`（N18 的 Skip / 失败分支不采样）、`ui.TodayLocalUsageHolderTest` 与 `ui.TodayUsageRulesTest` / `ui.TodayUsageCaptionTest`（今日口径四级降级链）。


写测试时的三条硬要求：

1. 每条 Skip 规则至少一条**负向**用例：触发条件成立 + 断言目标状态不变（不是只断言返回值）。
2. 「不写 0」类断言要检查**存储**里是 null 或键缺失，字面 `0` 视为失败。
3. 时间相关用例一律注入 `AppClock` 固定时刻，不依赖系统时间。

## 6. 新增测试接入矩阵

写新测试时照这张表落位，别另起目录或另造断言风格。

| 判定 | 放这里 | 说明 |
|---|---|---|
| 纯逻辑（闸门、退避、解析、快照规则、计算、格式化、缓存） | `android/app/src/test/java/com/keke/telecomflow/<area>/<Name>Test.kt` | JVM 单测，毫秒级；`<area>` 与主源码包一一对应（`gate/` 对 `worker/`、`ui/` 对 `ui/` …） |
| 需要真设备（权限、通知、Intent 可解析性、WorkManager unique 链） | `android/app/src/androidTest/java/com/keke/telecomflow/device/<Name>Test.kt` | 真机 instrumentation；跑一次会卸载重装 App（凭据清空，见 [operations.md](operations.md) §4 前置说明） |
| 真实链路 | `data/RealApiProbeTest`（已有） | 必须 `assumeTrue(... REAL_PROBE == "1")` 门控，默认 skip，**不要**把它变成默认必跑 |

**命名**：类名以 `Test` 结尾；方法用「场景_期望」下划线式（仓库既有风格，如
`quietHours_blocksScheduled_allowsManual`、`x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt`）。
方法名要能当验收说明读，别写 `test1`。

**断言要求**（三条硬门）：

1. **断言落在状态上**：`Verdict` / `RunReport` 对象、DataStore 字段前后对比、目标文件是否存在、
   `auth.preferences_pb` 的 sha256。禁止用打印文案、日志或退出码当证据。
2. **每条跳过 / 拦截 / 不写入规则至少一条负向用例**：触发条件成立，且断言目标状态**确实没变**
   （对应 N1–N18 里最接近的一条，在测试注释里写明编号）。
3. **时间必须注入**：用 `AppClock` 固定时刻（`now = ...`），不得读系统时钟；
   金额用字符串 / 整数分，不用 `Double`；`null` 与 `0` 必须分别断言，不能互相代用。

instrumentation 额外要求：用 `assertTrue` / `assertEquals` 等 JUnit 断言语义，**禁止裸 `assert(...)`**
（在 Android 上默认可被关闭，等于没断言）。

**跑法**：

```bash
# 新增 JVM 单测后（先单类，再全量）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks   --tests "com.keke.telecomflow.gate.RefreshGateTest"
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks

# 新增 instrumentation 后（先确认能编译，再上真机）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:compileDebugAndroidTestKotlin --offline
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:connectedDebugAndroidTest
```

**结果位置**：单测 `android/app/build/test-results/testDebugUnitTest/TEST-*.xml`；
instrumentation `android/app/build/outputs/androidTest-results/connected/**`；
HTML 报告 `android/app/build/reports/tests/testDebugUnitTest/index.html`。`build/` 已 gitignore。

**接入收尾（同一批改完）**：

- 新测试类登记到本文 §4「单测覆盖地图」与 [`../AGENTS.md`](../AGENTS.md) §7「验证矩阵」，
  否则下一个人不知道该跑它。
- 复核命令与输出留在**本地 `evidence/`（不入库）**，正文与提交只写命令与结论。
- 用例数量不写死：只写命令，数字以 `gw` 实际输出为准。

## 7. 证据规范

- 过程性复核报告放**本地 `evidence/`（不入库）**；正文与提交不引用其路径。
- 真机取证一律以 `dumpsys` / UID 流量 / 持久化状态文件为准，`logcat` 仅辅助。
- 截图含桌面/其它 App 浮窗，放 `docs/shots/`（已 gitignore），不入库。
- 状态文件读取：

```bash
adb -s <serial> shell "run-as com.keke.telecomflow sh -c 'cat files/datastore/schedule.preferences_pb'" \
  > /tmp/schedule.pb
python3 tools/pb_state.py /tmp/schedule.pb
```

- 序列号只留后 6 位；任何日志/回执不写完整序列号。

## 8. 常见失败与判定（环境问题 vs 真缺陷）

| 现象 | 先判定 | 结论 |
|---|---|---|
| `connectedDebugAndroidTest` 报依赖下载失败 | 是否 `--offline` 首次跑 | **环境**：联网跑一次 |
| instrumentation 后 App 凭据消失 | App 被重装（instrumentation 会卸载） | **环境**：重新导入 token，不是数据丢失 bug |
| 单测报 `android.util.Log` 未实现 | `unitTests.isReturnDefaultValues` 是否被改 | **配置**：`app/build.gradle.kts` 里必须为 `true` |
| 单测偶尔因时间失败 | 是否用了 `Instant.now()` | **缺陷**：生产代码只允许 `core/AppClock`，测试注入固定时钟 |
| `check_size.sh` 退出 2 | APK 是否存在 | **环境**：先 `assembleRelease` |
| 真机间隔远大于 15 分钟 | `dumpsys alarm` 是否有条目、是否 Doze/被冻结 | 非精确闹钟 + 厂商冻结的**预期行为**；链断才是缺陷 |
| X201 后一直不恢复 | 是否重新导入过、`needsReimport` 是否清零 | 未导入 = 预期；导入后仍不恢复 = 缺陷（查启动恢复） |
| widgets 不刷新 | 是否 `updateAll()` 被调用、进程是否装配完成 | 断网保留上次值属预期；有数据不刷新才是缺陷 |
