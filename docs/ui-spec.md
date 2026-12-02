# ui-spec：显示口径、页面结构与三处展示

显示层只有一个原则：**格式化只有一处实现，界面只消费结果**。
实现文件：`android/app/src/main/java/com/keke/telecomflow/ui/Format.kt`（唯一格式化出口）。
页面：`ui/AppRoot.kt`（三页导航）、`ui/HomeScreen.kt`、`ui/ImportScreen.kt`、`ui/SettingsScreen.kt`。
计算口径：`plan/PlanCalculator.kt`（等级 / 日均 / 预测 / 文案 / 色值），见 `PLAN.md` §11。

## 1. 显示口径 v1.5（唯一实现 `ui/Format.kt`）

规则：**数值与单位之间不留空格**。

| 类别 | 规则 | 示例 |
|---|---|---|
| 流量 ≥ 1 GB | 两位小数、去尾零，单位 `GB` | `77.31GB` / `77.3GB` / `7.23GB` |
| 流量恰好 0 | 显示 `0GB`（不是 `0MB`：运营商给 0 就是"没有剩余"） | `0GB` |
| 流量 < 1 GB 且 > 0 | 整数 `MB`（四舍五入） | `512MB` / `1023MB` / `1024MB`（1023.9 进位） |
| 流量 `null` | 破折号 | `—` |
| 语音 | 整数分钟，无空格 | `6002分钟` |
| 金额 | 原样去尾零 + `元`；空串/空白 → `—`；非数字原样保留 | `5175.1元` / `0元` |
| 百分比 | 四舍五入整数 + `%` | `9%` |
| 时间陈旧度 | `<1 分钟`→`刚刚更新`；`<60`→`N 分钟前`；否则 `N 小时前`；`null`→`尚无数据` | `3 分钟前` |

函数一览（都在 `ui/Format.kt`）：

```kotlin
Long?.flowText(): String      // GB/MB 自适应，唯一实现；kbText()/gbText() 是它的别名
Int?.minuteText(): String     // "6002分钟"；负数按 0
String?.yuanText(): String    // "5175.1元"；null/空串 → "—"
Double?.pctText(): String     // "9%"
Instant?.agoText(now): String // "刚刚更新" / "3 分钟前" / "2 小时前" / "尚无数据"
```

禁止事项：

- 禁止在 UI / 通知 / 小组件里出现 `"%.1f MB"` / `"%.2f GB"` 之类的格式化（历史实现已清除）。
- 禁止 `Double` 参与金额比较或计算（金额是字符串，需要比较时转 `BigDecimal` / 分）。
- 通知与小组件必须调同一组函数，理由见 §6、§7。

## 2. 首页结构（`ui/HomeScreen.kt`）

自上而下：

1. **横幅区**（条件出现，可多条）
2. **主卡片**：剩余通用流量（超大字号）+ 环形进度 + 状态标签 + 「距月底 x天 · 日均可用 y」
   + 「已用 X / 更新时间」+ 「剩余通用语音 / 已用」+ 「当前欠费」+ 专用语音（有则单列）+ 号码
3. **操作行**：「立即刷新」+「导入 token」
4. **反馈文案**（点刷新后的真实结果，见 §3）
5. **计算层卡片 `PlanCard`**：状态标签 + 「已用 x% · 偏差 +y%」+ 预测文案 + 趋势文案
6. **流量包明细列表**：每条 `title` + `leftTitle/leftTitleHh` / `rightTitle/rightTitleHh`

关键实现细节：

- 时间读取一律 `graph.clock.now()`；前台每 30 秒 tick 一次（`NOW_TICK_MILLIS = 30_000`），
  「xx 分钟前」与过期横幅不需重建即可更新。
- 状态色来自 `PlanCalculator.statusColorArgb`，**颜色只是辅助，必须同时有文字标签**。
- 环形进度 = `commonUsedKb / commonTotalKb`（coerce 到 0–1）；`total` 为 `null` 或 `0` 时不画环，显示「进度 —」。
- 「距月底 x 天」= `remainDays.toInt()`（向下取整，`remainDays` 见 §4）。
- `summary == null` 时显示「尚无数据」+ 引导文案（先去导入）。

### 2.1 四类横幅（条件严格互斥/独立）

| 横幅 | 触发条件 | 动作 |
|---|---|---|
| token 需重导入 | `ScheduleState.needsReimport == true` | 「去导入」→ 导入页 |
| 通知已关闭 | `notificationsEnabled == false` | 「去系统设置」 |
| 通知权限被拒 | `notificationsEnabled == true && !notificationGranted` | 「去系统设置」 |
| 数据可能已过期 | `fetchedAt != null && now > fetchedAt + 2 × baseInterval` | 无按钮，只报事实 |

「通知已关闭」与「通知权限被拒」**互斥**（前者优先）：避免同屏两句互相矛盾的话。

