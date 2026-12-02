# M2 增量代码复核：闸门 / 退避 / 状态存储 / alarm 链（不等 M2 完工）

- 复核人：verifier（判断档，只读复核，不改实现）
- 被复核提交：`56fc314`（RefreshGate/Backoff）、`b1d5fdf`（ScheduleStateStore）、`925b942`（AlarmScheduler/AlarmReceiver）
- 对照契约：PLAN §7.2（闸门顺序 + alarm 闭环）、§7.8（ScheduleState 字段语义）、§5.2、§5.3、§15.2（N1–N4 / N9 / N11–N12）
- 快照：`git archive 925b942` → `docs/review/m2-incremental-20261202/verify/snap-925b942/`，工程目录改名 `proj-m2`（不叫 `android/`）
- 证据：`docs/review/m2-incremental-20261202/evidence/`

## 0. 结论

**增量复核完成：两块 PASS，一块带缺陷。**

- `RefreshGate/Backoff`（56fc314）：判定顺序与 PLAN §7.2 代码块**逐行一致**，含 MANUAL 放行与时钟回拨守卫；**PASS**，但 N9 的「Skip 不推进 `lastAttemptAt`」反向断言是**空心的**（见 F4）。
- `ScheduleStateStore`（b1d5fdf）：读改写在同一 `edit` 事务内、恢复幂等、Mutex 覆盖「读 importId + 复位写」；**PASS**，两处 LOW 隐患（F5/F6）。
- `AlarmScheduler/AlarmReceiver`（925b942）：`nextAlarmCandidate` 与 PLAN 代码块**逐行一致**、PendingIntent 固定 1001 + UPDATE_CURRENT、goAsync + finally 重排结构正确；但**执行链尚未接闸门**（F1，高风险但属已知临时态），且重排被超时包住会静默断链（F2，MEDIUM）。

构建/单测（快照内 `--rerun-tasks` + 全量）：`ASSEMBLE_EXIT=0`、`TEST_EXIT=0`，**tests=74 skipped=1 failures=0 errors=0**（`evidence/01-build-tests.txt`、`02-test-summary.txt`）。

## 1. 判定顺序逐行对账（PLAN §7.2 vs `worker/RefreshGate.kt`）

| 顺序 | PLAN §7.2 | 代码 | 结论 |
|---|---|---|---|
| 1 | `needsReimport \|\| !hasToken` → `NEEDS_REIMPORT` | `RefreshGate.kt:39` | 一致（token 类先于离线，符合「token 类一律先拦」） |
| 2 | `!online` → `OFFLINE` | `:40` | 一致 |
| 3 | `!clockRewound && lastAttemptAt != null && Δ < 30s` → `DEBOUNCED` | `:45-49`（`Duration.between(lastAttempt, now) < Consts.DEBOUNCE`） | 一致；`clockRewound` 先算（`:42`） |
| 4 | `MANUAL` → `Run`（只跳过静默/退避/最小间隔） | `:52` | 一致：MANUAL 仍被 token/离线/防抖拦 |
| 5 | 静默期 → `QUIET_HOURS` | `:54`（`isQuietHours(now, state.quietHoursEnabled, zone)`） | 一致（传了 setting + zone，比 PLAN 伪码更完整） |
| 6 | `!rewound && now < nextEligibleAt` → `BACKOFF` | `:56-60` | 一致 |
| 7 | `!rewound && now < lastSuccessAt + baseInterval - 5s` → `TOO_SOON` | `:62-65` | 一致（用 `minus(SCHEDULED_SKEW)`） |
| 8 | 其余 → `Run` | `:68` | 一致 |

反向缺陷检查（任务点名的两类）：**「MANUAL 被静默拦」不存在**（`:52` 早于 `:54`）；**「Skip 推进 `lastAttemptAt`」在 Gate 层不可能发生**（纯函数，无写点）——但下游谁写、什么时候写，目前**没人写**（见 F1）。

## 2. 状态存储审计（`data/ScheduleStateStore.kt`）

