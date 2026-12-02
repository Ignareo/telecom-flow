# M3 + M4 完工 gate：独立验收（commit d7a5d77）

- 验收人：verifier（判断档；只读复核 + 真机只读取证，不采信实施者回执）
- 被验提交：`d7a5d77`（= `1e3b9fa` M3+M4 + `d7a5d77` R1 去自比断言）
- 快照：`git archive d7a5d77` → `docs/review/m3m4-20261202/verify/snap-d7a5d77/`（目录不改名）
- 证据：`docs/review/m3m4-20261202/evidence/`

## 0. 结论

**PASS（含 1 条 MEDIUM 文档过时 + 3 条 LOW/INFO）**。M4 计算层与快照规则、M3 双热区与「刷新键不打开 App」硬判据均实测通过；
唯一不硬的是 §9.1 的 **N5 行仍标「M3 回填 / 计算层未落地」**，而计算层早已在 M4 落地并有对应单测——矩阵标注需要跟上（不涉及代码）。

## 1. 构建与单测

```
gw <snap>/android :app:assembleDebug --rerun-tasks   → ASSEMBLE_EXIT=0（38 tasks executed）
gw <snap>/android :app:testDebugUnitTest --rerun     → TEST_EXIT=0
```
`evidence/05-test-summary.txt`：**TOTAL tests=151 skipped=1 failures=0 errors=0**（与 lead 给的基线 151 一致；新增 `PlanCalculatorTest 17` + `SnapshotStoreTest 15`）。

## 2. M4 计算正确性（手算 vs 断言）

统一取 `now = 2026-12-17T04:00Z` → CN 12-17 12:00，`daysInMonth=31`，`elapsed = 16 + 12/24 = 16.5`，`timePct = 16.5/31 = 0.532258`。

| 组 | 手算 | 代码/测试断言 | 判定 |
|---|---|---|---|
| 偏差三档 | `timePct-0.05 → deviation -0.05`；`+0.10`；`+0.20` | `AMPLE` / `SLIGHTLY_FAST` / `FAST`（`deviationBands_mapToLevels`，实跑 EXIT=0）；阈值 `SLIGHTLY_FAST_THRESHOLD=0.15`，`<= 0.15` 判略快，与 PLAN §11.2 一致 | ✓（边界 0.15 未单测，见 W2） |
| 日均可用 | `3_100_000 KB / (31-16.5=14.5) = 213,793.1` | `dailyAllowance_scalesWithRemainingDays` 断言 `>100_000` ✓；月末 `remain<0.5` → `null`（`2026-12-31T12:00Z` → elapsed 30.5，remain 0.5，边界按 `<0.5` 不触发） | ✓ |
| 预测/用尽日 | 已用 9GB / 余 1GB：`rate=9/16.5=0.5454GB/天`，`projectedBalance = 1-0.5454×14.5 = -6.909 < 0` → `exhaustDate = today + max(1, (1/0.5454)=1) = +1 天` | `forecast_value_and_exhaustDate` 断言 `exhaustDate != null` 且文案以「按当前速度，预计」开头 | ✓ |
| null / 0 | `commonTotalKb == null` → `NOT_APPLICABLE`、派生文案「—」；`total == 0` → `NOT_APPLICABLE` 且预测走「按量计费/不限量，无预测」 | `totalNull_…` / `totalZero_isNotApplicable_noDivision` / `nullAndZero_produceDistinguishableTexts_andNoNonFinite`（含 `isNaN`/`isInfinite` 断言、`"0GB"` vs `"—"`）；三条实跑 EXIT=0 | ✓ 无 NaN/Infinity，null 与 0 文案可区分 |
| over 优先级 | `over>0` → `OVER` 且 usagePct/deviation 为 null；`over=0`/`null` → 不判超量 | `overTakesPrecedence_evenWhenTotalMissing` / `overZero_isNotOver` / `overNull_isNotOver` 实跑 EXIT=0 | ✓ |
| 月初 | `elapsed < 2` → `TooEarly`「本月初，暂不预测」 | `forecast_tooEarlyOnFirstDay` 实跑 EXIT=0 | ✓ |

## 3. M4 快照规则（对照 PLAN §8）

