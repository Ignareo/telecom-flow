# ui-spec：显示口径、页面结构与三处展示

显示层只有一个原则：**格式化只有一处实现，界面只消费结果**。
实现文件：`android/app/src/main/java/com/keke/telecomflow/ui/Format.kt`（唯一格式化出口）。
页面：`ui/AppRoot.kt`（三页导航）、`ui/HomeScreen.kt`、`ui/ImportScreen.kt`、`ui/SettingsScreen.kt`。
计算口径：`plan/PlanCalculator.kt`（等级 / 日均 / 预测 / 文案 / 色值），见 `PLAN.md` §11。

## 1. 显示口径 v1.6（唯一实现 `ui/Format.kt`）

规则：**数值与单位之间留一个空格**（v1.6 按设计原型对齐）。

| 类别 | 规则 | 示例 |
|---|---|---|
| 流量 ≥ 1 GB | 两位小数、去尾零，单位 `GB` | `77.31 GB` / `77.3 GB` / `7.23 GB` |
| 流量恰好 0 | 显示 `0 GB`（不是 `0 MB`：运营商给 0 就是"没有剩余"） | `0 GB` |
| 流量 < 1 GB 且 > 0 | 整数 `MB`（四舍五入） | `512 MB` / `1023 MB` / `1024 MB`（1023.9 进位） |
| 流量 `null` | 破折号 | `—` |
| 语音 | 整数分钟 | `6002 分钟` |
| 金额 | 原样去尾零 + `元`；空串/空白 → `—`；非数字原样保留 | `5175.1 元` / `0 元` |
| 百分比 | 一位小数去尾零 + `%`（`pctText`） | `8.8%` / `9%` / `72%` |
| 偏差（带符号） | 一位小数 + 符号 + `%`（`signedPctText`，`Locale.ROOT`） | `+8.5%` / `+0.0%` / `-2.0%` |
| 短信剩余 | 整数 + `条`；接口无短信节点（`null`）→ `运营商未提供`，不写 0 | `100 条` / `运营商未提供` |
| 时间陈旧度 | `<1 分钟`→`刚刚更新`；`<60`→`N 分钟前`；否则 `N 小时前`；`null`→`尚无数据` | `3 分钟前` |
| 带符号流量 | 正 `+`、负 `-`、0 不带符号；内部复用 `<流量>` 口径 | `+1.2 GB` / `-280 MB` / `0 GB` |
| 覆盖 / 已过时长 | `<1 小时`→`不足 1 小时`；`<24`→`N 小时`；否则 `N 天` / `N 天 M 小时`（M=0 省略）；`null`→`—` | `3 天 13 小时` / `不足 1 小时` |

函数一览（都在 `ui/Format.kt`）：

```kotlin
Long?.flowText(): String      // GB/MB 自适应，唯一实现；kbText()/gbText() 是它的别名
Int?.minuteText(): String     // "6002分钟"；负数按 0
String?.yuanText(): String    // "5175.1元"；null/空串 → "—"
Double?.pctText(): String       // "8.8%"（一位小数去尾零）
Double?.signedPctText(): String // "+8.5%" / "-2.0%"（偏差专用）
Int?.smsText(): String          // "100条" / "运营商未提供"
FlowItem.detailLine(): String   // "已用 7.23GB ／ 剩余 77.30GB/84.53GB"
Instant?.agoText(now): String   // "刚刚更新" / "3 分钟前" / "2 小时前" / "尚无数据"
Long?.signedFlowText(): String  // "+1.2 GB" / "-280 MB" / "0 GB" / "—"（本机 vs 账单差值）
Long?.coverageText(hours): String // "不足 1 小时" / "N 小时" / "N 天 M 小时" / "—"
Long?.elapsedText(hours): String  // 与 coverageText 同规则（「本月已过 X」）
```

禁止事项：

- 禁止在 UI / 通知 / 小组件里出现 `"%.1f MB"` / `"%.2f GB"` 之类的格式化（已清除）。
- 百分比同一口径：`PlanCalculator` 只返回 `Double` 与状态，**不得**出现 `String.format` / `"%.1f%%"` 之类字面量；
  用量占比用 `pctText()`、偏差用 `signedPctText()`，唯一消费点是首页「今日已用」行右端的占比
  （不画进度条，不渲染 `Float` 比例文本）。