| 检查点 | 结论 | 证据 |
|---|---|---|
| 读改写是否同一事务 | 是：`update()` 在 `dataStore.edit { transform(read(prefs)) }` 内完成读改写（`:89-98`） | `ScheduleStateStore.kt:92-96` |
| 并发 | `update` 依赖 DataStore 自身串行；`Mutex` **只**覆盖恢复（`:62`），不覆盖 `update`——安全，因为 edit 事务原子，不需要额外锁 | `:62`、`:92` |
| `recoverIfNeeded` 幂等 | 是：`AtomicBoolean` 短路 + 只有 `acknowledgedImportId != importId` 才写，两次调用第二次不产生写入；有专测 `recovery_isIdempotent_andCached`、`sameImportId_isNotResetAgain` | `:60-87`；`ScheduleStateStoreTest:97,109` |
| N12（不依赖 Activity） | `load()` 内部先 `recoverIfNeeded()`，后台路径即可复位；有专测 `load_runsRecoveryWithoutActivity` | `:55-58`；测试 `:73` |
| 字段往返 | 12 个字段全部落盘/回读，`null` 用 `remove`（DataStore 不允许 null 赋值）；有专测 `update_roundTripsAllFields` | `:117-150`、`:134` |
| 坏凭据复位 | `markAuthCorrupted()` 置 `needsReimport=true` 等四项；刻意绕过 Mutex 以避免 `AuthStore.read → onCorrupted` 自锁（注释与调用链一致：`AppGraph.onCorrupted → scheduleStore.markAuthCorrupted()`） | `:100-113`；`AppGraph`（b1d5fdf） |

## 3. alarm 链审计

`nextAlarmCandidate` 与 PLAN §7.2 代码块**逐行一致**（`AlarmScheduler.kt:23-37`）：两门槛取晚者 → 静默期挪 07:00 → 不早于未来退避 → `max(candidate, now+30s)`。边界复核：

| 边界 | 结果 |
|---|---|
| 23:59（静默内） | `nextQuietEnd` 取「今天 07:00」发现不 `isAfter` → `plusDays(1)` → 次日 07:00（`TimeUtil.kt`，M0 已验） |
| 06:59:59 | 仍 `hour==6` → 判静默 → 今天 07:00（`end.isAfter(local)` 成立） |
| 跨天/静默关闭 | `quietHoursEnabled=false` 时不挪，直接候选（有专测 `quietHoursDisabled_keepsCandidateInWindow`） |
| 未来退避晚于静默结束 | `notBeforeBackoff` 取退避（专测 `quietHours_respectsLaterBackoff`） |
| 时钟回拨 / 候选在过去 | `max(.., now+30s)` 兜底（专测 `minLeadFloor_neverInThePast`、`candidate_isAlwaysAtLeastMinLead`） |
| alarm 唯一性 | `requestCode = Consts.ALARM_REQUEST_CODE`(=1001) + `FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`（`:89-94`），每次 `set*` 覆盖旧条目 —— N9「无重复」成立 |
| 精确通道 | `exactAlarmEnabled && canScheduleExact` 才用 `setExactAndAllowWhileIdle`，`SecurityException` 回落主通道（`:55-68`） |

`AlarmReceiver`：`goAsync()` → 独立 IO 协程 → `withTimeoutOrNull(10s)` → `finally { withTimeoutOrNull(2s){ scheduleQuietly() }; pending.finish() }`（`:25-42`）。「finally 里必重排」「finish 恰好一次」结构正确，但见 F1/F2/F3。

## 4. 发现

