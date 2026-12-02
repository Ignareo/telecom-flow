# M2 完工 gate：独立验收（commit b4af9df）

- 验收人：verifier（判断档；只读复核 + 真机只读取证，不采信实施者回执）
- 被验提交：`b4af9df`（M2 全部：e84accd F2/F3/F4/F5/F7/F8 收口 → 5739b67 闸门闭环 → 57d0d7f/57d0d7f Notifier → a5dadd0 设置页 → 988ae35 文档定案 → b4af9df 重导入后重算 alarm）
- 快照：`git archive b4af9df` → `docs/review/m2-20261202/verify/snap-b4af9df/`，工程目录改名 **`proj-m2`**
- 证据目录：`docs/review/m2-20261202/evidence/`

## 0. 结论

**FAIL（有条件）**：代码级闸门闭环与 F1/F2/F3/F5/F6/F7/F8 收口**属实且可用**（110 例单测全绿、真机 alarm 单条、N3 四字段不变）；
但 **S1–S17 矩阵 12/17 行没有可执行证据**（8 行指向不存在的 `device.*` instrumentation 测试，3 行命令里的类/方法不存在，1 行是 M4 的测试），
且 **N9 的「六类 Skip 零写」只覆盖 2 类**（OFFLINE / DEBOUNCED），F4 的自比式断言**仍在原地**（只是换了写法）。按「缺行或证据不硬即 FAIL」判不通过。

## 1. 构建与单测（快照内，非就地）

```
gw <snap>/proj-m2 :app:assembleDebug --rerun-tasks   → ASSEMBLE_EXIT=0（38 tasks executed）
gw <snap>/proj-m2 :app:testDebugUnitTest --rerun     → TEST_EXIT=0
```

`evidence/02-test-summary.txt`：**TOTAL tests=110 skipped=1 failures=0 errors=0**（`RealApiProbeTest` 默认 skip，符合设计；与 lead 给的基线 110 一致）。

## 2. F1–F8 闭环核对（读代码 + 单测）

| # | 上一轮缺陷 | 本轮证据 | 判定 |
|---|---|---|---|
| F1 | alarm 直连 `refreshOnce`、闸门零调用、`lastAttemptAt` 零写点 | `AlarmReceiver.kt:22` → `refreshCoordinator.request(SCHEDULED)`（只入队）；唯一出网点 `RefreshCoordinator.kt:61-89`：`shouldRun` 判 → `:75` 同一 `update` 写 `lastAttemptAt` → `:77` 直接 POST → `:100` `onSuccess` 写 `lastSuccessAt` → `:101` 才写 `FlowSummary`；`CoordinatorFlowTest#run_recordsWriteOrder_attemptThenPost_thenSuccessThenSummary` / `#run_doesNotWriteFetchedAtBeforeScheduleState` 用事件序断言（我实跑该命令 EXIT=0） | **闭环 ✓** |
| F2 | 重排被 `withTimeoutOrNull` 包住会静默断链 | `ReceiverJobs.kt:50-56` `rescheduleAlarmWithBudget()`：超预算 `Log.e` + **无预算兜底再 set 一次**；`AlarmReceiver.kt:24-26` finally 里调用 | **闭环 ✓** |
| F3 | 每次新建 scope、cast 失败不 finish | `ReceiverJobs.kt:22-44` 统一骨架：`app.graph.scope.launch`、`as?` 失败立即 `pending.finish()`、`CancellationException` 上抛、`finish()` 在 finally | **闭环 ✓** |
| F4 | N9 反向断言是自比式、缺 2 类 Skip | **未真修**：`RefreshGateTest.kt:129-165` 仍是 `snapshot = listOf(case.state…)` 与 `listOf(case.state…)` 自己比自己（等价于恒真），注释写「状态层」但断言对象没变；六类用例表已补齐 QUIET_HOURS/TOO_SOON，真正「零写」证据只有 `CoordinatorFlowTest#skip_offline_writesNothing_andNeverPosts` 与 `#skip_debounced_insideThirtySeconds_writesNothing`（**2/6**） | **FAIL（见 M2-1）** |
| F5 | recovered 在无凭据时也置真 | `ScheduleStateStore.kt:62-81`：`recovered.set(true)` 移到 `importId != null` 分支内 | **闭环 ✓** |
| F6 | `nextAlarmAt` 落盘与 set\* 的时序未定 | `AlarmScheduler.kt:70` 仍是 set\* 后写 `nextAlarmAt`；`988ae35` 在文档里定案（以系统侧为准），代码与定案一致 | **已定案 ✓** |
| F7 | `isQuietHours(earliest, true, zone)` 硬编码 true | `AlarmScheduler.kt:29` 改成传 `state.quietHoursEnabled` | **闭环 ✓** |
| F8 | 复位字段组三处重复 | `Models.kt:114` `resetAfterImport` / `:123` `resetAfterCorruption`，被 `ScheduleStateStore.kt:74,98`、`ImportScreen.kt:59` 复用 | **闭环 ✓** |

