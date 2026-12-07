# architecture：分层、数据流与存储

本文件描述**代码怎么组织**。刷新策略的逐条规则见 [refresh-policy.md](refresh-policy.md)，
协议细节见 [protocol.md](protocol.md)，显示与计算口径见 [ui-spec.md](ui-spec.md)。

事实源：`android/app/src/main/java/com/keke/telecomflow/**`（本文所有类名与路径均可在该目录核对）。

## 1. 分层与依赖方向

```
ui/        notify/      widget/        展示层（只读缓存，不出网）
         plan/                          计算层（纯函数，无副作用）
worker/    alarm/                       调度层（唯一出网点 / 唯一 alarm 出口）
net/       cache/                      网络层（构建请求 / 分类响应 / 原始响应旁路）
data/                                  数据层（DataStore、Keystore、解析、模型）
core/                                  基础设施（常量、时间、时钟、网络快照）
```

依赖规则：

- 展示层 → 计算层 / 数据层；**展示层永远不调 `net/`**。
- 调度层 → 网络层 / 数据层；调度层是唯一允许"出网"的层。
- 数据层不反向依赖 `worker/`；**唯一例外**：`net/NetworkMonitor.kt` 调
  `RefreshCoordinator.request(Trigger.CONNECTIVITY)`——只做触发，不读调度状态。
- `core/` 是叶子，谁都能依赖它，它不依赖业务。

## 2. 四条数据流

### 2.1 刷新链（触发 → 闸门 → 出网 → 落盘）

```
AlarmReceiver / BootReceiver / ManualRefreshReceiver / NetworkMonitor / MainActivity / WorkManager periodic
        │  全部经 RefreshCoordinator.request(trigger)
        ▼
RefreshGate.shouldRun(now, ScheduleState, trigger, online, hasToken)   ← 唯一判定点（初判）
        │ Skip → RequestOutcome.Skipped(reason)（只对 NEEDS_REIMPORT 落盘）
        ▼ Run
WorkEnqueuer.enqueueOnce(trigger)  → unique work "refresh-once"（MANUAL 用 APPEND_OR_REPLACE，其余 KEEP）
        ▼
RefreshWorker.doWork()  → 读 input trigger（未知/缺失按 SCHEDULED）→ RefreshCoordinator.runOnce(trigger)
        ▼
runOnce：重读最新 AuthCredential + ScheduleState → 以自身 trigger 再过一次 shouldRun（权威判定）
        ▼ Run
ScheduleStateStore.update { lastAttemptAt = now }  → 直接 POST（中间不再过闸）
        ▼
OkHttpTelecomApi.query() → ApiClassifier.classify() → Success / AuthX201 / AuthX110 / HttpError / ParseError
        ▼ Success
FlowParser.parse() → ScheduleState.lastSuccessAt（先）→ FlowStore.write(fetchedAt 后) → SnapshotStore.record
        │            → LocalUsageSampler.sample(now) → LocalUsageStore.record（纯本地，异常吞掉）
        │            → OngoingNotifier.update() → WidgetUpdater.updateAll()
        ▼ 收尾（runOnce 的 finally：Run / 各 Skip / 异常都走）
AlarmScheduler.scheduleQuietly() → nextAlarmCandidate(now, state) → setAndAllowWhileIdle / setExact... → 写 nextAlarmAt
```

重排**唯一收口点**是 `RefreshCoordinator.runOnce()` 的 `finally`；`RefreshWorker` 只转发结果、不再重排，
每轮 Work 恰好一次 `set*`、一次 `nextAlarmAt` 落盘。

两条**不可调换**的写序：

1. `lastAttemptAt` 必须在 POST **之前**写入，且写完直接 POST（否则会被自己的 30 秒防抖锁死）。
2. 成功时先写 `ScheduleState.lastSuccessAt`（调度真源），后写 `FlowSummary.fetchedAt`（UI 镜像）。
   允许 UI 短暂滞后，禁止反向。

### 2.2 计算与显示链（缓存 → 派生 → 三处展示）