- 禁止 `Double` 参与金额比较或计算（金额是字符串，需要比较时转 `BigDecimal` / 分）。
- 通知与小组件必须调同一组函数，理由见 §6、§7。

## 2. 首页结构（`ui/HomeScreen.kt`）

信息三层：读数 → 轨道 / 趋势 → 折叠区。自上而下：

1. **横幅区**（条件出现，可多条）
2. **首屏读数**：主数值（60 级，取 `commonBalanceKb`）+ 状态圆点与标签 + 时间；紧跟 `今日已用` + 数值（40 级，琥珀色）
   + 末尾 `ⓘ` 轻气泡（按读数来源披露口径：`LOCAL_WINDOW` →「本机读数（今天 00:00 起）· 含免流/定向与双卡合并，
   可能与电信计费有差异」、`GAP_PLUS_BILL` →「本机暂不可读 · 按今日首条快照前的本机量 + 账单增量估算」、
   `BILL_DELTA` →「本机不可用 · 仅用账单增量（自今日首次刷新起）」；未授权时优先给「去开权限」诊断。
   文案唯一出处 `ui/TodayUsageCaption.kt`）
   与同行右端的已用占比 `pctText()`（30 级）；
   底部一行元信息：套餐总量 + `allowanceLine()`。
   **接口没有 today 字段**：今日读数唯一实现是 `TodayUsageRules.compose()`（`local/TodayUsage.kt`，纯函数），
   **纯本机口径**、四级降级：① 本机 `[今天 00:00, now)`（主路径，`LOCAL_WINDOW`）；② 本机现查不可用 →
   `本机[今天 00:00, 首条快照.at) + (当月累计 − 首条快照月累计)`（`GAP_PLUS_BILL`）；③ 无补量段 → 仅账单增量
   （`BILL_DELTA`）；④ 全不可得 → `—`。本机读数由首页前台实时读（纯内存、零落盘、零出网、5 s 超时、≤1 次/分钟，
   页面不在前台不探）。主路径**不按账单钳制**，只有降级①的组合值 > 当月累计才钳到当月累计。不写 0。
3. **不画进度条**（用户明确要求）：首屏无横向轨道 / 环形进度。`timeProgress` / `exhaustProgress`
   保留为计算层 API，当前无 UI 消费点。
4. **每日用量折线图（v2.4：Y 轴刻度 + 当月 7 格可视区 + 滑动 + 点选）**：
   左侧 **Y 轴列**（宽度按最宽标签自适应、上限 40dp；不随绘图区横向滚动）：1.5dp 竖轴线 + 3 档刻度 `0 / max/2 / max`
   （`max` = 整月点位最大值向上取整到好读值，如 6.49GB → 7GB；标签右对齐、只显示**数字**：
   `Format.axisLabel()` → `7` / `3.2` / `0`，不出现 `G` / `GB` / `M` 单位；标签与轴线间距 4dp）；3 条低对比网格线画在绘图 Canvas 内（y 固定、随 x 滚动）。
   绘图区横轴 = 当月 1 日 → 今天，**一天一格**，
   可视区固定 7 格（第 6 格之后留 1 格空）；默认滚动到**今天落在第 6 格**（天数 ≤ 6 时左对齐不滚动）。
   手指横向拖动看更早的天（只用横向 drag，不影响首页纵向滚动）；纵轴值域按**整月点位最大值**固定，滑动不重算。
   **日期标签画在基线下方**：基线到标签 7dp、标签底距控件底 4dp；每天一个 `M/d` 标签，今天加粗主色。
   图表总高 132dp（绘图 104dp + 标签区 28dp），标签不被裁切。
   **点选**：点图表任意位置取**已算坐标的最近点**（半格内），高亮放大圆点 + 竖向虚线，上方气泡显示「日期 · 数值（本机点附加 `· 本机`）」；
   再点同一点或点空白取消，选中态在重组间保持（`rememberSaveable` 存 epochDay）。
   点选/滑动几何与命中判定全部在 `TrendSeries` 纯函数（`monthChartWindow` / `nearestPoint`），UI 不自己反推。
   图表下方不重复显示「今天 Y」，口径说明（实心点/空心点/断档规则）收进标题旁的 `ⓘ` 轻气泡；
   纯 Canvas 自绘，无新增依赖；趋势判定文案前带图标，仍取 `PlanCalculator.trendText()`。
   **数据源（v2.2）**：点位 = `LocalDailyUsage.merge(billDaily, localDaily)` —— 同一天两者都有取账单差分，
   账单缺该日时取本机 `querySummaryForDevice` 日值，都缺不画点（不补 0）；一天最多一个点。
   本机历史只能回填到**本次开机之后**（更早不可读），连续日统一主色连成一条完整折线，仅断档日**不连线**（本机读数以空心圆点及图下说明区分）；
   覆盖天数在设置页「数据源」区照实显示，不承诺整月历史。