| 规则 | 代码 | 测试（实跑 EXIT=0） |
|---|---|---|
| first-of-day 不可变 | `SnapshotStore.kt:40` `last.date == incoming.date → Unchanged` | `firstOfDay_sameDate_keepsOriginal` |
| 跨月清空 | `:42` `YearMonth` 不等 → `Reset(CROSS_MONTH)` | `crossMonth_clearsBuffer`、`crossMonth_winsOverAppend` |
| 套餐变更（1MB 噪声 + 5% 派生总量） | `:59` `balanceJump > PLAN_CHANGE_BALANCE_KB`；`:66` `ratio > PLAN_CHANGE_RATIO` | `planChanged_balanceJump_clearsBuffer`、`planChanged_ratioOverFivePercent_clearsBuffer`、`planChanged_previousTotalZero_doesNotDivideByZero` |
| 31 条上限 | `:50` `(buffer + incoming).takeLast(Consts.SNAPSHOT_LIMIT)` | `buffer_neverExceeds31_withinOneMonth` |
| 缺必需数据不写 | `RefreshCoordinator.buildSnapshot`：`commonUsedKb / commonBalanceKb / totalAmountUsedKb` 任一 null → 返回 null，**不用 0 代替** | 代码级（`RefreshCoordinator.kt:122-131`） |
| 趋势提示（4 条/3 日差/1.5×） | `SnapshotRules.trendWarning` | `trend_insufficientBelowFourSnapshots`、`trend_highWhen…`、`trend_nonConsecutiveDays…`、`trend_zeroDelta_insufficient` |

## 4. M3 代码级 + 真机（含用户反馈的硬判据）

代码（`widget/`）：

| 判据 | 证据 | 判定 |
|---|---|---|
| 主体热区 → 打开 App | `FlowWidget.kt:60-61` `.clickable(actionStartActivity<MainActivity>())` | ✓ |
| 刷新键 → 静默 callback | `FlowWidget.kt:84-86` `Image(...).clickable(actionRunCallback<WidgetRefreshCallback>())`；`WidgetRefreshCallback.kt:19` 只 `refreshCoordinator.request(Trigger.MANUAL)`，**无 `startActivity`** | ✓ |
| 组件不自己出网/不读 ScheduleState | `provideGlance` 只读 `flowStore.read()` | ✓ |
| `updatePeriodMillis=0` | `res/xml/flow_widget_info.xml` + `dumpsys appwidget` 实测 `updatePeriodMillis=0` | ✓ |
| Receiver 注册 + meta-data | Manifest `.widget.FlowWidgetReceiver` + `android.appwidget.provider → @xml/flow_widget_info` | ✓ |
| 组件刷新只在成功路径 | `RefreshCoordinator.kt:117` `updateWidgets()` 位于 `handleSuccess` 末尾（失败/断网路径不调） | ✓ |

真机（`evidence/02-widget-refresh-test.txt`、`06-appwidget.txt`）：

```
dumpsys appwidget：provider ...FlowWidgetReceiver, min=(28161x10241), updatePeriodMillis=0, resizeMode=3
                   Widgets: [9] id=17 host=com.bbk.launcher2（组件已在桌面）
uiautomator：AppWidgetHostView [107,518][576,700]；刷新键 ImageView 刷新 [500,583][551,634]
刷新键 tap (525,608)：t=2s 时 lastAttemptAt 14:44:09→14:45:50，topResumedActivity 仍为 com.bbk.launcher2/.Launcher
                     logcat 无 "START u0.*telecomflow" / "Displayed com.keke.telecomflow"
正控 主体 tap (200,600)：topResumedActivity=com.keke.telecomflow/.MainActivity，logcat "Displayed … +151ms"
```

→ **用户反馈的「点刷新键打开 App」在本机（bbk.launcher2 + d7a5d77 构建）未复现**：刷新键静默且状态更新，主体才打开 App。见 W3。

## 5. S9 / S12 / N5 / N10 / N13（逐条实跑）

| 编号 | 命令（§9.1） | 结果 |
|---|---|---|
| S9 | `--tests "com.keke.telecomflow.plan.PlanCalculatorTest.totalZero_isNotApplicable_noDivision"`（同族 3 条一并跑） | EXIT=0 / NO_TESTS=0 |
| S12 | `--tests "com.keke.telecomflow.data.FlowParserTest.missingNodes_areNull"` | EXIT=0 / NO_TESTS=0 |
| N10 | 同上 | EXIT=0 / NO_TESTS=0 |
| N13 | `--tests "…PlanCalculatorTest.overTakesPrecedence_evenWhenTotalMissing"` + 反例 `overZero_isNotOver` / `overNull_isNotOver` | EXIT=0 / NO_TESTS=0 |
| N5 | 矩阵仍写「M3 回填 / —（M3 交付时填）」 | **见 W1（矩阵过时）** |

`evidence/04-M4-tests.txt`：14 条命令全部 `EXIT=0 NO_TESTS=0`。

## 6. HomeScreen 是否纯消费计算层

`HomeScreen.kt:149-154` 只调用 `PlanCalculator.daysInMonth / elapsedDays`、`PlanStatus.evaluate`、`PlanCalculator.dailyAllowanceKb / forecastState`、`SnapshotRules.trendWarning`，文案走 `PlanCalculator.statusLabel / usageLine / allowanceLine`；
`grep -nE "/ *1024|toDouble\(\) *\/|daysInMonth"` 在 `HomeScreen.kt` 中**只命中上述调用行**，UI 内没有第二套算术 ✓。