| # | 等级 | 位置 | 问题 | 建议 |
|---|---|---|---|---|
| F1 | HIGH（已知临时态，必须收口） | `alarm/AlarmReceiver.kt:30-32`；`worker/*`、`AppGraph` | **alarm 链当前绕过闸门**：receiver 直接 `app.graph.refreshOnce()`（M1 直连路径），全仓 `shouldRun` **零调用点**（`grep` 只有定义）；`lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt` **零写点**（`onSuccess`/`onOnlineFailure` 只有定义）。后果：N1（静默期零出网）今天不成立——00:30 的 alarm 会直接 POST；§7.8 要求的「Run 后原子写 `lastAttemptAt`，写入与 POST 之间不再过闸」「成功先写 `lastSuccessAt` 再写 `fetchedAt`」两条顺序都还没有落点 | Coordinator 落地时：①闸门 Run 后**同一 `edit`** 写 `lastAttemptAt` 再发 POST；②成功先写 `lastSuccessAt` 再写 `FlowSummary`；③receiver 只入队不直连 |
| F2 | MEDIUM | `alarm/AlarmReceiver.kt:36-38` | 重排被 `withTimeoutOrNull(RESCHEDULE_BUDGET_MS)` 包住：超时直接返回 null、**不留任何日志**，alarm 链静默断掉（N9 要求「无论 Skip/异常/超时都重建 alarm」）。另外 `scheduleQuietly` 内部 `runCatching` 会把 `CancellationException` 一起吞掉（`:74`），协程被取消时看起来「重排成功」 | 重排不要放进 `withTimeoutOrNull`；至少在 null 分支 `Log.e` 并在 `finish()` 前做一次「无预算的兜底 set」（`AlarmManager` 调用本身是同步且极快，2 s 预算是过度防御） |
| F3 | MEDIUM | `alarm/AlarmReceiver.kt:28` | 每次 `onReceive` **新建** `CoroutineScope(SupervisorJob() + Dispatchers.IO)`，不是 PLAN §5.3 规定的 `AppGraph.scope`；scope 无人取消、异常不进 app 级 `CoroutineExceptionHandler`。另 `:27` 的 `applicationContext as TelecomFlowApp` 若抛 `ClassCastException`，`goAsync()` 已取但永不 `finish()` → ANR 风险 | 用 `app.graph.scope.launch{}`；`as? TelecomFlowApp` 失败时立即 `pending.finish()` 并返回 |
| F4 | MEDIUM（测试质量，类级） | `gate/RefreshGateTest.kt:143`、`:112` | N9 的核心反向断言是**空心的**：`assertEquals("Skip 不得改 lastAttemptAt", state.lastAttemptAt, state.lastAttemptAt)` 自己跟自己比，恒真；`:112` 同型。且 `allSkipReasons_keepLastAttemptAt` 的用例表只有 4 类 Skip，**缺 QUIET_HOURS / TOO_SOON**（N9 点名 6 类）。纯函数本就不可能改字段，这条断言等于没测 | 反向断言必须落在**状态前后快照**上：Coordinator 落地后用 fake store 断言「Skip → `store.update` 未被调用 / 字段不变」，或 run-as 读 `schedule.preferences_pb` 前后比对四字段（与 N3 同一手法） |
| F5 | LOW | `data/ScheduleStateStore.kt:61,83` | `recovered` 短路在 **`importId == null` 时也置 true**：进程在没有凭据的情况下启动过，则本进程内后续不会再有启动恢复。当前导入路径自己会复位（`ImportScreen` 的 `scheduleStore.update`），所以只是潜在隐患；一旦出现「凭据由非 UI 路径写入」（PB 恢复、多进程、M3 widget 侧写）就会漏复位 | 把短路置位移到 `importId != null` 之后，或干脆删掉 `AtomicBoolean`（edit 本身幂等，重复执行只多一次读） |
| F6 | LOW | `alarm/AlarmScheduler.kt:70` | `set*` 成功后才 `store.update { nextAlarmAt }`：进程在两步之间被杀，`nextAlarmAt` 与实际 alarm 不一致，N9「`nextAlarmAt` 与 `dumpsys alarm` 对应」会误判。反向顺序也有同类窗口，建议「先算候选 → 落盘 nextAlarmAt → set」并在 `dumpsys` 对照时以系统侧为准 | 说明选哪种顺序并在 §7.8 固定 |
| F7 | LOW（可读性隐患） | `alarm/AlarmScheduler.kt:29` | `isQuietHours(earliest, true, zone)` 第二个参数写死 `true`（外层已 `state.quietHoursEnabled &&`）。一旦有人将来删掉外层短路，「静默开关」会被静默忽略——`isQuietHours` 的默认参数就是 `enabled=true`，这类调用点容易漏 | 把 `state.quietHoursEnabled` 直接传进去，去掉外层短路 |
| F8 | LOW（单一真源） | `ui/ImportScreen.kt:58-66`、`data/ScheduleStateStore.kt:70-79`、`worker/Backoff.kt:22-29` | 「有效导入后复位」的字段组（`needsReimport/reimportPrompted/failStreak/nextEligibleAt`）在**三处各写一遍**，语句相同、无共享函数。PLAN §8 若再加一个待复位字段（例如 M2 的 `nextAlarmAt` 语义变化），三处必须同批改，漏一处就是状态残留 | 抽 `ScheduleState.resetAfterImport(importId)` / `resetAfterCorruption()` 两个纯函数，三处都调它（本项目 `Backoff.kt` 已经是「状态迁移纯函数」风格，扩两个即可） |