## 3. 验收门逐条（命令 + 断言 + 证据）

### N9：Skip 零写 + alarm 单条

- **真机**（`evidence/07-N9-alarm.txt`、`07-N9-state-now.json`）：
  ```
  adb -s 10AG960U320021M shell dumpsys alarm | grep -E "^\s+(RTC_WAKEUP|ELAPSED) #.*com\.keke\.telecomflow"
  → 1 条（RTC_WAKEUP origWhen 1796220171841 = 2026-12-02 22:02:51.841 CST，setAtTime 21:52:39）
  pb nextAlarmAt = 2026-12-02T14:02:51.841325Z → 与 dumpsys origWhen 毫秒级一致
  设备时间 21:55:55 → when - now ≈ 6m56s ≥ 30s ✓
  ```
- **单测**：6 类 Skip 的 *verdict* 全覆盖（`allSkipReasons_keepLastAttemptAt`），但「四字段零写」的真断言只有 OFFLINE/DEBOUNCED 两类（见 F4）→ **N9 状态层 2/6，FAIL**。

### N3：离线零请求 + 四字段不变（真机，真实触发）

```
adb shell svc wifi disable; adb shell svc data disable        # 断网（不用飞行模式，保留来电）
adb shell am broadcast -a com.keke.telecomflow.action.MANUAL_REFRESH \
        -n com.keke.telecomflow/.alarm.ManualRefreshReceiver   # → Broadcast completed: result=0
sleep 10 → run-as cat files/datastore/schedule.preferences_pb → pb_state.py
```
前后四字段（`evidence/06-N3-before.txt` / `06-N3-after.txt`）**逐字段相同**：
`lastAttemptAt=2026-12-02T13:47:51.841325Z`、`lastSuccessAt=同上`、`failStreak=0`、`nextEligibleAt=null` → **N3 PASS**。
（注：先前用 `am broadcast -a BOOT_COMPLETED` 被系统拒绝——`SecurityException: not allowed to send broadcast`，已改用 MANUAL 显式组件触发；该失败尝试见会话记录，未计入证据。）

### N1：静默期零出网

- 单测：`RefreshGateTest#quietHours_blocksScheduled_allowsManual` 实跑 **EXIT=0**（注入 03:00 → `SCHEDULED` 得 `Skip(QUIET_HOURS)`，`MANUAL` 得 `Run`）。
- 真机：当前 21:55 不在静默窗，**未修改设备时钟**（用户自用机，改时间会污染后续调度数据），故「静默窗真机零出网」未观测；改为断言闭环：`nextAlarmAt = lastSuccessAt + baseInterval = 22:02:51` 与 dumpsys 一致。→ **单测 PASS / 真机窗口未验（非阻断，已在下方未验证项声明）**。

### N2：通知语义

```
adb shell dumpsys notification --noredact | grep -E "NotificationRecord\(.*pkg=com\.keke\.telecomflow"
→ 1 条：id=1001 channel=flow_ongoing flags=ONGOING_EVENT|ONLY_ALERT_ONCE actions=1（有刷新 action）
adb shell dumpsys activity services com.keke.telecomflow → 0 个 ServiceRecord（无前台服务）
权限：POST_NOTIFICATIONS granted=true（21:51 时曾为拒绝→降级，21:5x 已授权）
```
调度同时存活：alarm 单条 + `lastSuccessAt=21:47:51`。→ **通知开链路 PASS**；**「开关关」侧未验证**（需 UI 切换 + 再触发；本轮设备被第三方使用时段无法稳定操作，见 M2-4）。

## 4. S1–S17 矩阵逐行核对（FAIL 主因）