5. **告警行**（原型 `.alert`）：一行 `PlanCalculator.alertText()`，珊瑚左边条 + 7% 淡底 + 右圆角，
   不单独占卡；本月内预计用尽时追加「比月底早 N 天」，跨月 / 无法定位时回落 `forecastText()`。
6. **顶部操作**（原型 `.appbar`）：不再单占一行，主题切换 + 刷新**图标按钮**（唯一手动刷新入口）并入首屏主数值同行右端；
   刷新反馈文案显示在告警行下，见 §3。首页无操作大按钮。
7. **折叠区**（默认全收起，欠费不露，原型 `.fold` / `.kv`）：顶部细线 + 标题 + chevron；
   展开为两列 kv 网格（上标签弱化、下数值加粗）：通用语音（剩余 / 已用）、当前欠费（警示色）、账户余额、
   短信剩余（txt）、套餐总量、专用流量（`specialFlowText`：两值齐全才给「已用 / 剩余」否则 `—`）、专用语音、
   号码（全宽，`maskPhone`：前 3 后 4，中间 ` ···· `）。
   明细每条 `title` + `detailLine()`（`title` 为空 → `—`，`rightTitleEnd` 缺失不追加，无字面量 `null`）。

**容器规范**：首页所有区块均为平面元素（无 Card 阴影），区块间 `HorizontalDivider` 细线分隔；
折叠头行点击切换展开。

关键实现细节：

- 时间读取一律 `graph.clock.now()`；前台每 30 秒 tick 一次（`NOW_TICK_MILLIS = 30_000`），
  「xx 分钟前」与过期横幅不需重建即可更新。
- 状态色来自 `PlanCalculator.statusColorArgb`，**颜色只是辅助，必须同时有文字标签**。
- 深浅双主题默认跟随系统 `isSystemInDarkTheme()`，首页顶部「浅色 / 深色」可手动切换；
  状态用 `rememberSaveable` 存在 UI 会话内（跨配置变更），**不落盘、不动 `ScheduleState`**。
  语义色在 `ui/Theme.kt#AppColors`：玉色=剩余 / 安全、琥珀=今日用量、珊瑚=告警 / 预计用尽。
- `summary == null` 时显示「尚无数据」+ 引导文案（先去导入）。

### 2.1 四类横幅（条件严格互斥/独立）

| 横幅 | 触发条件 | 动作 |
|---|---|---|
| token 需重导入 | `ScheduleState.needsReimport == true` | 「去导入」→ 导入页 |
| 通知已关闭 | `notificationsEnabled == false` | 「去系统设置」 |
| 通知权限被拒 | `notificationsEnabled == true && !notificationGranted` | 「去系统设置」 |
| 数据可能已过期 | `fetchedAt != null && now > fetchedAt + 2 × baseInterval` | 无按钮，只报事实 |

「通知已关闭」与「通知权限被拒」**互斥**（前者优先）：避免同屏两句互相矛盾的话。

### 2.2 「本机已用」卡片（`LocalUsageCard`）

位置：首屏读数之后、趋势卡之前。标题恒为「本机已用（双卡合并）」——本机统计按整机移动网络合并，
无法拆卡，界面不得出现「主卡 / 副卡」措辞，也不承诺「本机读数正确」。

三档状态（映射唯一实现 `LocalUsageCardStateMapper`，纯函数、可单测）：

