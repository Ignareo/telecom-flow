# PLAN-2：新增「套餐名称 / 套餐流量总量 / 上月结转流量」显示

> 交付对象：另一位实施 AI。本文只描述「怎么改」，不含实现代码；契约以 `PLAN.md`（现有）为准，本文件只增量。
> 现状事实全部来自真实响应（2026-12-02 实测，脱敏样本见 `tools/fixtures/userFluxPackage.sample.json`）。
> 实施者可按实际代码结构调整文件与命名，但**必须在回执里逐条说明偏离**。

## 1. 背景与目标

用户要在 App 里看到三样东西：

| # | 显示项 | 数据来源 | 当前真实值（示例） |
|---|---|---|---|
| 1 | 套餐名称 | `userFluxPackage` → `mainProductOFFInfo.productOFFName` | `202412政企行业大流量套餐，299元/月` |
| 2 | 套餐流量总量 | `productInfos` 中「国内上网含80GB(群组共享)」条目的总量 | `80.00GB`（标注**群组共享**） |
| 3 | 上月结转流量 | `productInfos` 中「…（上月结转）」条目的总量/已用/失效时间 | `4.53GB`（已用 4.53GB / 剩余 0KB，失效 `2026-12-31 23:59:59`） |

显示位置：

- **首页**：新增「套餐信息」区块（放在现有 `MainCard` 与 `PlanCard` 之间），三行：套餐名称 / 套餐流量总量 / 上月结转流量。
- **4×1 小组件**：可在现有两行文案下再加一行**套餐名称**（可选，默认加；超长截断 `…`）。
- **2×1 小组件**：**不显示**任何新字段（保持现有两行）。
- **通知**：不改（通知是状态提醒，不承载套餐信息）。

非目标：不显示 `tips` / `buttonInfo`（「充流量」按钮）/ `voiceMessage` / `warnInfo`；不做套餐变更提醒；不动调度与闸门语义。

## 2. 数据来源与精确 JSON 路径

```
POST https://appfuwu.189.cn:9021/query/userFluxPackage
Content-Type: application/json; charset=UTF-8
user-agent: <AuthCredential.userAgent>
body: { headerInfos: { code: "userFluxPackage", clientType, timestamp, shopId, source, sourcePassword, userLoginName: 凯撒+2(号码), token },
        content: { attach: "test", fieldData: { queryFlag: "0", accessAuth: "1", account: 凯撒+2(号码) } } }
```

- 复用现有 `AuthCredential` 的 token / clientType / userAgent / consts；**不得新增硬编码常量**。
- 成功判据与主查询一致：`headerInfos.code == "0000"` 且 `responseData.resultCode == "0000"`；否则按 §4 降级。
- `responseData.data` 是对象（不是字符串），顶层键：`buttonInfo / mainProductOFFInfo / productOFFRatable / queryFailInfo / tips / voiceMessage / warnInfo`。

### 2.1 三个字段的精确路径（**按此实现**）

| 目标字段 | JSON 路径 | 取值规则 |
|---|---|---|
| 套餐名称 | `data.mainProductOFFInfo.productOFFName` | 字符串；空串/null → `null` |
| 套餐流量总量 | `data.productOFFRatable.ratableResourcePackages[0].productInfos[*]` 中**当前套餐那一条**的 `rightCommon` | `rightCommon` 形如 `"/共80.00GB"`，去掉 `/共` 前缀后按 `FlowParser.parseSizeKb()` 转 KB（**复用，禁止第二套换算**） |
| 上月结转总量 | 同上 `productInfos[*]` 中**结转那一条**的 `rightCommon` | 形如 `"/共4.53GB"` → 4.53GB → KB |
| 上月结转已用 | 结转条的 `leftHighlight` | 形如 `"4.53GB"` → KB；无则 `null` |
| 结转失效时间 | 结转条的 `outOfServiceTime` | 形如 `"失效时间：2026-12-31 23:59:59"`，按 `Asia/Shanghai` 解析为 `Instant`；无/解析失败 → `null` |
| 是否群组共享 | 当前套餐条的 `title` | 含 `"(群组共享)"` → `true`，否则 `false`；用于 UI 标注 |