## 5. 清单外发现（任务要求的必答项）

**读了哪条数据流**：`AlarmManager`（`AlarmScheduler.schedule`）→ 系统 alarm → `AlarmReceiver.onReceive`（goAsync → IO 协程 → `graph.refreshOnce()` → `finally` 重排）→ `ScheduleStateStore`（`load → recoverIfNeeded → read`，`update` 单 edit 事务）→ `RefreshGate.shouldRun`（纯函数，8 步顺序）→ `Backoff.onSuccess/onOnlineFailure` → `ScheduleState`（`schedule.preferences_pb` 12 字段）→ `nextAlarmCandidate` 回写 `nextAlarmAt`。同时读了 manifest 注册（`exported=false` + 固定 action，无 `BOOT_COMPLETED`/`ManualRefresh` 接收器，属 M2 后续块）。

**类同缺陷扫描**：
- 同名字段扫描：`lastAttemptAt` 全仓 4 处读、0 处写；`lastSuccessAt` 3 处读、1 处写（`Backoff.onSuccess`，但无调用方）；`nextEligibleAt` 4 处读、2 处写（`onOnlineFailure` 无调用方 + 两处复位清空）→ 印证 F1：判定链三段（Gate/Backoff/Alarm）都写好了，**唯一缺的是把它们串起来的那层（Coordinator）**。
- 同判定分支扫描：`shouldRun` 的 8 步顺序在 PLAN §7.2（伪码块）与 `RefreshGate.kt` 各有一份，目前逐行一致；属「两处定义同一判据」，建议直接在 PLAN 里引用文件行号或反过来删掉伪码，避免下一个改口径的人只改一处。
- 同状态写点扫描：除 `ImportScreen` / `recoverIfNeeded` / `Backoff.onSuccess` 三处重复复位外（F8），`nextAlarmAt` 只有 `AlarmScheduler.schedule()` 一个写点 ✓，`needsReimport` 有 3 个写点（导入复位、坏凭据置位、`onSuccess` 清零）——后者与 `ScheduleStateStore` 的复位语义重复，`onSuccess` 里那句 `needsReimport = false` 在「成功出网就意味着 token 有效」的前提下无害，但属冗余写。
- 时间基准扫描：`schedule()` 用 `clock.now()`（可注入），`shouldRun` 用调用方传入的 `now`，`nextAlarmCandidate` 也用注入值 —— 三处都吃注入时钟 ✓（无 `Instant.now()` 裸调用）；`RTC_WAKEUP` 与 `nextAlarmAt` 同基准 ✓。

## 6. 未验证

- 真机 `dumpsys alarm` 单条断言、`BOOT_COMPLETED` 重建（M2 的 `BootReceiver` 尚未提交）。
- `RefreshCoordinator` / `RefreshWorker` / `OngoingNotifier` / 设置页（块未写），所以 N1–N4 的端到端真机证据、N9 的「Skip 后 `nextAlarmAt` 有效」都只能等下一块。
- 快照 925b942 的 `assembleDebug` 走的是 `--rerun-tasks`，未跑 `assembleRelease`（M2 阶段无 R8 需求，按 lead 口径不要求）。

## 7. 建议（按优先级）

1. **F1 是 M2 收口的必要项**：Coordinator 落地时把「Run → 同事务写 `lastAttemptAt` → POST」「成功先 `lastSuccessAt` 后 `fetchedAt`」写成两条带注释的硬顺序，并补一条端到端单测（fake store + fake api 断言字段写入时序）。
2. F2/F3 两处都是 receiver 的健壮性问题，改动很小，建议和 Coordinator 同一批提交。
3. F4 的测试改法与 N3 共用一套「前后快照」工具，避免以后再写自比式断言。
4. F8 的复位函数抽出来后，`recoverIfNeeded` / `ImportScreen` / `onSuccess` 三处可各减 5 行，且天然满足单一真源。
