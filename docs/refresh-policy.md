# refresh-policy：刷新链唯一契约

刷新链的全部规则都在这里。对应代码：

- `android/app/src/main/java/com/keke/telecomflow/worker/RefreshGate.kt`（唯一判定点）
- `android/app/src/main/java/com/keke/telecomflow/worker/RefreshCoordinator.kt`（唯一出网点 + 写序）
- `android/app/src/main/java/com/keke/telecomflow/alarm/AlarmScheduler.kt`（唯一 alarm 出口）
- `android/app/src/main/java/com/keke/telecomflow/worker/WorkEnqueuer.kt`（unique work 与策略）
- `android/app/src/main/java/com/keke/telecomflow/worker/Backoff.kt`（退避口径）

契约真源：`PLAN.md` §7.1–§7.9 与 §7.5 的 S1–S17。本文与代码一致；两者冲突时以代码 + PLAN 为准。

## 1. 触发源矩阵

5 种 `Trigger`，全部收敛到同一个 `shouldRun`：

| 触发源 | `Trigger` | 入口 | 重导入/无 token | 静默期 | 离线 | 最小间隔 `TOO_SOON` | 退避 `nextEligibleAt` | 30s 防抖 | enqueue 策略 |
|---|---|---|---|---|---|---|---|---|---|
| alarm / periodic | `SCHEDULED` | `AlarmReceiver` / `RefreshWorker`(periodic) | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | `KEEP` |
| 开机 / 应用更新 | `BOOT` | `BootReceiver` | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | `KEEP` |
| 网络回连 | `CONNECTIVITY` | `NetworkMonitor` | 拦截 | 拦截 | 不适用 | 拦截 | 拦截 | 拦截 | `KEEP` |
| 冷启动 / 回前台 | `RESUME_UNLOCK` | `MainActivity.onCreate` | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | `KEEP` |
| 下拉 / 按钮 / 组件刷新键 / 通知 action | `MANUAL` | `ManualRefreshReceiver` / `HomeScreen` / `WidgetRefreshCallback` | **拦截** | **放过** | **拦截** | **放过** | **放过** | 拦截 | `APPEND_OR_REPLACE` |

`MANUAL` 是唯一跳过静默期、最小间隔与退避的触发源（用户点了就该看到最新），
但 token / 离线 / 30 秒防抖三个**状态前提**与其它源完全一致。

首装 `lastSuccessAt == null` 只是让 `TOO_SOON` 不成立，**不存在"首装任何情况都直接 Run"**。

## 2. 闸门顺序（唯一判定点）

`RefreshGate.shouldRun(now, state, trigger, online, hasToken, zone)` 的分支顺序是契约，不可重排：

```kotlin
// 1) token 类一律最先拦
if (state.needsReimport || !hasToken) return Verdict.Skip(Reason.NEEDS_REIMPORT)
// 2) 离线
if (!online) return Verdict.Skip(Reason.OFFLINE)
// 3) 时钟回拨守卫：now 早于任一已记录时刻 → 时间类判据全部不可信
val rewound = clockRewound(now, state)
// 4) 30 秒防抖（所有触发源一致）
if (!rewound && lastAttemptAt 存在 && Duration.between(lastAttemptAt, now) < DEBOUNCE)
    return Verdict.Skip(Reason.DEBOUNCED)
// 5) MANUAL 放行（只放过静默期 / 退避 / 最小间隔）
if (trigger == Trigger.MANUAL) return Verdict.Run
// 6) 静默期
if (isQuietHours(now, state.quietHoursEnabled, zone)) return Verdict.Skip(Reason.QUIET_HOURS)
// 7) 失败退避
if (!rewound && nextEligibleAt 存在 && now < nextEligibleAt) return Verdict.Skip(Reason.BACKOFF)
// 8) 正常最小间隔（容忍 5 秒提前投递）
if (!rewound && lastSuccessAt 存在 && now < lastSuccessAt + baseInterval - SCHEDULED_SKEW)
    return Verdict.Skip(Reason.TOO_SOON)
return Verdict.Run
```

`shouldRun` 是**纯函数**：不读 DataStore、不写状态、不发请求、不记日志副作用。

三个时间字段分工固定，**互不代用**：

| 字段 | 语义 | 谁写 |
|---|---|---|
| `lastAttemptAt` | 最近一次**真正出网**的时刻；30 秒防抖锚点 | 只有 `Verdict.Run` 后由 Coordinator 原子写 |
| `lastSuccessAt` | 最近一次成功；`+ baseInterval` 决定最小间隔，同时是数据陈旧度真源 | 成功路径写 |
| `nextEligibleAt` | 失败退避后的最早可执行时刻 | **只**由在线失败写入、成功后清空 |