## 7. 发现

| # | 等级 | 位置 | 问题 | 建议 |
|---|---|---|---|---|
| W1 | MEDIUM（文档过时） | `IMPLEMENTATION.md` §9.1 N5 行（`:4404`） | 仍写「M3 回填 / 单测（M3 交付）/ —（M3 交付时填）」，但 M4 计算层已落地：`PlanCalculatorTest.nullAndZero_produceDistinguishableTexts_andNoNonFinite` 正是 N5 的断言点且已实跑通过 | 把 N5 改成 `M4` + 真实用例名，与 S9 行合并说明 |
| W2 | LOW | `PlanCalculatorTest.deviationBands_mapToLevels`（`:127-137`） | 只测 `-0.05 / +0.10 / +0.20` 三档，**没有恰好 `deviation == 0.15` 的边界用例**；代码 `<= 0.15 → SLIGHTLY_FAST` 与 PLAN 一致，但边界没有断言锁死 | 补一条 `deviation == 0.15` → `SLIGHTLY_FAST`、`0.1500001` → `FAST` |
| W3 | LOW（真机差异） | `widget/FlowWidget.kt:60`（d7a5d77） | d7a5d77 是**嵌套热区**：外层 `Column(fillMaxSize).clickable(actionStartActivity)` 包住内层 `Image.clickable(actionRunCallback)`。本机 bbk.launcher2 上行为正确（刷新键不打开 App），但嵌套热区在部分启动器上确实会被父级 action 吃掉——与用户反馈吻合。工作树里实施者已改成两个平级热区（未提交） | 以「平级热区」版本为最终交付；本轮 gate 结论对 d7a5d77 有效，但建议在 M3 收口 commit 里明确写「修复用户反馈」 |
| W4 | INFO（取证方法） | 真机刷新键 | 第一次点刷新键后 8 s 内状态未变（WorkManager 首次调度热身），第二次 2 s 内更新；**单次 sleep 取证会误判** | 真机取证统一用「轮询 pb 变更 + 上限 30 s」的脚本（`tools/probe_device.sh state` 可复用） |
| W5 | INFO | `res/xml/flow_widget_info.xml` | 只声明 `targetCellWidth/Height=2x1` + `resizeMode=horizontal|vertical`；4×1 靠拉伸，没有单独的 4×1 布局/尺寸声明。PLAN §10 要求 2×1 与 4×1 两种形态 | 若 M5 真机截图确认 4×1 拉伸后可读，则无需改；否则补 `minResizeHeight` 或单独 `previewLayout` |

## 8. 清单外发现

**读取的数据流**：`RefreshCoordinator.handleSuccess` → `buildSnapshot`（三字段齐全才写）→ `recordSnapshot`（`SnapshotStore.append` → first-of-day / 跨月 / 套餐变更 / 31 上限）→ `notifier.update` → `updateWidgets()` → `WidgetUpdater.updateAll` → `FlowWidget.provideGlance` → `flowStore.read()` → `gbText/agoText`（与首页共用同一套显示函数）。计算层：`HomeScreen` → `PlanCalculator.elapsedDays / dailyAllowanceKb / forecastState` + `PlanStatus.evaluate` + `SnapshotRules.trendWarning`。

**类同缺陷扫描**：
- 同名字段：`commonTotalKb`（`FlowSummary` 派生属性）被 `PlanStatus.evaluate`、`forecastState`、`usageLine` 三处读，均为 `null` 分支判断，无 0 兜底 ✓。
- 同判定分支：偏差三档阈值只在 `SLIGHTLY_FAST_THRESHOLD` 一处定义 ✓；但边界值无测试（W2）。
- 同状态写点：快照只在 `handleSuccess` 一条路径写 ✓；组件更新只在 `:117` 一处调 ✓。
- 显示层：组件与首页共用 `gbText/agoText`，与 M1 定的 D2/D3 口径一致 ✓。

## 9. 未验证

- 4×1 形态的桌面实际渲染（只验证了 provider 声明 + `targetCellWidth/Height` + 可拉伸 resizeMode；需真机截图确认拉伸后不截断）。
- 组件在「无数据（首装）」与「断网保留上次值」两种态的真实渲染（代码路径 `summary == null → gbText() = "—"`、失败不 `updateAll` 已读，未做真机对照）。
- 桌面启动器差异（只在 bbk.launcher2 上验证过热区；用户反馈可能来自另一启动器页面/另一版构建）。
- 用户后续手工「把组件加到桌面」的额外形态（本机已有 id=17 实例，覆盖了 2×1 场景）。