**怎么识别「当前套餐条」与「结转条」**（两条都有 `title`）：
1. 优先按 `orderLevel`：`1` = 上月结转，`2` = 当前套餐（实测值）；
2. 兜底按标题：`title.contains("结转")` → 结转条；`title.contains("群组共享") && !title.contains("结转")` → 当前套餐条；
3. 两条都找不到时对应字段落 `null`，**不得**用合计值或 0 兜底。

### 2.2 一并读到但不实现（仅写进文档/注释，避免以后重复调研）

| 字段 | 路径 | 说明 |
|---|---|---|
| 国内通用流量合计已用/剩余/百分比 | `ratableResourcePackages[0].leftStructure` / `rightStructure` | 已用 7.23GB / 剩余 77.30GB / 已用 9%、剩余 91%；与 `qryImportantData.totalAmount` 的 84.53GB 是**不同口径**（后者含结转） |
| 产品级已用/剩余 | `productInfos[*].leftHighlight` / `rightHighlight` | 当前套餐已用 2.70GB、剩余 77.30GB |
| 失效时间 | `productInfos[*].outOfServiceTime` | 当前套餐与结转同为 `2026-12-31 23:59:59` |
| 提示/按钮 | `tips` / `buttonInfo.buttonTitle`（「充流量」）/ `voiceMessage` / `warnInfo` | 不实现，后续如要做入口再说 |

### 2.3 fixture

`tools/fixtures/userFluxPackage.sample.json`（真实响应脱敏，`_fixture.source=real-query-sanitized`）：

- `responseData.data` 结构与线上一致，可直接当单测输入。
- 唯一被替换的是号码（`<PHONE>` 或 `181****6236`），`productOFFName`、`rightCommon`、`outOfServiceTime` 均为真实值，**断言要用这些真实字符串**。

## 3. 模型与存储

### 3.1 新模型（`data/model/Models.kt`）

```kotlin
@Serializable
data class PackageInfo(
    val name: String? = null,                 // mainProductOFFName
    val totalKb: Long? = null,                // 当前套餐条 rightCommon → KB
    val carryoverTotalKb: Long? = null,       // 结转条 rightCommon → KB
    val carryoverUsedKb: Long? = null,        // 结转条 leftHighlight → KB
    @Serializable(with = NullableInstantSerializer::class) val carryoverExpireAt: Instant? = null,
    val groupShared: Boolean? = null,         // 当前套餐条 title 含「(群组共享)」
    @Serializable(with = NullableInstantSerializer::class) val fetchedAt: Instant? = null,
    val stale: Boolean = false,               // true = 本次拉取失败，沿用旧值（UI 显示「数据较旧」）
)
```

- **全部带默认值**（`= null` / `= false`）：旧版本 `flow.preferences_pb` 里没有该 key 时反序列化不崩；`AppJson` 已开 `ignoreUnknownKeys` + `encodeDefaults` + `explicitNulls`，无需改 JSON 配置。
- 每个数值字段独立可空：`null`（接口没给/解析失败）≠ `0`（接口明确给 0），UI 文案不同（§6）。
- 不加任何非可空字段，禁止用 `0` / `""` 当哨兵。

### 3.2 存储

- **复用 `flow` DataStore**（`flow.preferences_pb`），新增一个 string key `"package"`，值为 `PackageInfo` 的 JSON：
  - 不新增 `preferences_pb` 文件（PLAN 固定 4 个文件，别破坏 `pb_state.py` 与真机取证的既有假设）；
  - 与 `FlowSummary` 的关系：**两个独立 key、独立写入**，`FlowStore` 增加 `packageInfo: Flow<PackageInfo?>` / `readPackage()` / `writePackage()`；`summary` 的读写路径不动；
  - 写入顺序：先 `FlowSummary`（主数据），再 `PackageInfo`（附属）；反之不行（主数据失败时不能写套餐）。