```
FlowStore（datastore/flow.preferences_pb，单 JSON 值）
   ├─▶ ui/HomeScreen.kt：compose collect FlowStore.summary
   │        ├─ display: commonBalanceKb.flowText()（ui/Format.kt 唯一格式化）
   │        ├─ ring: commonUsedKb / commonTotalKb（total null 或 0 → 不画环）
   │        └─ status: PlanStatus.evaluate() → PlanCalculator.statusLabel/statusColorArgb
   ├─▶ notify/OngoingNotifier.kt："剩余通用流量 x" + "上次更新：xx 分钟前"
   └─▶ widget/FlowWidget.kt：同两个字段（不读 ScheduleState）
```

`plan/PlanCalculator` 与 `data/SnapshotStore`（`SnapshotRules` 纯函数）只做计算：
UI 只消费结果，**禁止在 Composable 里重算偏差、日均或预测**。
`FlowSummary` 的 `commonTotalKb` / `totalAmountTotalKb` 是计算属性（不落盘，输入不齐为 `null`）。

### 2.3 登录与导入链（电脑端 → 粘贴 → 加密落盘）

```
tools/get_token.py（电脑端）
   ├─ 服务密码路线 / 短信验证码路线 → 登录接口（RSA + 凯撒）
   ├─ 写 tools/token_v2.json（600）
   └─ 终端打印同一份 JSON（用户手动复制）
        ▼ 粘贴到 ui/ImportScreen.kt
PayloadParser.parse(text, now) → ImportResult.Ok(credential, warnings) / Rejected(reason, field, message)
        ▼ Ok
AppGraph.importCredential()（NonCancellable，页面退出 / 切 Tab 不中断写序）
  ① AuthStore.write(credential)                  → datastore/auth.preferences_pb（Keystore AES-GCM 密文）
  ② ScheduleStateStore.onCredentialImported(importId) → 失效进程内恢复标志 → resetAfterImport（清 needsReimport/reimportPrompted/failStreak/nextEligibleAt）→ 写 acknowledgedImportId → 置真
  ③ AlarmScheduler.scheduleQuietly()             → 立即重算下一次 alarm
clearClipboardIfEquals(context, text)           → 仅当剪贴板内容与刚导入的 JSON 全等才清空
```

这是**唯一**导入路径（无扫码、无深链、无剪贴板自动读取）。三步**跨 DataStore 非原子**（不引入跨库事务），
由启动恢复兜底（见 §4.1）。

### 2.4 本机用量链（nsm → 快照 → 首页 / 设置页，零出网）

```
NetworkStatsManager.querySummaryForDevice(TYPE_MOBILE, null, windowStart, windowEnd)
   ├─ rx+tx / 1024 → usedKb（双卡合并，与账单同口径）
   └─ queryDetails → 只取最早桶起点 as coveredFrom（不落任何桶明细）
        ▼
NsmLocalUsageSampler.sample(now)          ← now 来自 AppClock；Dispatchers.IO + 8s 超时
   ├─ 无 GET_USAGE_STATS appop → NO_USAGE_ACCESS（不调 nsm）
   ├─ SecurityException → NO_USAGE_ACCESS（撤销竞态）；服务缺失 → UNSUPPORTED；其余 → ERROR
   └─ LocalUsageWindow.coverage() → coverageHours / lostHours（窗口被开机完整覆盖才允许 0）
        ▼
LocalUsageRules.decide() → Recorded / Kept（Kept = 零写，不擦旧值、不写 0）
        ▼
LocalUsageStore（daily.preferences_pb 的 local_usage_v1 键）
   ├─▶ ui/HomeScreen.kt：LocalUsageCardStateMapper（纯函数）→ LocalUsageCard
   │        ├─ 主数值 usedKb.flowText() + 覆盖 coverageText() + 采样 agoText()
   │        └─ 差值签名：LocalUsageReconcile.reconcile()（UI 不重算）
   └─▶ ui/SettingsScreen.kt「数据源」诊断区（授权 / 采样 / 窗口 / 覆盖 / 状态）
```

这段链路**不触碰** `net/`，也不产生任何触发源：采样只挂在 `RefreshCoordinator` 成功路径的第 ④ 步，
失败不改变 `RunReport`；`Skip` / `X201` / `HttpError` / `ParseError` 分支不采样。通知与小组件**不消费**本机值。

## 3. 关键类与职责