## 3. 手动刷新的反馈

`RefreshCoordinator.request(MANUAL)` 返回 `RequestOutcome`，UI 按原因给真实反馈（不无条件说"已提交"）：

| `RequestOutcome` | 文案 |
|---|---|
| `Accepted` | 已提交刷新（结果到达后本页自动更新） |
| `Skipped(DEBOUNCED)` | 刚刚已刷新过，30 秒内不重复请求 |
| `Skipped(OFFLINE)` | 当前离线，刷新已跳过 |
| `Skipped(NEEDS_REIMPORT)` | token 已失效，请先重新导入 |
| 其它 `Skipped` | 刷新已跳过（原因枚举名） |

## 4. 计算口径（消费方视角）

| 量 | 公式 / 判据 | 缺失时 |
|---|---|---|
| `daysInMonth` | `now.atZone(CN_ZONE).toLocalDate().lengthOfMonth()` | — |
| `elapsedDays` | `(dayOfMonth - 1) + secondsOfDay / 86400.0`（**分数**，非整数日期） | — |
| `remainDays` | `daysInMonth - elapsedDays` | — |
| 日均可用 | `commonBalanceKb / remainDays`，仅当 `remainDays >= 0.5` 且 `common*` 齐全 | `—`（`日均可用 —`） |
| 状态等级 | 见下 | `不适用` |
| 月底预测 | `ratePerDay = used / max(elapsedDays, 0.5)`；`预计 = used + rate*remain`、`预计剩余 = balance - rate*remain` | 见下表 |

状态等级判定顺序固定（只有 `PlanStatus.evaluate` 一处实现）：

| 条件 | 等级 | 文案 | 颜色（ARGB） |
|---|---|---|---|
| `commonOverKb != null && > 0` | `OVER` | 已超量 | `0xFFC62828` 红 |
| `commonTotalKb == null` 或 `== 0` 或 `commonUsedKb == null` | `NOT_APPLICABLE` | 不适用 | `0xFF757575` 灰 |
| 偏差 ≤ 0 | `AMPLE` | 充裕 | `0xFF2E7D32` 绿 |
| 0 < 偏差 ≤ 0.15 | `SLIGHTLY_FAST` | 略快 | `0xFFF9A825` 黄 |
| 偏差 > 0.15 | `FAST` | 偏快 | `0xFFEF6C00` 橙 |

预测文案分支（`PlanCalculator.forecastText`）：

| 状态 | 文案 |
|---|---|
| `NoTotal`（缺字段 / `total` 为 null） | 数据不完整，暂不预测 |
| `Metered`（接口**明确**给 `total == 0`） | 按量计费/不限量，无预测 |
| `TooEarly`（`elapsedDays < 2`） | 本月初，暂不预测 |
| `MonthAlmostOver`（`remainDays < 0.5`） | 本月剩余不足半天 |
| `Value(exhaustDate != null)` | 按当前速度，预计 M 月 D 日左右用尽 |
| `Value(exhaustDate == null)` | 按当前速度，月底剩余约 x GB |

趋势文案（`PlanCalculator.trendText`）：`HIGH` 最近 3 天用量偏高 / `NORMAL` 最近 3 天用量正常 /
`UNKNOWN` 日均可用未知无法比较 / `INSUFFICIENT` 快照不足，暂不评估趋势。

## 5. 设置页（`ui/SettingsScreen.kt`）

实际渲染项（自上而下）：

| 项 | 行为 |
|---|---|
| 刷新间隔 | 15 / 30 / 60 分钟三按钮，当前值按钮禁用；写入 `AppGraph.applyInterval` |
| 夜间静默 `0:00–7:00` | 开关；写入 `setQuietHours` |
| 常驻通知 | 开关；关闭时显示"不建常驻通知、不启前台服务，但定时刷新继续"；开启且无权限时显示降级说明 +「去系统设置开启通知」 |
| 精确刷新（需系统授权） | 开关 + 「打开精确闹钟授权页」；实时标注"可用 / 已回落 `setAndAllowWhileIdle`" |
| 电池优化白名单引导 | 只跳系统列表页，不静默申请 |
| 重新导入 token | 跳导入页；`needsReimport` 时附说明 |
| 调度状态只读区 | 下次 alarm / 最近出网 / 最近成功 / 失败计数 / 退避至（`MM-dd HH:mm:ss`） |

> 事实源说明：`PLAN.md` §9 计划里的「小组件尺寸」「关于」两项**当前未实现**（设置页无对应控件）。
> 以代码为准；要加就同步改 PLAN 与本文件。

## 6. 常驻通知（`notify/OngoingNotifier.kt`）