- 兼容策略：旧数据无 `"package"` key → `readPackage()` 返回 `null` → UI 走「—」；**不迁移、不回填**。

## 4. 网络层

### 4.1 新增方法与请求体

- `TelecomApi` 增加：`suspend fun queryFluxPackage(credential: AuthCredential, now: Instant): ApiOutcome`；
  实现放在 `OkHttpTelecomApi`，复用同一个 `client`、`rawCache`（debug 落盘）、`ApiClassifier.classify()`。
- `RequestBuilder` 增加 `FLUX_PACKAGE_ENDPOINT = "https://appfuwu.189.cn:9021/query/userFluxPackage"` 与 `fluxPackageBody(credential, now)`；
  header 与现有 `body()` 相同（`code` 同为 `"userFluxPackage"`），**只把 `content.fieldData` 换成 `{queryFlag:"0", accessAuth:"1", account}`**。
  建议把公共 header 抽成一个私有函数，两处共用（避免两份常量）。

### 4.2 错误处理矩阵

| 情况 | 行为 |
|---|---|
| `resultCode == "0000"` 且 `data` 可解析 | 写 `PackageInfo(stale=false)` |
| 端点 404 / 非 2xx / 非 JSON / `resultCode != 0000` | **降级**：不写新值、不覆盖旧值、不弹错误；若已有旧值则置 `stale=true`（UI 显示「数据较旧」） |
| `headerInfos.code == "X201"` | **不重试**；与主查询同语义：已有 `needsReimport` 处理路径，**但这里不重复触发通知**（`handleAuthInvalid()` 幂等，且不额外推进/回滚 `lastAttemptAt`） |
| 网络异常 / 超时 | 同上「降级」，不重试 |
| `data` 缺少三个字段中的部分 | 缺的字段落 `null`，其余照常；不因部分缺失丢弃整条 |

### 4.3 频率与解耦（硬约束）

- **每个成功刷新周期最多 1 次** `userFluxPackage` 请求；**失败不重试**（`retryOnConnectionFailure(false)` 已满足连接层）。
- **与主查询解耦**：
  - 主查询失败/`X201`/跳过（`Verdict.Skip`）→ **不拉套餐**（零额外请求）；
  - 套餐失败 → 不影响主查询结果、不写 `failStreak`、不改 `nextEligibleAt`、不触发退避；
  - 套餐请求不新增 alarm、不进 Worker 重试队列，就在同一次 `runOnce` 内顺序执行。
- **不在 UI 刷新/主页重绘时请求**：只有 `RefreshCoordinator.runOnce` 成功路径能触发；手动刷新沿用同一入口。
- 超时：复用现有 client（connect 10s / read 15s / call 30s），不新增超时配置。

## 5. 调度集成（`worker/RefreshCoordinator.kt`）

在 `handleSuccess()` 末尾（`updateWidgets()` 之前或之后均可，但必须在 `writeSummary(summary)` 之后）：

```text
if (packageOutcome is Success) writePackage(parsePackageInfo(payload, now))
else if (已有旧值) writePackage(old.copy(stale = true))   // 保留旧值 + 标记
```

- 写序：`lastSuccessAt` → `FlowSummary` → `PackageInfo` → `recordSnapshot` → `notifier` → `updateWidgets`（套餐值要在 `updateWidgets` 前落盘，4×1 才能读到）。
- 解析器：新增 `PackageParser.parse(root: JsonObject, now: Instant): PackageInfo?`（`data` 缺失返回 `null`，其余字段各自可空），放 `data/PackageParser.kt` 或并入 `FlowParser`（二选一，别两处都写）。
- 陈旧判定（UI 侧读时计算，不落盘）：`now - fetchedAt >= 24h` → 套餐名后加「（数据较旧）」；`stale=true` 直接加同样后缀。
- 结转到期：`carryoverExpireAt != null && now.isAfter(carryoverExpireAt)` → UI 显示「—」（**不显示 0**，也不显示已过期数值）。