| 档 | 条件 | 界面 |
|---|---|---|
| 读数 | `displayable == Current` 且 `usedKb != null` 且已授权 | 主数值 `flowText()` + 采样 `agoText()` + 覆盖 `coverageText()`；覆盖不足追加「本月已过 `elapsedText()`，更早数据本机已不可读（近 …）」；差值行见下 |
| 不可用 | 待采样 / 跨月 / 采样过期 / 设备不支持 / 读取失败 / 无窗口数据 | 一行状态文案 + 采样时刻；未授权时追加「去开启」按钮；**不出 0** |
| 未授权 | 无 `GET_USAGE_STATS` appop 且没有可展示旧值 | 只给 Banner「本机流量统计需要『使用情况访问权限』」+「去开启」（跳 `Settings.ACTION_USAGE_ACCESS_SETTINGS`） |

授权被撤销但旧值仍在（24 小时内）→ 展示旧值 + 「读数中断」；撤销超过 24 小时按「采样过期」降级。

**可见性（v2.2，用户口径）**：`|本机 − 账单| ≤ 阈值`（`LocalUsageReconcile` 判 `CONSISTENT`）→ 视为相同、
采信账单，**整卡不渲染**；`DIVERGENT` → 渲染差异卡片；账单不可用但本机有读数 → 仍渲染卡片（无差值行）；
未授权 / 无窗口数据 / 读取失败 / 读数中断 → 只在折线图上方保留**一行轻提示**（授权缺失时带「去开启」），不占卡片。

差值行（只在 `usedKb` 与账单已用都可得时出现，判定唯一实现 `LocalUsageReconcile`）：

- 一致：`|delta| ≤ 阈值`（设置页 30/50/100MB，默认 50MB，不随账单量级缩放）→ 「与账单基本一致」（此时整卡不渲染）；
- 有差异：其余 → 「差异 `signedFlowText(delta)`（`signedPctText(pct)`）」+ 可展开一句四类原因：
  文案先写「个人热点流量已计入本机读数（与系统『数据流量』页一致），不属于差异原因」，再列四条原因：
  免流/定向流量（本机偏高）、账单结算延迟（±≤2 小时桶边界）、双卡合并 vs 单卡账单（本机偏高）、
  重启后保留窗口（更早流量读不到，本机偏低）；实测见 `evidence/device-traffic/build/60-hotspot-attribution.md`；
- 不判定：任一为 `null` → 不出差值行、不出档位（禁止拿 0 参与对账）。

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
| `Exhausted`（`commonOverKb > 0` 或 `commonBalanceKb <= 0`，正常即 `== 0`） | 本月通用流量已用尽 |
| `MonthAlmostOver`（今天已是月末，`dayOfMonth >= daysInMonth`） | 本月剩余不足半天 |
| `TooEarly`（近 7 个完整日里**可用完整日 < 2**） | 本月初，暂不预测 |
| `Value(exhaustDate != null)` | 按当前速度，预计 M 月 D 日左右用尽 |
| `Value(exhaustDate == null)` | 按当前速度，月底剩余约 x（`flowText()`） |

判定顺序固定（先命中先返回）：`NoTotal` → `Metered` → `Exhausted` → `MonthAlmostOver` → `TooEarly` → `Value`；
`Exhausted` 优先于两个日期类分支，已用尽时不再叠加「月初」或「剩余不足半天」。

趋势文案（`PlanCalculator.trendText`）：`HIGH` 最近 3 天用量偏高 / `NORMAL` 最近 3 天用量正常 /
`UNKNOWN` 日均可用未知无法比较 / `INSUFFICIENT` 快照不足，暂不评估趋势。

## 5. 设置页（`ui/SettingsScreen.kt`）

实际渲染项（自上而下）：

行式排版（原型 `.set-row`）：标题「设置」+ 副标题后，每行「名称/描述在左、控件在右」，行间细线。

