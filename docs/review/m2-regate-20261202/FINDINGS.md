# M2 gate 重跑：d24d801（M2-1…M2-5 闭环复核）

- 验收人：verifier（判断档；独立复核，不采信实施者回执）
- 被验提交：`d24d801`（fix(M2 gate): N9 六类零写断言 + S 矩阵可执行 + S2 关侧真机 + BOOT 文档纠偏）
- 快照：`git archive d24d801` → `docs/review/m2-regate-20261202/verify/snap-d24d801/`（本轮按任务要求**不改名**；`gw` 缓存键已含路径哈希，实测无碰撞）
- 设备：vivo `10AG960U320021M`（设备侧时间与主机有偏移，所有断言都用 pb/dumpsys 自身时间戳对齐）

## 0. 结论

**PASS**。上一轮判 FAIL 的三条主因全部闭环：

1. **M2-1 闭环**：`CoordinatorFlowTest` 现有 6 个 `skip_*_writesNothing`，统一走 `assertSkipWroteNothing`（`updateCalls==0`、`updates` 为空、`events` 为空、`posts==0`、四字段逐字段相等），Adapter 前一轮的「自比式」断言已从六类用例里删除。
2. **M2-2/M2-3 闭环**：§9.1 改为 26 行、带「阶段 / 证据类型 / 真实命令 / 结论」四列；20 条单测命令**逐条实跑 EXIT=0，0 个 NO_TESTS_FOUND**；3 个 instrumentation 类实跑 `OK(4)/OK(2)/OK(1)`；未落地的 S9 明确标「M3 回填」，不计入 M2 判据。
3. **M2-4 闭环**：S2 关侧我自己在真机复现（关开关 → 触发 → 无通知/无服务/状态仍更新；开回立即重建）。
4. **M2-5 闭环**：`grep -rn "am broadcast -a android.intent.action.BOOT_COMPLETED" PLAN.md IMPLEMENTATION.md` = 0，改为「仅系统可发 + instrumentation 直调 `BootReceiver.onReceive`」。

残留仅 1 条 LOW（`RefreshGateTest.kt:112` 还有一处自比式断言，不在六类 N9 用例里，不影响 N9 判据）与 2 条环境性观察。

## 1. 构建与单测

```
gw <snap>/android :app:assembleDebug --rerun-tasks  → ASSEMBLE_EXIT=0（38 tasks executed）
gw <snap>/android :app:testDebugUnitTest --rerun    → TEST_EXIT=0
```
`evidence/02-test-summary.txt`：**TOTAL tests=117 skipped=1 failures=0 errors=0**（与 lead 给的基线 117 一致；`RealApiProbeTest` 默认 skip）。

## 2. M2-1：六类 Skip 零写（状态层，非自比）

| 项 | 证据 | 判定 |
|---|---|---|
| 六类用例 | `skip_offline_…`、`skip_debounced_…`、`skip_quietHours_…`、`skip_needsReimport_…`、`skip_backoff_…`、`skip_tooSoon_…` 六个 `@Test`（`CoordinatorFlowTest`） | ✓ |
| 统一断言体 | `assertSkipWroteNothing`：`assertEquals("Skip 不得调用 store.update", 0, h.store.updateCalls)`、`assertTrue(h.store.updates.isEmpty())`、`assertTrue(h.events.isEmpty())`、`assertEquals(0, h.posts)`、四字段 `assertEquals(initial.X, after.X)` | ✓ 真断言 |
| 自比式删除 | `RefreshGateTest.allSkipReasons_keepLastAttemptAt` 现在只断言六类 verdict，注释写明「状态层断言落在 CoordinatorFlowTest，纯函数比对状态副本属自比式，已删除」 | ✓ |
| 残留 | `RefreshGateTest.kt:112` `val before = state.lastAttemptAt; … assertEquals(before, state.lastAttemptAt)`（`minLeadFloorAndSkew` 里）仍是自比，但不属六类 N9 用例 | **R1 LOW** |
| 语义一致性 | 六类里 `NEEDS_REIMPORT` 的用例初始 `needsReimport=true`（此时零写）；若初始为 false，Coordinator 会按 PLAN §7.2 点名的例外写一次 `needsReimport`——与契约一致 | 说明性 |

## 3. M2-2 / M2-3：§9.1 矩阵逐行实跑