`Skip` 分支**不写任何触发时刻**：`lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt` 全部保持原值；
唯一落盘例外是 `NEEDS_REIMPORT`（判定到无 token 时立即把 `needsReimport = true` 落盘）。
`nextAlarmAt` 只由 `AlarmScheduler` 更新（兜底重排）。

## 3. 常量（唯一出处 `core/Consts.kt`）

| 常量 | 值 | 用途 |
|---|---|---|
| `DEBOUNCE` | 30 秒 | 所有触发源共用的防抖窗口 |
| `SCHEDULED_SKEW` | 5 秒 | 非精确 alarm 早触发容差（`TOO_SOON` 判定里减掉） |
| `MIN_ALARM_LEAD` | 30 秒 | 重排最小提前量，避免亚秒级重排被系统限流 |
| `DEFAULT_INTERVAL_MINUTES` | 15 | 缺省刷新间隔 |
| `INTERVAL_OPTIONS_MINUTES` | 15 / 30 / 60 | 设置页三档 |
| `QUIET_START_HOUR` / `QUIET_END_HOUR` | 0 / 7 | 夜间静默（`Asia/Shanghai` 本地时间） |
| `RECEIVER_BUDGET_MS` / `RESCHEDULE_BUDGET_MS` | 7 000 / 2 000 | 接收器 request 段与重排段预算（合计 9 s，给 `goAsync()` ~10 s 留余量） |
| `ALARM_REQUEST_CODE` | 1001 | 固定 PendingIntent requestCode（覆盖而非新增） |
| `UNIQUE_WORK_ONCE` / `UNIQUE_WORK_PERIODIC` | `refresh-once` / `refresh-periodic` | unique work 名 |

## 4. 双通道：alarm 为主，periodic 为恢复

- **主通道**：`AlarmManager.setAndAllowWhileIdle(RTC_WAKEUP, ...)`。选它而不是
  `setExactAndAllowWhileIdle`：不需要精确闹钟权限、Doze 下仍被放行；代价是触发时刻由系统决定
  （系统可能合并/延后到触发后一小时内，低电耗模式下更稀）。
  **不把"15 分钟准点"当门禁**，只验证链路完整与间隔分布。
- **恢复入口**：`PeriodicWorkRequest`，周期 = `baseInterval`（WorkManager 硬下限 15 分钟），
  走同一闸门与同一 unique 链；改间隔用 `ExistingPeriodicWorkPolicy.UPDATE` 重排。
- **唯一 work 链**：`SCHEDULED`/`BOOT`/`CONNECTIVITY` 用 `KEEP`；`MANUAL` 用 `APPEND_OR_REPLACE`。
- **不用前台服务**：常驻通知用 `NotificationManager` + `setOngoing(true)`；
  前台服务只会带来 12+ 后台启动限制、类型声明、与"通知可关"的冲突，Doze 下也拿不到更密刷新。

### 4.1 alarm 闭环（候选时刻唯一函数）

```kotlin
fun nextAlarmCandidate(now: Instant, state: ScheduleState, zone: ZoneId = CN_ZONE): Instant {
    val bySuccess = state.lastSuccessAt?.plus(state.baseInterval)
    val byBackoff = state.nextEligibleAt
    val earliest = listOfNotNull(bySuccess, byBackoff).filter { it.isAfter(now) }.maxOrNull()
        ?: now.plus(state.baseInterval)
    val quietAdjusted = if (isQuietHours(earliest, state.quietHoursEnabled, zone))
        nextQuietEnd(earliest, zone) else earliest
    val notBeforeBackoff = if (byBackoff != null && byBackoff.isAfter(quietAdjusted)) byBackoff else quietAdjusted
    return maxOf(notBeforeBackoff, now.plus(Consts.MIN_ALARM_LEAD))
}
```

闭环规则：

1. `AlarmReceiver` / `BootReceiver` 无论闸门 `Run` 还是 `Skip`、enqueue 成功还是被 `KEEP` 合并，
   结束前都**无条件**调用 `AlarmScheduler`（在 `finally` 里），保证链不断。