| 类 / 文件（`android/app/src/main/java/com/keke/telecomflow/`） | 职责 | 不变量 |
|---|---|---|
| `TelecomFlowApp.kt` | 进程入口：建 `AppGraph`；IO 协程跑 `recoverIfNeeded()` + `ensurePeriodic()` + 注册回连 | 主线程不做 I/O |
| `AppGraph.kt` | 手写装配：DataStore / Store / Api / Scheduler / Coordinator / Notifier / WidgetUpdater | 全部单例一处装配；设置写点 `applyInterval` / `setQuietHours` / `setNotifications` / `setExactAlarm` |
| `MainActivity.kt` | edge-to-edge 宿主；`POST_NOTIFICATIONS` 仅前台申请；冷启动只补刷不顺延 alarm | 不直接发请求 |
| `core/Consts.kt` | 常量唯一出处（防抖 30s、skew 5s、minLead 30s、快照 31、门禁 6291456 等） | 数值改动只改这里 |
| `core/TimeUtil.kt` | `CN_ZONE`、`shift()`（凯撒）、`isQuietHours()`、`nextQuietEnd()` | 时区固定 `Asia/Shanghai`，不跟设备时区 |
| `core/AppClock.kt` | 时钟唯一注入点：`AppClock` 接口 + `SystemAppClock`（生产） | **全仓唯一允许出现 `Instant.now()` 的文件**；其余生产代码只用注入时钟 |
| `net/RequestBuilder.kt` | 纯函数构造请求体与 `timestamp()` | 请求体只读 `AuthCredential`，不出现运行期硬编码常量 |
| `net/TelecomApi.kt` | OkHttp 调用（超时 10/15/10/30s，`retryOnConnectionFailure=false`）+ `RawCache.save` | 必须域名访问（SNI），不 IP 直连 |
| `net/ApiOutcome.kt` | `ApiClassifier.classify(httpCode, body)` → 5 种 `ApiOutcome` | X201/X110 优先于 resultCode 判定 |
| `net/NetworkMonitor.kt` | `ConnectivityDispatcher`：回连抖动合并 + `CONNECTIVITY` 触发 | 只做触发，不读调度状态 |
| `data/model/Models.kt` | `AuthCredential` / `FlowSummary` / `FlowItem` / `DailySnapshot` / `ScheduleState` / `RequestConsts` + `resetAfter*` | 未返回字段落 `null`，禁止 0 兜底 |
| `data/serial/*` | `Instant`/`LocalDate`/`Duration` 的 `KSerializer`；全局 `AppJson` | 不引入 `kotlinx-datetime` |
| `data/AuthStore.kt` | Keystore AES-GCM（别名 `telecom_flow_auth`，AES/GCM/NoPadding/128bit tag）；损坏即清凭据 | 解密失败不崩溃，转 `needsReimport` |
| `data/PayloadParser.kt` | v2 payload 校验（`v`/必填/`at` 严格；可选字段逐项回落） | 无效 payload 在任何写入前拒绝，不生成 `importId` |
| `data/FlowParser.kt` | 响应 → `FlowSummary`；`flowList` 四分支；文案单位换算 | 缺节点落 null；分支② 是唯一允许的"规则推导零" |
| `data/ScheduleStateStore.kt` | 调度状态唯一读写点 + 幂等启动恢复（`Mutex` + 原子标志）+ `onCredentialImported(importId)`（失效标志 → 复位 → 置真） | `load()` 内部即恢复（不依赖 Activity）；有效导入后必须失效标志 |
| `data/FlowStore.kt` | `FlowSummary` 整体读写（单 JSON 值） | 不含原始 JSON |
| `data/SnapshotStore.kt` | `SnapshotRules`（first-of-day / 跨月 / 套餐变更 / 31 条）+ 趋势判定 | 缺必需字段不写快照 |
| `data/DataStores.kt` | 4 个 `preferencesDataStore` 顶层委托（`auth`/`schedule`/`flow`/`daily`） | 同一文件只能有一个实例 |
| `worker/RefreshGate.kt` | `Trigger` / `Reason` / `Verdict` / `RequestOutcome` / `shouldRun` | 纯函数，绝不写状态 |
| `worker/RefreshCoordinator.kt` | 初判 + 权威判定 + POST + 写序 + 收尾；`finally` 里重排 alarm | 唯一出网点；重排唯一收口点 |
| `worker/RefreshWorker.kt` | `CoroutineWorker` 薄壳，只把 trigger 交给 `runOnce()` | 一律 `Result.success()`，永不 `retry()`；不重排 |
| `core/HttpHeader.kt` | header 值唯一判定点（`isValidValue` / `sanitize`，可见 ASCII `0x20–0x7E`） | 导入与出网共用同一判定 |
| `worker/WorkEnqueuer.kt` | unique work 名与策略、periodic `UPDATE`、15 分钟硬下限 | `MANUAL`=APPEND_OR_REPLACE，其余 KEEP |
| `worker/Backoff.kt` | `effectiveInterval` / `onOnlineFailure` / `onSuccess` | 退避 1×/2×/4×，上限 4× |
| `alarm/AlarmScheduler.kt` | 唯一 alarm 出口、`nextAlarmCandidate`、固定 PendingIntent（requestCode 1001） | 先 `set*` 后写 `nextAlarmAt` |
| `alarm/*Receiver.kt` + `ReceiverJobs.kt` | `goAsync()` + `AppGraph.scope` + `finally { finish() }`；两段预算：request `RECEIVER_BUDGET_MS = 7000` + 重排 `RESCHEDULE_BUDGET_MS = 2000`，超预算降级为无预算兜底 | 接收器内不做网络、不 `runBlocking` |
| `plan/PlanCalculator.kt` | 等级判定 `PlanStatus.evaluate`、日均、预测、状态文案与色值 | 偏差判定只此一处 |
| `ui/Format.kt` | 显示口径唯一实现（`flowText` / `minuteText` / `yuanText` / `pctText` / `signedPctText` / `agoText` / `signedFlowText` / `coverageText` / `elapsedText`） | 数值与单位无空格；null → `—`；百分比 / 时长只此一处 |
| `local/LocalUsageWindow.kt` | 本机窗口 `monthStart` / `windowOf` / `coverage`（纯函数） | 固定 `Asia/Shanghai` 自然月，不读设备时区 |
| `local/LocalUsageRules.kt` | `decide`（Recorded / Kept）+ `displayable`（Current / OtherMonth / Stale / NoData） | `Kept` = 零写；跨月旧值不删除 |
| `local/LocalUsageReconcile.kt` | 本机 vs 账单差值 / 一致档判定 + `billUsedKb` 取值 | UI 不重算差值；任一 null 不判定 |
| `local/LocalUsageSampler.kt` | `NsmLocalUsageSampler`：nsm 读整机移动流量（`subscriberId = null`，双卡合并） | 零出网、零 shell；超时 / 异常映射为 status，永不抛 |
| `local/UsageAccess.kt` | appops `GET_USAGE_STATS` 探测 | 只读；未授予不调 nsm |
| `data/LocalUsageStore.kt` | `local_usage_v1` 键读写（复用 daily DataStore） | 损坏按 null；`Kept` 不改键值 |
| `ui/Theme.kt` | 深浅双主题（`AppColors` 语义色：玉 / 琥珀 / 珊瑚） | 跟随系统，不持久化开关 |
| `data/SnapshotStore.kt#SnapshotRules` | 快照规则 + `dailyUsageKb` / 趋势判定（纯函数） | 接口无 today 字段；今日读数不在本类，见 `local/TodayUsage.kt` |
| `local/TodayUsage.kt` | 「今天已用」唯一实现 `TodayUsageRules.compose()`（**纯本机口径**：本机窗口 → 补量段+账单增量 → 仅账单增量 → `—`；主路径不钳制） | 纯函数、`now` 注入；UI 只消费结果，不相加、不判断 |
| `local/TodayLocalGap.kt` | `TodayLocalGap` 补量段模型 + `TodayLocalGapRules`（`matchesDay` / `decide`）+ `recordTodayGapQuietly` | 只采当天首条快照前的本机段；同日同端点零写零 binder；现为**降级①**的数据源 |
| `data/TodayLocalGapStore.kt` | `local_today_gap_v1` 键读写（复用 daily DataStore） | `Kept` 不改键值；损坏按 null |
| `ui/TodayLocalUsageHolder.kt` | 静默期本机读数探针（纯内存缓存：超时 + 最小刷新间隔） | 零落盘、零出网；`now` 由调用方注入 |
| `ui/HomeScreen.kt` | 首页树、四类横幅、首屏读数、本机已用卡片、自绘折线图、折叠区 | 不重算偏差 / 今日用量 / 差值；时间只用注入时钟 |
| `ui/AppRoot.kt` | 三页导航、外部授权状态 `ON_RESUME` 重读 | 写操作全交 `AppGraph` |
| `ui/SettingsScreen.kt` | 设置页渲染与回调；「数据源」诊断区（授权 / 采样 / 窗口 / 覆盖 / 状态） | 不自己落盘；诊断数值走 `ui/Format.kt` |
| `ui/ImportScreen.kt` | 粘贴框 + 即时校验 + 条件清剪贴板 | 失败不覆盖旧凭据 |
| `notify/RefreshNotifier.kt` | 通知出口接口 + `notifyAction(enabled, canPost)` 三态 | 权限被拒不弹窗 |
| `notify/OngoingNotifier.kt` | 常驻通知（`setOngoing(true)`、channel `flow_ongoing`、刷新 action） | 通知关 → `cancel()` 且不重建 |
| `notify/NotificationIds.kt` | 通知 id 唯一出处（常驻 `1001`、重导入提醒 `1002`）+ `cancelIdsFor(NotifyAction)` 纯函数 | 常驻重建只撤 `1002`；`cancel()` / 权限被拒降级撤 `1001` + `1002` |
| `widget/FlowWidget.kt` | Glance 卡片；两个**平级**热区 | 外层不挂 clickable（否则子热区被吃掉） |
| `widget/WidgetRefreshCallback.kt` | 刷新键 → `MANUAL` 入队 + 立即重绘 | `as?` 取 graph，不强转 |
| `cache/RawCache.kt` | debug 原始响应旁路（临时文件 + rename） | 失败只记日志，绝不影响出网 |