| 项 | 控件 | 行为 |
|---|---|---|
| 刷新间隔（到点自动拉取，不影响手动刷新） | 一体式分段控件 seg：15/30/60 分，选中玉底墨字；点当前值不触发 | 写入 `AppGraph.applyInterval` |
| 夜间静默（0:00–7:00 不刷新） | 开关 | 写入 `setQuietHours` |
| 常驻通知（锁屏也能看到剩余流量） | 开关 | 关闭时显示降级说明；开启且无权限时显示说明 +「通知权限」行小按钮去系统设置；开关回调发起一次系统请求（用户主动动作，不走 §6 自动门） |
| 精确刷新（可用性实时描述） | 开关 | desc = 「精确闹钟可用，到点即触发」/「精确闹钟不可用：已回落 `setAndAllowWhileIdle`」 |
| 精确闹钟授权（只跳系统页，不静默申请） | 描边小按钮「去授权」 | `SettingsIntents.exactAlarm` |
| 电池优化白名单（加入后刷新更接近设定间隔） | 描边小按钮「去设置」 | 只跳系统列表页 |
| 小组件 · 卡片透明度（越高越实，过低时浅色壁纸上文字可读性下降） | 滑杆 0–100 + 实时百分比 | 拖动中只更新本地值与百分比，`onValueChangeFinished` 落盘；写入 `setWidgetOpacity` |
| 小组件 · 显示今日用量（副列显示今天已用：纯本机口径，随刷新更新） | 开关 | 写入 `setWidgetShowToday` |
| 小组件 · 显示刷新按钮（关闭后整卡点击都是打开 App） | 开关 | 写入 `setWidgetShowRefresh` |
| 数据源 · 本机流量统计（已授予用于对账 / 未授予不显示本机读数） | 已授予时只显示状态文字；未授予时描边小按钮「去开启」 | `SettingsIntents.usageAccessSettings`（只跳系统页，不自授） |
| 数据源 · 诊断行 | 只读文本 | 最近采样 `agoText()` / 窗口起点 / 覆盖时长 `coverageText()` / 读取状态（正常 / 未授权 / 窗口无数据 / 不支持 / 失败）/ 本机已用 `flowText()`；无存值显示「尚无本机读数」 |
| 数据源 · 视为一致的阈值（本机与账单相差不超过该值视为一致，首页不展示本机卡片） | 三段式 seg：30 / 50 / 100 MB，默认 50MB | 写入 `AppGraph.setReconcileEqualKb`（`ScheduleState.reconcileEqualKb`，DataStore Flow → 首页即时重组） |
| 登录凭据（失效时重新导入 token） | 描边小按钮「重新导入」 | 跳导入页；`needsReimport` 时 desc 换为失效说明 |
| 运行状态（默认折叠） | chevron | 展开：下次 alarm / 最近出网 / 最近成功 / 失败计数 / 退避至（`MM-dd HH:mm:ss`，标签弱化、数值加粗） |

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

通知 id（唯一出处 `notify/NotificationIds.kt`）：常驻 `1001`、重导入提醒 `1002`。
撤销规则由纯函数 `cancelIdsFor(NotifyAction)` 一处判定：

| 动作 | 撤销的 id |
|---|---|
| `SHOW`（常驻通知成功重建） | `1002` |
| `CANCEL` / `SKIP_PERMISSION_DENIED`（通知关闭 / 权限被拒降级） | `1001` + `1002` |

权限语义（`POST_NOTIFICATIONS`，Android 13+）：

- 请求的**唯一条件**（五条全成立）：① Activity 在前台组合内（`scheduleState` 尚未读到时视为未就绪）；
  ② 已出现首次成功数据（`fetchedAt != null`）；③ `notificationsEnabled == true`；④ 当前未授权；
  ⑤ `notificationPermissionAsked == false`。
- 申请**前**先置 `ScheduleState.notificationPermissionAsked = true`：内存标志立即生效、异步落盘（不 await），随后调起系统请求；
  被拒后**不再自动弹窗**（标记持久化，跨进程生效，不依赖 `rememberSaveable`）。
  极窄窗口内进程被杀（落盘完成前崩溃）可能重问一次，属可接受取舍。
- 后台 Worker 只**检测**授权状态并降级，绝不调起权限请求；改由首页横幅与设置页给入口与说明。
- 通知权限状态**不影响** `ScheduleState` 与 `AlarmScheduler`。

## 7. 桌面小组件（`widget/FlowWidget.kt`）

- Glance 单 provider，默认落位 2×1（`targetCellWidth/Height = 2/1`，`minWidth 110dp` / `minHeight 40dp`），
  横向可拉到 4×1（`resizeMode = horizontal|vertical`）；**不为 4×1 另建 provider**。