判定方法：把 §9.1 表里**每一行的命令原样跑一遍**（`evidence/05-S-matrix-unit-commands.txt`），并检查 `device.*` 测试在本快照是否存在（`app/src/` 下**没有 androidTest 源集**，`find …/androidTest` 为空）。

| 行 | 表里的证据 | 实测 | 判定 |
|---|---|---|---|
| S1 | `device.NotificationSwitchTest#ongoingNotificationVisibleWithRefreshAction` | androidTest 源集不存在；真机仅间接看到通知 id=1001/actions=1 | **FAIL（缺测试）** |
| S2 | `device.NotificationSwitchTest#notificationOffKeepsScheduling` | 同上，且开关关侧未执行 | **FAIL（缺测试）** |
| S3 | `gate.RefreshGateTest#quietHours_blocksScheduled_allowsManual` | EXIT=0 | **PASS** |
| S4 | `gate.RefreshGateTest#outsideQuietHours_scheduledRuns` | EXIT=0 | **PASS** |
| S5 | `gate.RefreshGateTest#offline_returnsOfflineSkip` | EXIT=0 | **PASS** |
| S6 | 断言列 `CoordinatorFlowTest#x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt`；命令列 `#x201_setsNeedsReimportOnce_withoutBackoff` | 两个方法名都**不存在**，命令 `EXIT=1 NO_TESTS_FOUND` | **FAIL（表内自相矛盾 + 无测试）** |
| S7 | `device.AlarmChainTest#intervalDistributionRecorded` | androidTest 不存在 | **FAIL** |
| S8 | `device.BackgroundForegroundTest#resumeDoesNotRescheduleAlarm` | androidTest 不存在 | **FAIL** |
| S9 | `plan.PlanCalculatorTest#totalZeroOrNull_noDivision` | 类不存在（M4 未到），`EXIT=1` | **FAIL** |
| S10 | `device.PermissionTest#deniedFallsBackToWidgetOnly` | androidTest 不存在 | **FAIL** |
| S11 | `gate.RefreshGateTest#firstInstall_nullTimestamps_noTooSoon` | EXIT=0 | **PASS** |
| S12 | 命令 `--tests "com.keke.telecomflow.parser.FlowParserTest.missingNodes_areNull"` | 包名错（实际 `data.FlowParserTest`），命令 `EXIT=1`；方法本体存在 | **FAIL（命令不可执行）** |
| S13 | `device.AlarmChainTest#exactAlarmRevoked_fallsBack` | androidTest 不存在 | **FAIL** |
| S14 | `device.ProcessDeathTest#noCallbackAfterProcessDeath` | androidTest 不存在 | **FAIL** |
| S15 | `device.ManualAppendTest#manualAppendRespectsDebounce` | androidTest 不存在 | **FAIL** |
| S16 | `parser.PayloadParserTest#invalidPayloads_rejected` | 包名错且方法名不存在（只有 `malformedJson_isRejected` 等 8 个单项），`EXIT=1` | **FAIL** |
| S17 | `gate.RefreshGateTest#clockRewound_skipsTimeChecks` | EXIT=0 | **PASS** |

**统计：PASS 5 / FAIL 12（S1,S2,S6,S7,S8,S9,S10,S12,S13,S14,S15,S16）。**

## 5. 发现

| # | 等级 | 位置 | 问题 | 回退项 |
|---|---|---|---|---|
| M2-1 | HIGH | `gate/RefreshGateTest.kt:129-165` | F4 的「N9 六类零写」仍未真验：断言仍是同一 state 自比（换写法不换语义），且 QUIET_HOURS/NEEDS_REIMPORT/BACKOFF/TOO_SOON 四类没有「store 未被写」的证据 | 在 `CoordinatorFlowTest` 里对四类补 `skip_*_writesNothing`（用现成的 fake store 断言 `update` 调用次数为 0），删掉 GateTest 里的自比断言（纯函数不需要它） |
| M2-2 | HIGH | `IMPLEMENTATION.md` §9.1（`:4319-4335`） | 17 行里 8 行指向不存在的 `device.*` 测试；`app/src/androidTest/` 在 b4af9df **完全不存在**（工作树里只有未提交的同名目录）。矩阵作为验收凭据不可用 | 要么把 device 测试源集提交并跑 `connectedDebugAndroidTest`，要么把未交付的 S 行标成「M3 回填」并移出 M2 矩阵 |
| M2-3 | MEDIUM | §9.1 S6 / S12 / S16 | 表内自相矛盾（S6 断言列与命令列是两个都不存在的方法名）；S12/S16 用 `parser.` 包名，真实包是 `data.`，按表执行必然 `No tests found` | 按实际类名重写命令，并在 CI 里跑一遍矩阵命令（脚本文本化，避免再出现「表里有、命令跑不通」） |
| M2-4 | MEDIUM（设备） | N2「开关关」侧 | 本轮只验证了「通知开 → 1 条常驻通知 + 0 个前台服务 + 调度存活」；关掉开关后再触发的对照没做成（设备被第三方相机/通话占用） | 设备空闲时用设置页开关做一次「关 → 触发 → 无通知且 `lastAttemptAt` 仍更新」的对照；S1 的可见性证据同批补 |
| M2-5 | LOW | 真机 N3 触发方式 | `am broadcast -a BOOT_COMPLETED` 会被系统拒绝（`SecurityException`，shell 无权限），文档 §9.3 若照抄这条命令会得到「假通过」 | 文档里的 BOOT 触发改成需要系统签名/或明确标注「仅能由系统触发」；M3 的 device 测试应在 instrumentation 里直接调 `BootReceiver.onReceive` |