## 4. 存储布局

App 私有目录 `files/datastore/` 下 4 个 Preferences 文件 + `cacheDir` 一个旁路文件：

| 位置 | 内容 | 是否加密 | 说明 |
|---|---|---|---|
| `datastore/auth.preferences_pb` | `AuthCredential`（key `credential_cipher`） | **Keystore AES-GCM 密文** | `allowBackup=false` + `dataExtractionRules` 排除 cloud-backup / device-transfer |
| `datastore/schedule.preferences_pb` | `ScheduleState`（13 个键，含 `notificationPermissionAsked`） | 明文 | 闸门唯一状态源；不含 token / 原始 JSON |
| `datastore/flow.preferences_pb` | `FlowSummary` 单 JSON 值（key `flow`） | 明文 | 组件刷新会反序列化，必须小；`phone` 为自用展示数据 |
| `datastore/daily.preferences_pb` | 最近 31 条 `DailySnapshot`（key `snapshots`）+ 本机已用（key `local_usage_v1`） | 明文 | 环形缓冲，超限丢最旧；两键互不影响 |
| `cacheDir/last_raw.json` | 最近一次原始响应 | 明文 | 仅 `RAW_CACHE_ENABLED=true`（debug）写；release / releaseLike 不写 |

### 4.1 写序与幂等恢复