- `NotificationManager.notify()` + `setOngoing(true)`，channel `flow_ongoing`（`IMPORTANCE_LOW`，无角标），
  **不使用前台服务**。标题「剩余通用流量 x」（`flowText()`），正文「上次更新：xx 分钟前」（`agoText()`）。
- 点击通知 → 打开 App；action「刷新」→ `ManualRefreshReceiver`（`MANUAL`，**不启动 App**）。
- 开关三态由纯函数 `notifyAction(enabled, canPost)` 一处判定：

| 输入 | 动作 | 结果 |
|---|---|---|
| `enabled=false` | `CANCEL` | 取消已有通知，不重建 |
| `enabled=true && canPost=true` | `SHOW` | 展示/更新常驻通知 |
| `enabled=true && canPost=false` | `SKIP_PERMISSION_DENIED` | 按"关"降级：`cancel()` + 一条日志，**绝不**调权限请求 |

权限语义（`POST_NOTIFICATIONS`，Android 13+）：

- 只在**前台 Activity 可见**时申请：首次开启开关、或首次刷新成功后由 `MainActivity` 发起一次。
- 后台 Worker 只**检测**授权状态并降级；被拒后不反复弹窗，改由首页横幅与设置页给入口与说明。
- 通知权限状态**不影响** `ScheduleState` 与 `AlarmScheduler`。

## 7. 桌面小组件（`widget/FlowWidget.kt`）

- Glance 单 provider，默认落位 2×1（`targetCellWidth/Height = 2/1`，`minWidth 110dp` / `minHeight 40dp`），
  横向可拉到 4×1（`resizeMode = horizontal|vertical`）；**不为 4×1 另建 provider**。
- `updatePeriodMillis="0"`：系统不周期调度，刷新只由 Worker 成功路径 `updateAll()` 与刷新键触发。
- 只读 `FlowStore`：断网保留上次值；组件自己**不出网**、不读 `ScheduleState`。
- **两个热区必须平级**：

| 热区 | 实现 | 行为 |
|---|---|---|
| 左侧信息区（`defaultWeight`） | `actionStartActivity<MainActivity>()` | 打开 App 首页 |
| 右上刷新图标 | `actionRunCallback<WidgetRefreshCallback>()` | 静默 `MANUAL`，不打开 App、不闪屏 |

> 历史坑：外层容器挂 `clickable` 会让子热区被父级 action 吃掉（点刷新键变成打开 App）。
> 现在外层不挂 clickable，左列只占权重宽度，不用 `fillMaxSize`。

## 8. 导入页（`ui/ImportScreen.kt`）

- 唯一入口：一个多行文本框 + 「导入」按钮。提示语明确"把电脑端 get_token.py 打印的 JSON 粘贴到这里（唯一导入路径）"。
- 点导入立即调 `PayloadParser.parse(text, now)`：
  - `Rejected` → 显示 `字段 + 原因`，**旧凭据保持原样**，页面不清空（便于修正重试）。
  - `Ok` → 写凭据 → 复位调度状态 → 立即重排 alarm → 显示「已导入号码」+ 可选警告（可选字段回落提示）→ 清空输入框。
- **剪贴板清理规则**：仅当当前主剪贴板文本与刚导入的 JSON **全等**时才 `clearPrimaryClip()`；
  内容不同则不动（避免清掉用户其它内容）。
- 不读取剪贴板自动填充、不请求剪贴板权限：自动化导入不可靠（设备输入法会把 `"`/`:` 变成智能标点），
  这是已知限制而非缺陷。

## 9. 0 / null / 缺失三态（最容易出错的展示语义）

| 来源 | 含义 | 原值展示 | 派生量（进度环 / 百分比 / 偏差 / 日均 / 预测） |
|---|---|---|---|
| 接口明确给 `0` | 已知为零 | `0GB` / `0元` / `0分钟` | `commonTotalKb == 0` → 全部「—」/「不适用」 |
| 字段缺失（`null`） | 未知，不是零 | `—` | 全部「—」，预测「数据不完整，暂不预测」 |
| 分支② 规则推导零 | 文案明确「超出」 | 该条 `balanceKb = 0L` 且 `totalKb = usedKb` | 仅此分支允许 |

三者**不得互相代用**。UI 与公式都只在输入齐全时计算；禁止出现 `NaN` / `Infinity`。

## 10. 主题与图标

- `ui/Theme.kt`：Material3 主题（`Theme.TelecomFlow` 为 Compose 宿主主题）。
- 图标只自绘 vector：`res/drawable/ic_launcher.xml`、`ic_refresh.xml`。
  **禁止** `material-icons-extended`（几 MB，与 6 MB 门禁冲突）。
- 文案集中在 `res/values/strings.xml`（`app_name` / `widget_label` / `widget_description`），
  其余界面文案在 Composable 内直接写中文（单设备自用，不做多语言；`resourceConfigurations` 只留 `zh`）。