2. 重排的**唯一收口点**是 `RefreshCoordinator.runOnce()` 的 `finally`：`Run` 成功、各类 `Skip`、异常都覆盖，统一调用 `AlarmScheduler`；`RefreshWorker` 只转发结果，不再重复重排——每轮 Work 恰好一次 `set*`、一次 `nextAlarmAt` 落盘。
3. 候选落在静默期 → 移到下一 07:00；且不早于未来的 `nextEligibleAt`。
4. `X201` / 无 token 时 alarm 与 periodic 继续自恢复，但闸门不出网。
5. 冷启动 / 回前台**只补刷，不调用 `AlarmScheduler` 顺延既有 alarm**（否则用户点开 App 会把定时器越推越远）。
6. `nextAlarmAt` 允许被提前或延后，**不要求单调**；断言只看"非空、与 `dumpsys alarm` 对应、无重复/断链"。
7. **PendingIntent 固定** `requestCode = 1001` + `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`：
   同 requestCode + 等价 intent 使每次 `set*` **覆盖**上一个 alarm，天然无重复条目。
8. **`nextAlarmAt` 写入顺序**：先 `set*` 交给系统，成功后再写 `nextAlarmAt`。
   `dumpsys alarm` 是唯一可复核外部真源，状态文件只是镜像；先落盘后 `set*` 会留下指向不存在 alarm 的镜像。
9. **重排被 `scheduleQuietly` 包住**：失败只记日志、不改 `nextAlarmAt`；`CancellationException` 继续上抛。
10. **接收器两段预算**：request 阶段 `RECEIVER_BUDGET_MS = 7000`（DataStore 读取 + `RefreshGate` + enqueue），
    reschedule 阶段 `RESCHEDULE_BUDGET_MS = 2000`（`AlarmScheduler` + `nextAlarmAt` 落盘）。两段独立计预算，
    某段超时不中断流程，降级为"无预算"继续执行到 `finish()`（恰好一次）。

### 4.2 精确闹钟（默认关）

- 静态声明 `SCHEDULE_EXACT_ALARM`，**不主动申请**；设置页默认关，开启才走
  `setExactAndAllowWhileIdle`。
- 每次调用前 `canScheduleExactAlarms()`；返回 false 或抛 `SecurityException` → 回落
  `setAndAllowWhileIdle`，并在设置页标注"已回落"。
- 监听 `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`（`ExactAlarmPermissionReceiver`）
  → 同步开关并立即重排。撤销授权不降级功能、不崩溃、不破链。
- **不声明** `USE_EXACT_ALARM`：本项目不是闹钟/日历类，15/30/60 分钟级刷新没有精确到分钟的必要。

## 5. 写序与结果语义

`RefreshCoordinator.runOnce(trigger)` 的写序（不可调换）：

1. 读**最新** `AuthCredential` + `ScheduleState`（不沿用入队时的初判，排队期间 token/网络/时间可能已变）。
2. 以自身 trigger 调 `shouldRun` 做**权威判定**。
3. `Verdict.Skip` → 返回 `RunReport.Skipped(reason)`，**不写** `lastAttemptAt`。
4. `Verdict.Run` → 同一个 `edit` 写 `lastAttemptAt = now` → **直接 POST**（中间不再过闸）。
5. 成功 → `onSuccess(now, state)` 写 `lastSuccessAt`/清 `failStreak`/清 `nextEligibleAt` → 写 `FlowSummary`
   → 写快照（缺必需字段不写） → 更新通知 → `updateWidgets()`。
6. `finally` → `rescheduleAlarm()`：唯一重排点，`Run` / `Skip` / 异常三条路径都会执行。

入口契约 `RequestOutcome`（UI 依赖，已冻结）：

```kotlin
sealed interface RequestOutcome {
    data object Accepted : RequestOutcome                 // 已入队（不代表已出网）
    data class Skipped(val reason: Reason) : RequestOutcome // 初判就跳过，附原因
}
```

`request()` 只做初判 + 入队；`runOnce()` 才是权威判定与出网。两者都可能 Skip，UI 只消费 `request()` 的返回值。

`RunReport`（Worker/手动路径的报告）：`Success` / `Skipped(reason)` / `Failed(message)`。

## 6. 响应结果处理

| 结果 | 含义 | 处理 |
|---|---|---|
| `ApiOutcome.Success` | `headerInfos.code` 不是 X201/X110，且 `responseData.resultCode == "0000"` | `FlowParser.parse` → 成功写序 |
| `ApiOutcome.AuthX201` | token 失效 | `needsReimport = true`、`nextEligibleAt = null`（**退出已有退避窗口**）、`failStreak` **保持原值**、`reimportPrompted` 仅 false→true 时提示一次；处理本身**不再推进** `lastAttemptAt` |
| `ApiOutcome.AuthX110` | 服务端返回鉴权字段为空（防御路径） | 与 X201 同口径（本次已出网，`lastAttemptAt` 保持 Gate 写入值，不回滚） |
| `ApiOutcome.HttpError` | 非 2xx / 网络异常（含 `IOException` → code 0） | `failStreak + 1`、`nextEligibleAt = now + effectiveInterval`；返回 `Result.success()` 交给 alarm；**保留上次 `FlowSummary`** |
| `ApiOutcome.ParseError` | 不是 JSON 对象 / 缺 `responseData` / `resultCode != 0000` / 缺 `data` | 同在线失败（退避）；debug 下原始响应在 `cache/last_raw.json` 可查 |