`evidence/03-s-matrix-unit.txt`（20 行，全部 `EXIT=0 NO_TESTS=0`）：

```
S3 S4 S5 S6 S8 S11 S12 S13 S14 S16 S17 S18 S19 S20 S21 S22 S23 S24 S25 S26  → 全部 EXIT=0，NO_TESTS_FOUND=0
NONZERO_OR_NOTFOUND_COUNT=0
```

- 上一轮 3 条跑不通的已修：S6 现在指向真实方法 `x201_keepsFailStreak_exitsBackoff_promptsOnce_andDoesNotAdvanceAttempt`；S12/S16 改用真实包名 `data.FlowParserTest` / `data.PayloadParserTest`。
- instrumentation 三件（`evidence/05-instrumentation.txt`，用 §9.2 的 `am instrument` 逐类跑）：

```
SettingsEntryTest      → OK (4 tests)  EXIT=0
NotifyPermissionTest   → OK (2 tests)  EXIT=0
ManualAppendTest       → OK (1 test)   EXIT=0
```

- 阶段列：S9 = 「M3 回填 / 计算层未落地，不在 M2 判据内」——已按要求标注，不计入判定。

## 4. M2-4：S2 关侧真机（我自己跑，不采信回执）

| 步骤 | 命令 | 结果 | 证据 |
|---|---|---|---|
| 基线（通知开） | `run-as … cat files/datastore/schedule.preferences_pb` + `pb_state.py` | `notificationsEnabled=true`、`lastAttemptAt=14:02:02Z`、`nextAlarmAt=14:17:02Z` | `06-S2-baseline.json` |
| 关开关 | 设置页「常驻通知」switch（`[1022,732][1204,900]`）tap → 读 pb | `notificationsEnabled=false` | `07-S2-settings-before.xml` |
| 关侧触发 | 首页「立即刷新」tap（等价 MANUAL，10 s 内完成） | `lastAttemptAt/lastSuccessAt → 14:16:09.493Z`、`nextAlarmAt → 14:31:09.493Z` | `08-S2-off-state.json` |
| 关侧通知/服务 | `dumpsys notification --noredact` / `dumpsys activity services` | **活动通知 0 条**、**ServiceRecord 0 个** | 同上 |
| 关侧 alarm | `dumpsys alarm` | 仅 1 条 `RTC_WAKEUP origWhen 1796221869493`（= 22:31:09.493）== `nextAlarmAt` | `09-S2-alarm.txt` |
| 开回 | 同 switch 再 tap | `notificationsEnabled=true` 且**立即**出现 `id=1001` 通知 | `10-S2-on-notification.txt` |

→ **S2 双侧 PASS；N2 PASS（通知关：无通知 + 无前台服务 + 调度继续）。**

## 5. 其余门复核（上一轮口径）

- **N9**：`dumpsys alarm` 本包仅 1 条；`origWhen 1796221869493` 与 pb `nextAlarmAt` **毫秒级一致**；`when-now` = 15 分钟 ≥ 30 s ✓（`evidence/09-S2-alarm.txt`、`08-S2-off-state.json`）。
- **N3**：断 `svc wifi disable; svc data disable` → 首页「立即刷新」tap → pb 四字段**逐字段不变**（`lastAttemptAt/lastSuccessAt=14:16:09.493670Z`、`failStreak=0`、`nextEligibleAt=null`）；恢复网络 ✓（`11-N3-before.txt` / `11-N3-after.txt`）。
- **N1**：单测 `S3`（注入 03:00 → `Skip(QUIET_HOURS)`，MANUAL → `Run`）EXIT=0；真机静默窗（00:00–07:00）**未观测**（不改设备时钟），见 §7。
- **N2**：见 §4 关侧 + 开侧通知重建。
- **F1–F8 抽验**：`shouldRun` 有 2 个调用点（`RefreshCoordinator.kt:52/65`）；`lastAttemptAt` 唯一写点 `RefreshCoordinator.kt:75`；成功写序 `:100 onSuccess` → `:101 writeSummary`；F4 见 R1；F2/F3/F5/F6/F7/F8 与上一轮结论一致（本轮 diff 未回退它们，`git show --stat d24d801` 只动 4 个文件）。

## 6. 发现（均不阻断 PASS）