## 6. UI 渲染矩阵

### 6.1 三行字段（首页「套餐信息」区块）

| 字段 | 有值 | `null` | `0`（接口明确给 0） | 过期 / 陈旧 |
|---|---|---|---|---|
| 套餐名称 | 原文，如 `202412政企行业大流量套餐，299元/月`（过长单行省略） | `—` | 不适用（空串按 null 处理） | 原文 + `（数据较旧）` |
| 套餐流量总量 | `80GB`（`flowText()`，`…(群组共享)` → 追加 `（群组共享）`） | `—` | `0GB` | 同左（总量不随过期变化） |
| 上月结转流量 | `4.53GB`（剩余另起括号：`剩余 0GB`） | `—` | `0GB` | 已过失效时间 → `—`；`stale` → 值 + `（数据较旧）` |

- 数值一律走 `ui/Format.kt` 的 `Long?.flowText()` / `String?` 现有函数；**禁止新写 GB 换算或第二套格式化**。
- 结转账期未到期且已用 ≥ 总量：显示 `4.53GB（已用完）`；已用 < 总量：`4.53GB（剩余 X）`。
- 「群组共享」是**套餐属性**，只在总量行标注，不要标注到结转行。
- 空态：三行都 `null` 时整块隐藏（不要显示三行「—」），或在区块标题旁显示「暂无套餐信息」——二选一，建议**整块隐藏**，减少噪音。

### 6.2 小组件

- 2×1：不加任何新文案（保持不变）。
- 4×1：第三行显示套餐名称（`null` → 不显示该行）；名称 > 12 字符截断加 `…`。
- 通知：不改。

## 7. 测试计划

新增 `test/java/com/keke/telecomflow/data/PackageParserTest.kt`（或 `UserFluxPackageParserTest.kt`）：

1. **真实 fixture 解析**：用 `tools/fixtures/userFluxPackage.sample.json`（测试资源路径 `android/app/src/test/resources/` 或内联字符串），断言：
   - `name == "202412政企行业大流量套餐，299元/月"`
   - `totalKb == 80 * 1024 * 1024L`（80.00GB → 83886080）
   - `carryoverTotalKb == 4.53GB 对应 KB`（先按 `parseSizeKb("4.53GB")` 的返回值断言，避免手算误差）
   - `carryoverUsedKb == carryoverTotalKb`（实测已用 4.53GB）
   - `carryoverExpireAt == 2026-12-31T23:59:59+08:00`
   - `groupShared == true`
2. **null / 0**：`data` 只有 `mainProductOFFInfo` 时其余全 `null`；`rightCommon="/共0GB"` 时 `totalKb == 0L`（断言是 0 不是 null）。
3. **序列化兼容**：用旧 `flow` JSON（无 `package` key）反序列化 → 不抛异常；新 `PackageInfo` 编码后全部 null 字段被显式写出（`explicitNulls`）。
4. **频率/解耦**（`CoordinatorFlowTest.kt` 或新增 `PackageFetchPolicyTest.kt`，用 Fake TelecomApi 计数）：
   - 主查询成功 → 套餐请求恰好 1 次；
   - 主查询失败/X201/Skip → 套餐请求 0 次；
   - 套餐请求失败 → 主查询仍成功、`failStreak` 不变、`PackageInfo.stale == true`。
5. **格式化**：`PackageInfo(totalKb=0).flowText()` 期望 `0GB`；`null` 期望 `—`（复用现有 `FormatTest` 风格）。
6. **回归**：`cd android && ./gradlew :app:testDebugUnitTest` 全绿（现有 152 例不得被改动/删减；新增用例属于追加）。

## 8. 验收判据（可断言）