- `updatePeriodMillis="0"`：系统不周期调度，刷新只由 Worker 成功路径 `updateAll()` 与刷新键触发。
- 只读 `FlowStore` + `SnapshotStore` + `ScheduleState.widget*` 外观镜像：断网保留上次值；组件自己**不出网**、
  不读调度时间戳 / 闸门字段（v2.0 起 `widget*` 镜像与快照只读放行，见 PLAN §9）。
- 渲染输入先过纯函数 `resolveWidgetModel()`（`widget/WidgetModel.kt`）：Glance 层只画模型，
  文案仍走 `ui/Format.kt`（口径唯一实现不变）。
- **热区平级**（历史坑：外层容器挂 `clickable` 会让子热区被父级 action 吃掉）：

| 热区 | 实现 | 行为 |
|---|---|---|
| 左列信息区（`defaultWeight`） | `actionStartActivity<MainActivity>()` | 打开 App 首页 |
| 今日列（`widgetShowToday=true` 时） | `actionStartActivity<MainActivity>()` | 打开 App 首页 |
| 右上刷新图标（`widgetShowRefresh=true` 时） | `actionRunCallback<WidgetRefreshCallback>()` | 静默 `MANUAL`，不打开 App、不闪屏 |

- **外观**（v2.0）：
  - 卡片底 `#101418` + alpha（`widgetOpacityPct / 100`，默认 85）；文字与图标恒全不透明。
  - 双列：左「剩余」标签 + 主值 22sp Bold 白 + 更新时间；右「今日已用」标签 + 值 22sp Bold 琥珀
    `#F9A825`（与首页语义色同源）。标签 10sp `#88909A`。
  - 今日值 = **纯本机** `local_usage_daily_v1[今天]`（每次成功刷新时由 `sampleDaily` 更新；与首页同一口径、
    同一窗口 `[00:00, now)`），缺该值 → `—`，禁止 0 兜底；组件不接实时探针，footer 的「更新时间」即新鲜度。
    与首页的差异只来自**取数时差 × 当时速率**：同分钟对读偏差 **≤0.5%**（实测 −0.5% / ≈0%）；
    实测 5 分钟时差落在高下载段（≈78 MB/min）时对应约 470 MB 差额；静默期时差大但速率通常极低。
    静默期 / 长时间不刷新时组件可能显示**数小时前**的值——这是有意的：宁可给带时间戳的旧值，也不显示空。
  - `widgetShowToday=false` → 退回单值布局（主值 + 更新时间，无标签）；
    `widgetShowRefresh=false` → 不渲染图标。
  - 设置变更（`AppGraph.setWidget*`）落盘后立即 `WidgetUpdater.updateAll()`，不等下个刷新周期。

## 8. 导入页（`ui/ImportScreen.kt`）

- 唯一入口：一个多行文本框 + 「导入」按钮。提示语明确"把电脑端 get_token.py 打印的 JSON 粘贴到这里（唯一导入路径）"。
- 点导入立即调 `PayloadParser.parse(text, now)`：
  - `Rejected` → 显示 `字段 + 原因`，**旧凭据保持原样**，页面不清空（便于修正重试）。
  - `Ok` → `AppGraph.importCredential()` 三步写序（`NonCancellable`，页面退出 / 切 Tab 不中断）：
    ① 写凭据 → ② 复位调度状态并写 `acknowledgedImportId` → ③ 立即重排 alarm →
    显示「已导入号码」+ 可选警告（可选字段回落提示，含 `userAgent` 非法回落）→ 清空输入框。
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

本机用量同样遵守该三态：`usedKb == null` ⇔ 读不到 / 不可信（显示 `—`）；`0 GB` 只在
`status ∈ {OK, EMPTY_WINDOW}` 且窗口被开机完整覆盖时出现；「授权被撤销」与「窗口无数据」都不得写成 0。

## 10. 主题与图标

- `ui/Theme.kt`：Material3 主题（`Theme.TelecomFlow` 为 Compose 宿主主题）。
- 图标只自绘 vector：`res/drawable/ic_launcher.xml`、`ic_refresh.xml`。
  **禁止** `material-icons-extended`（几 MB，与 6 MB 门禁冲突）。
- 文案集中在 `res/values/strings.xml`（`app_name` / `widget_label` / `widget_description`），
  其余界面文案在 Composable 内直接写中文（单设备自用，不做多语言；`resourceConfigurations` 只留 `zh`）。