退避口径（唯一）：

```kotlin
fun effectiveInterval(base: Duration, failStreak: Int): Duration = when {
    failStreak <= 1 -> base                   // 0 / 第 1 次失败：1×
    failStreak == 2 -> base.multipliedBy(2)   // 第 2 次：2×
    else -> base.multipliedBy(4)              // 第 3 次及以后：4×（上限）
}
```

**X201 不计数、不退避**是刻意的：token 失效不是网络问题，重试没有意义，退避只会延迟用户重导入后的恢复。

## 7. 离线语义

- 网络判定只发生在**权威闸门**：`online` = `activeNetwork` 存在且带 `NET_CAPABILITY_INTERNET` 的快照。
- 闸门执行前已离线 → `Skip(OFFLINE)`，不计失败、不推进退避、不改三个时间字段。
- **闸门已 Run 并写入 `lastAttemptAt` 之后不再复检网络**：POST 阶段即使断网，也按"已尝试的在线失败"
  计数（否则同一请求既出网又不计数）。
- 回连补刷只在**进程活着**时有效（`registerDefaultNetworkCallback`）；进程被杀后回调随进程消失，
  **明确不承诺即时补刷**，等下一次 alarm / periodic。
- 回连抖动由 `ConnectivityDispatcher` 用"同一时刻只允许一个 CONNECTIVITY 请求在途"合并；
  它不读、不写任何调度状态。

## 8. 时钟回拨与早触发

- `clockRewound(now, state)`：`now < lastAttemptAt` 或 `now < lastSuccessAt` → 时间类判据全部跳过，
  按可执行处理，避免被锁死在未来时刻（手动改表 / NTP 大幅回跳）。该口径为**冻结行为**：回拨期
  不拆分各锚点独立判断（逐锚点会得出"防抖跳过、最小间隔不跳过"的自相矛盾组合）。
- 早触发 ≤ 5 秒（`SCHEDULED_SKEW`）不判 `TOO_SOON`。
- 任何重排保证 `nextAlarmAt - now >= 30 秒`（`MIN_ALARM_LEAD`）。
- 类型纪律：时间用 `java.time.*`；`Duration` 用 `ofSeconds`/`multipliedBy`，
  不用 `kotlin.time` 扩展属性，也不对 `Duration` 用 `*`（编译不过）。

## 9. 静默期

- 区间 00:00–07:00，按 `Asia/Shanghai` 判定（`zone` 参数默认为 `CN_ZONE`）。
- 静默期内 `SCHEDULED` / `BOOT` / `RESUME_UNLOCK` / `CONNECTIVITY` 全部 `Skip(QUIET_HOURS)`；
  真机上静默期内本来就不会排 `SCHEDULED` alarm，所以真机侧要用 `BOOT` / `RESUME_UNLOCK` / `CONNECTIVITY`
  触发来观察拦截，并读 `nextAlarmAt == nextAlarmCandidate`（通常下一 07:00）。
- 静默期结束补刷：`07:00` 后首次触发即执行（仍受 30 秒防抖与退避约束）。
- `quietHoursEnabled = false` 时不做静默期判定。

## 10. 失败判定速查

| 现象 | 先查什么 | 常见结论 |
|---|---|---|
| 一直不刷新 | `ScheduleState.needsReimport` / 有无凭据 | token 失效，需重新导入（横幅/通知会提示） |
| 点了刷新没反应 | `lastAttemptAt` 距现在是否 < 30s | `DEBOUNCED`（UI 会显示"刚刚已刷新过"） |
| 间隔远大于设定值 | `dumpsys alarm` + `failStreak` | Doze / 厂商冻结，或处于退避窗口 |
| 每次都是 `TOO_SOON` | `lastSuccessAt + baseInterval - 5s` | 改间隔后 periodic 用 `UPDATE` 重排了吗 |
| alarm 链断了 | `nextAlarmAt` 是否非空、`dumpsys alarm` 是否有条目 | 看 `AlarmScheduler` 是否抛异常（`scheduleQuietly` 只记日志） |