## 6. 清单外发现

**读取的数据流**：`AlarmReceiver.onReceive` → `runInGraph`（graph.scope）→ `RefreshCoordinator.request(SCHEDULED)`（初判 + `enqueueOnce`）→ WorkManager（`KEEP`/`APPEND_OR_REPLACE`）→ `RefreshWorker.doWork` → `RefreshCoordinator.runOnce`（权威闸门 → 同事务写 `lastAttemptAt` → POST → 成功先 `lastSuccessAt` 后 `FlowSummary` → `rescheduleAlarm()`）→ `AlarmScheduler.schedule`（候选 → set* → 落 `nextAlarmAt`）。旁路读了 `OngoingNotifier`/`RefreshNotifier` 的开关判定与 `SettingsScreen` 的写点。

**类同缺陷扫描**：
- 同名字段：`notificationsEnabled` 有 2 个写点（`AppGraph.kt:99` 设置页入口 + `ScheduleStateStore.write` 持久化），与 `quietHoursEnabled`/`exactAlarmEnabled` 完全同构 ✓；`lastAttemptAt` 在 M2 后**唯一写点** = `RefreshCoordinator.kt:75` ✓（上一轮是 0 个）。
- 同判定分支：`shouldRun` 仍是「PLAN §7.2 伪码 + RefreshGate.kt」两份定义（上一轮已建议收敛，本轮仍未处理）；`AlarmScheduler.nextAlarmCandidate` 同样与 PLAN 代码块两份。
- 同状态写点：`recoverIfNeeded` / `ImportScreen` / `markAuthCorrupted` / `onSuccess` 现在都走 `resetAfterImport` / `resetAfterCorruption` ✓（F8 闭环），但 `Backoff.onSuccess` 里仍有 `needsReimport = false` 的独立复位（与 F8 的复位函数语义重叠，冗余但无害）。
- 真机侧另发现：`notificationsEnabled` 在 21:47→21:55 之间出现过 true→false→true 的变化，起因是我为打开设置页做的一次 UI tap 可能落在开关上（非应用缺陷，但说明「设置页开关是真能写状态」的副作用已生效）。

## 7. 未验证

- N1 真机静默窗（00:00–07:00）零出网：不改设备时钟无法在 22:xx 观测；仅有注入 03:00 的单测证据。
- N2「通知关」侧、S1 通知可见性（lead 已说明由用户稍后手工导入时补）。
- N4（X201）真机侧：需要一次真实 token 失效，未制造。
- 8 个 `device.*` instrumentation 用例（源集未提交）。

## 8. 建议（收口顺序）

1. **M2-2 优先**：把 device 测试源集提交（或把未交付的 S 行明确降级到 M3），否则 §9.1 矩阵不能作为 M2 通过凭据。
2. **M2-1**：四类 Skip 的零写断言补进 `CoordinatorFlowTest`（有 fake store，改动小），然后删掉 GateTest 的自比断言。
3. **M2-3**：矩阵命令文本化（`tools/run_s_matrix.sh`），CI/本地一条命令跑完 17 行，杜绝「表里有、跑不通」。
4. **M2-5**：把 §9.3 里的 BOOT 触发命令加注释说明 shell 无权发送，避免后续验收照抄得出假阳性。