- **导入三步写序收口 `AppGraph.importCredential()`（`NonCancellable`）**：① 原子写 `auth.preferences_pb`；
  ② `ScheduleStateStore.onCredentialImported(importId)` 复位 `schedule` 并写 `acknowledgedImportId`；
  ③ 重排 alarm。三步**跨 DataStore 非原子**（不引入跨库事务），中途崩溃 → 启动恢复兜底。
- **进程内 `recovered` 标志在有效导入成功后必须失效**：`onCredentialImported()` 先失效标志 → 落盘
  `resetAfterImport(importId)` → 再置真。否则同进程内后续 `load()` 的短路会返回导入前状态，
  `needsReimport` 卡死到进程重启。
- **启动恢复规则不使用任何时间戳比较**：启动时若能解出有效 `credential.importId` 且
  `importId != ScheduleState.acknowledgedImportId`，执行"有效导入后复位"
  （`needsReimport=false`、`reimportPrompted=false`、`failStreak=0`、`nextEligibleAt=null`）
  并把 `acknowledgedImportId` 置为该 `importId`。
- **权威兜底在 `ScheduleStateStore.load()` 内部**：后台 alarm / Worker 即使从不启动 Activity
  也会完成恢复（进程内 `Mutex` + 原子标志短路；短路发生在取到 `importId` **之后**，避免冷启动竞态把标志置真）。