| # | 等级 | 位置 | 问题 | 建议 |
|---|---|---|---|---|
| R1 | LOW | `android/app/src/test/java/com/keke/telecomflow/gate/RefreshGateTest.kt:112` | `minLeadFloorAndSkew` 里还有一处自比式断言（`before = state.lastAttemptAt` 再与自身比较），与本轮「删除自比式」的判据不完全一致；不属六类 N9 用例，故不影响 PASS | 直接删掉这两行，或改成断言 `nextAlarmCandidate(...) >= now + MIN_ALARM_LEAD`（该用例本来就有这条真断言） |
| R2 | INFO（环境） | Gradle `:app:connectedDebugAndroidTest` | 本机跑不通：`Could not download com.android.tools.androidtest:android-test-engine:1.0.8` / `test-result-proto:1.0.8`（dl.google.com TLS handshake 被中断）。**不是代码缺陷**：`assembleDebugAndroidTest` EXIT=0，改用 §9.2 的 `am instrument` 直接跑通三件 | CI/本机预置该 AGP 测试依赖，或在 §9.2 注明「connected* 需要该依赖，离线用 am instrument」 |
| R3 | INFO（真机取证方法） | MANUAL 触发路径 | 自定义广播 `MANUAL_REFRESH` 已确认**送达**（`dumpsys activity broadcasts #917/#918 cmp=…ManualRefreshReceiver`），但 WorkManager executor 在 vivo 上 27 s 内未执行；改用 UI「立即刷新」10 s 内完成。若用广播取证容易把「WorkManager 调度延迟」误判成闸门缺陷 | S2/S15 等真机取证统一走 UI 路径，或在命令里加「等待并断言 WorkManager 已执行」的循环 |

## 7. 残留 pending（明确不属于本轮 FAIL）

- **S1**：通知可见性（`id=1001` + `actions=1`）本轮在「开」侧已实测；「权限被拒态」由 `NotifyPermissionTest`（instrumentation OK 2 tests）覆盖，真机权限被拒的端到端未做（需撤销系统权限）。
- **S9**：计算层属 M3/M4，矩阵已标「M3 回填」。
- **N1 真机静默窗**：需要设备时钟进入 00:00–07:00，本轮不改用户设备时钟，故只保留单测证据。
- **N4 真机 X201**：需真实 token 失效，未制造。

## 8. 清单外发现

**读取的数据流**：`AlarmReceiver` → `runInGraph`（`graph.scope`）→ `RefreshCoordinator.request` → `WorkEnqueuer.enqueueOnce` → WorkManager → `RefreshWorker.doWork` → `RefreshCoordinator.runOnce`（`shouldRun` → 同事务写 `lastAttemptAt` → POST → `onSuccess` → `writeSummary`）→ `rescheduleAlarmWithBudget` → `AlarmScheduler.schedule`（候选 → set* → `nextAlarmAt`）。UI 手动路径：`HomeScreen` → `graph.refreshCoordinator.request(MANUAL)`。

**类同缺陷扫描**：
- 同名字段：`lastAttemptAt` 写点仍唯一（`RefreshCoordinator.kt:75`）；`notificationsEnabled` 写点 2 处（设置页 + 持久化），与另两个开关同构 ✓。
- 同判定分支：`shouldRun` 与 PLAN §7.2 伪码仍是两份定义（历史建议，未变）；本轮新增的 `assertSkipWroteNothing` 已成为「Skip 零写」的**单一断言口径**，六个用例共用 ✓（这是本轮最实质的改进）。
- 同状态写点：`resetAfterImport` / `resetAfterCorruption` 仍是唯一复位口径 ✓。

## 9. 复跑清单（一条条可复制）

```bash
source $ANDROID_TOOLCHAIN_HOME/env.sh
S=docs/review/m2-regate-20261202/verify/snap-d24d801
gw $S/android :app:assembleDebug --rerun-tasks          # EXIT=0
gw $S/android :app:testDebugUnitTest --rerun            # 117 tests / 1 skip / 0 fail
while IFS=$'\t' read -r sid cls; do gw $S/android :app:testDebugUnitTest --rerun --tests "$cls"; done < /tmp/unit_cmds.txt
adb -s 10AG960U320021M shell am instrument -w -e class com.keke.telecomflow.device.SettingsEntryTest com.keke.telecomflow.test/androidx.test.runner.AndroidJUnitRunner
```