1. 单测：`:app:testDebugUnitTest` 退出码 0，XML `tests>0 failures=0 errors=0`。
2. 真机首页：`adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml` 文本包含：
   - 套餐名 `202412政企行业大流量套餐`（含 `299元/月`）
   - `80GB` 与 `（群组共享）`
   - `4.53GB` 与 `（已用完）` 或 `剩余`
3. 断网（飞行模式）→ 再次进入首页：三行仍显示上次值（不闪空、不崩）。
4. 模拟失败（临时把 `FLUX_PACKAGE_ENDPOINT` 指向不存在路径，或用测试注入 404）→ 主查询正常、首页三行 `—`（无旧值）或旧值 + `数据较旧`。
5. 结转过期（把 `carryoverExpireAt` 注入为过去时间）→ 结转行显示 `—`，不显示 `0GB`。
6. 请求计数（debug 日志或 FakeApi 断言）：每个周期 ≤1 次 `userFluxPackage`；主查询失败时 0 次。
7. `git status` 不含 `token_v2.json`、不含凭据；`pb_state.py` 解析 `flow.preferences_pb` 仍能看到 `flow` 与 `package` 两个 key。

## 9. 风险与回滚

| 风险 | 影响 | 对策 |
|---|---|---|
| 每周期多一次请求触发风控 | 主查询被限流 | 每周期 ≤1 次、失败不重试；异常立即停用该调用（改常量/开关一行） |
| 「80GB 群组共享」被误解为本卡独占 | 用户预期错误 | UI 必须标注「（群组共享）」；文档说明 |
| 结转到期/跨月 | 显示过期数值 | 到期显示 `—`，不用 0 兜底 |
| token 失效（X201） | 套餐拉取失败 | 复用主查询重导入语义，不额外提示、不计失败 |
| 旧数据无 `package` key | 反序列化崩 | 全字段默认 null；单测覆盖 |

回滚：新增功能全部在**新增文件 + 既有文件的少量追加**内；回滚 = 删 `PackageInfo`/解析器/UI 区块，`FlowStore` 里那个 key 留着不影响旧数据。

## 10. 预计文件改动清单（以现有结构为准，实施者可调整并说明）

| 文件 | 改动 |
|---|---|
| `data/model/Models.kt` | 新增 `PackageInfo`（§3.1） |
| `data/PackageParser.kt`（新增） | `parse(root, now): PackageInfo?`，复用 `FlowParser.parseSizeKb` |
| `data/FlowStore.kt` | 新增 `packageInfo: Flow<PackageInfo?>` / `readPackage()` / `writePackage()`，key = `"package"` |
| `net/RequestBuilder.kt` | 新增 `FLUX_PACKAGE_ENDPOINT` 与 `fluxPackageBody()`，抽公共 header |
| `net/TelecomApi.kt` | 接口加 `queryFluxPackage()`；`OkHttpTelecomApi` 实现（复用 client/rawCache/classifier） |
| `worker/RefreshCoordinator.kt` | `handleSuccess()` 末尾拉一次套餐；失败置 stale；写序调整 |
| `AppGraph.kt` | 装配新的 writePackage/readPackage（`FlowStore` 已注入，通常只加参数） |
| `ui/HomeScreen.kt` | 新增「套餐信息」区块（§6.1），插在 `MainCard` 与 `PlanCard` 之间 |
| `widget/FlowWidget.kt` | 4×1 第三行套餐名；2×1 不变 |
| `test/java/.../data/PackageParserTest.kt`（新增） | §7 的 1–3、5 |
| `test/java/.../worker/PackageFetchPolicyTest.kt`（新增） | §7 的 4 |
| `test/resources/userFluxPackage.sample.json`（新增） | 复制 `tools/fixtures/userFluxPackage.sample.json` |

> 不改：`PLAN.md`、`IMPLEMENTATION.md`、`AndroidManifest.xml`（无新权限/组件）、`MainActivity`、通知相关类、闸门/退避/快照逻辑。