- **Keystore 损坏路径**：`AuthStore.read()` 捕获 `AEADBadTagException` / `KeyStoreException` /
  其它 `GeneralSecurityException` / `SerializationException` → 删除凭据 → `ScheduleState.resetAfterCorruption()`
  （`needsReimport=true`、`reimportPrompted=false`、`failStreak=0`、`nextEligibleAt=null`）→ 返回 `null`。
  `markAuthCorrupted()` 刻意绕过恢复用的 `Mutex`（否则 `read()` ↔ `recoverIfNeeded()` 自锁）。

### 4.2 为什么 `ScheduleState` 与 `FlowSummary` 分家

调度判定与"给人看的数字"生命周期不同：`fetchedAt` 只是展示镜像，用它做调度判定会让
"UI 更新了但调度没更新"这类顺序问题变成难查的 bug。因此：

- 闸门只读 `ScheduleState`：`lastAttemptAt`（防抖锚点）、`lastSuccessAt`（最小间隔 + 陈旧度）、`nextEligibleAt`（退避）。
- UI 只读 `FlowStore`：`fetchedAt` 渲染"xx 分钟前"。
- 两者之间**只有一条单向写序**（先 schedule 后 flow），没有反向同步。

## 5. 线程与协程

| 位置 | 调度方式 | 约束 |
|---|---|---|
| `TelecomFlowApp.onCreate()` | `graph.scope.launch`（`SupervisorJob + Dispatchers.IO`） | 不 `runBlocking`，失败只记日志 |
| BroadcastReceiver | `goAsync()` → 投递到 `graph.scope` → `finally { pending.finish() }` | request 段 7000 ms + 重排段 2000 ms，合计 9 s（`goAsync()` ~10 s）；禁止裸 `GlobalScope`；`CancellationException` 继续上抛 |
| WorkManager | `CoroutineWorker.doWork()` | 唯一执行体；异常吞掉并交退避 |
| 数据层 | `withContext(Dispatchers.IO)`（默认参数可注入） | DataStore `edit` 自带串行化 |
| Compose | `rememberCoroutineScope()` + `LaunchedEffect` | 30 秒 tick 更新时间文案；不阻塞重组 |

时钟统一走 `core/AppClock`（`SystemAppClock` 生产、测试注入固定时刻）：
`grep -rn "Instant.now" android/app/src/main` 只应命中 `core/AppClock.kt` 一处。

## 6. 为什么手写 `AppGraph` 而不用 DI 框架

- **体积**：APK 门禁 6 MB（release ≤ 6291456 字节）。Hilt/Dagger 会带来注解处理器
  （kapt/KSP）、生成的组件与运行时依赖，属于与产品无关的字节；规模上不值得。
- **可读性**：全部单例在一个 137 行的文件里可见，构造顺序就是阅读顺序；
  新人不需要理解 scope / binding / 组件图就能找到"谁依赖谁"。
- **可测性已经满足**：所有边界都是接口（`CredentialRepository` / `ScheduleStateRepository` /
  `TelecomApi` / `RefreshEnqueuer` / `RefreshNotifier` / `AppClock`），单测直接注入 fake，
  不需要 DI 的替换机制。
- **装配点唯一**：需要新增一个依赖时只改 `AppGraph` 一处，不会出现"两个 Module 各注册一份"的漂移。

代价是手动维护构造顺序；当前依赖层级 3 层、单例十几个，这个代价可接受。

## 7. 与赛事/契约文档的关系

- `PLAN.md` 定义契约（§7 刷新策略、§8 数据模型与写序、§9 显示口径、§11 计算口径、§15 负向断言）。
- 本文件解释**代码如何满足契约**；发现两者不一致时，以代码 + PLAN 为准，
  并在对应文档标注"事实源"，不要按二手叙述改代码。
