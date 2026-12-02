# 独立验收：M1 里程碑（commit 90145d6，含 task-3 / task-8 / task-9）

- 验收人：verifier（判断档，独立复核，不采信实施者回执与截图）
- 被验提交：`90145d6`（M1 实施链 = `aa004bc` → `1744d48`/`7212595`（工具）→ `5f840b9`（口径 v1.4）→ `90145d6`（文档修补））
- 验收日期：2026-12-02
- 构建入口：`$ANDROID_TOOLCHAIN_HOME`（`source env.sh` → `gw`）
- 快照纪律：`git archive 90145d6` → `docs/review/m1-20261202/verify/snap-90145d6/`，**工程目录改名为 `proj-m1`**（不叫 `android/`），构建只在该快照上跑；验收结束已删快照，只留证据
- 证据目录：`docs/review/m1-20261202/evidence/`

## 0. 结论

**PASS**，带 3 条 LOW 缺陷与 2 条需追认的流程项。真实数据口径（77.30GB / 5175.10 / 6002 而非 8002）在**三层**取证一致：真实 API 探针、单测断言、真机首页渲染。
不通过项集中在「显示层的格式与文档口径不一致且无单测」（D1/D2）以及 fixture 双份无同步检查（D3），不影响 M1 可验收。

## 1. 真实数据口径核对（本次重点，三列对账）

数据源：`tools/fixtures/qryImportantData.sample.json`（real-query-sanitized）+ 真实 API 探针（`REAL_PROBE=1`，2026-12-02 12:57Z 实跑，2.0 s，`ApiOutcome.Success`）。

| 项 | API 原值 | 期望（官方小程序 / lead 口径） | 实际（代码路径 + 断言 + 真机） |
|---|---|---|---|
| 剩余通用流量 | `commonFlow.balance = "81056859"` KB | 77.30GB（官方 77.31GB，属官方自身四舍五入） | `FlowParser.kt:56` → `commonBalanceKb=81056859`；`Format.kt:11` `gbText()` = `"%.2f GB"` → **`77.30 GB`**；`HomeScreen.kt:58` 主卡。断言：`FlowParserTest#realFixture…`（81056859）、`RealApiProbeTest:58`；真机 dump：`剩余通用流量 / 77.30 GB` |
| 当前欠费 | `indexBalanceDataInfo.arrear = "5175.10"`（`balance = "0.00"`） | 5175.1（不是 0.00） | `FlowParser.kt:47` `arrearYuan = str("arrear")?.takeIf{isNotBlank()} ?: balance` → `"5175.10"`；`Format.kt:15` `yuanText()` 原样 → **`当前欠费 5175.10`**；`HomeScreen.kt:72`。断言：`FlowParserTest#arrear_missingOrEmpty_fallsBackToBalance` + `#realFixture…`（`arrearYuan=5175.10`、`balanceYuan=0.00`）；真机 dump：`当前欠费 5175.10` |
| 剩余通用语音 | `voiceBars[0].title="国内通用语音"`, `rightTitleHh="6002分钟"`；`voiceDataInfo.balance="8002"` | 6002（不是 8002） | `FlowParser.kt:39-43` 取 `title.contains("通用")` 条的 `rightTitleHh` → `voiceGeneralBalanceMin=6002`，合计仍落 `voiceBalanceMin=8002`；`HomeScreen.kt:67` → **`剩余通用语音 6002 分钟 ／ 已用 0 分钟`**。断言：`FlowParserTest#realFixture…`（6002 / 0 / 2000 / 8002）、`#voiceBars_withoutGeneral_fallsBackToVoiceDataInfo`；真机 dump 同上 |
| 专用语音 | `voiceBars[1].title="专用语音"`, `"2000分钟"` | 2000（明细单列） | `voiceDedicatedBalanceMin=2000`；`HomeScreen.kt:75-77` → `专用语音剩余 2000 分钟` |
| 空串落 null（N10） | `commonFlow.total=""`、`specialAmount=null`、无 `smsInfo` | null（UI「—」），**不得** 0 | `FlowParser.kt:134-137` `takeIf{isNotBlank()}` + `toLongOrNull()`；断言：`#emptyStringNumbers_areNullNotZero`、`#literalZeroString_isZero_notNull`（`"0"`→0、`""`→null 两个方向都有）、`#missingNodes_areNull`、`#realFixture…`（`specialUsedKb/smsLeft` 为 null） |
| 派生总量（空串不推导） | `commonFlow.total=""`（used+balance 可算） | 88 634 429 KB → 84.53 GB | `Models.kt` `commonTotalKb` = `used+balance`（不读空串 `total`）；探针实跑 `派生总量 88634429 KB → 84.53 GB` |

真实探针原文（`evidence/03-real-probe.xml`，system-out）：

```
剩余通用流量  81056859 KB → 77.30 GB
当前欠费      arrear=5175.10 balance=0.00 → 5175.10
剩余通用语音  6002 分钟 → 6002 分钟
专用语音      2000 分钟 → 2000 分钟
语音合计      8002 分钟（voiceDataInfo.balance）
```

## 2. 硬判据结果

| # | 判据 | 结论 | 证据 |
|---|---|---|---|
| P1 | 写域：M1 实施提交只碰 `android/**`、`IMPLEMENTATION.md`、`PLAN.md`、`android/gradle/libs.versions.toml` | PASS | `01-commit-stats.txt`；`git show --stat aa004bc` 内无 `PLAN/IMPLEMENTATION/tools` |
| P2 | `tools/**` 未由 M1 实施者改动（`1744d48` 登录脚本、`7212595` 序列号脱敏是独立工具任务）；`docs/review/**` 从未被提交过 | PASS | `git log --oneline -- tools/`、`git log -- docs/review`（空） |
| P3 | 快照隔离构建：`assembleDebug` | PASS | `02-build-tests.txt`：`ASSEMBLE_EXIT=0`（工程目录 `proj-m1`） |
| P4 | **全量** `testDebugUnitTest`（非子集） | PASS | `04-full-tests.txt`：6 个测试类 / **tests=43 skipped=1 failures=0 errors=0**（`RealApiProbeTest` 默认 skip，符合设计） |
| P5 | 真实链路探针可跑且绿 | PASS | `03-real-probe.xml`：`PROBE_EXIT=0`，`tests=1 failures=0`，2.049 s |
| P6 | 代码级：无 0 兜底、无 8002 当主显示、无 balance 当欠费 | PASS | `FlowParser.kt:39-47`、`Format.kt:11-15`、`HomeScreen.kt:58/67/72`；见 §1 你的「实际」列 |
| P7 | 旧数据兼容：新增字段可空默认 null | PASS | `Models.kt`（4 字段 `= null`）+ `FlowSummaryCompatTest`（2 例：旧 JSON 解码、round-trip），含在 P4 的 43 例内 |
| P8 | §9.4 回归清单新增「语音口径」「欠费口径」两行且断言可执行 | PASS | `IMPLEMENTATION.md` §9.4 两行；断言字段与 `FlowParserTest` 同名用例对得上（§9.3 的 S18/S19 亦同步） |
| P9 | fixture 脱敏（real-query-sanitized） | PASS | 手机号/token/身份证/设备 SN 命中 0；`<NUM>` 占位 16 处 |
| P10 | 敏感文件不入库（`token_v2.json` 等） | PASS | `git ls-files` 无命中；`tools/token_v2.json` 权限 600 且未跟踪 |
| P11 | 真机：安装、冷启动、首页渲染 | PASS | `adb install -r … Success`；`am start -W` `TotalTime: 741`；`logcat -b crash` 无本应用 FATAL；`07-ui-dump.xml`（package=`com.keke.telecomflow`）文本见 §1 |

真机首页文本（`evidence/07-ui-dump.xml`，uiautomator dump，包名 `com.keke.telecomflow`）：

```
剩余通用流量 / 77.30 GB
已用 7.23 GB / 更新时间 18 分钟前
剩余通用语音 6002 分钟 ／ 已用 0 分钟
当前欠费 5175.10
专用语音剩余 2000 分钟
号码 13800000000
流量包明细 / 国内通用流量 / 已用 7.23GB ／ 剩余 77.30GB
```

复现方式（不采信实施者回执）：把真实 fixture 经**快照自己的解析链**编码成 `flow.preferences_pb`（`evidence/05-flow-json.json` + `06-flow.preferences_pb`），`run-as` 写入 `files/datastore/flow.preferences_pb` 后冷启动，再由 `uiautomator dump` 读文本。

## 3. 发现（finding）

| # | 等级 | 位置 | 问题 | 证据 |
|---|---|---|---|---|
| D1 | LOW | `IMPLEMENTATION.md:3380`（§6.2「0/null 渲染矩阵」欠费行）：`arrearYuan` 原样（如 `5175.10`）→ 显示「5175.1 元」 | 文档两列自相矛盾：原值列说「原样 5175.10」，派生列说「显示 5175.1 元」。实现取原样（`Format.kt:15` `yuanText() = this ?: "—"`），真机显示 `当前欠费 5175.10`——**没有「元」，末尾 0 不裁剪**。要么改文档（承认原样），要么补格式化并把 `元` 加进去 | `07-ui-dump.xml`、`03-real-probe.xml`、`Format.kt:12` |
| D2 | LOW | `android/app/src/main/java/com/keke/telecomflow/ui/Format.kt:11` | 流量一律 `"%.2f GB"`（两位小数 + 空格）→ `77.30 GB`；官方文案是 `77.30GB`，lead 期望 `77.3GB`。**数值正确**，差异只在格式。当前没有任何格式规格（PLAN 只说「统一转 GB」），也没有单测锁死，M4 计算层接入后容易被顺手改掉 | `03-real-probe.xml`、`07-ui-dump.xml` |
| D3 | LOW（类级） | `ui/Format.kt`（5 个函数） | **显示层零单测**：`gbText/minutely/minuteText/yuanText/pctText/agoText` 只被 `RealApiProbeTest` 用 `endsWith(" GB")`/`endsWith(" 分钟")` 弱断言，`null → 「—」`、`0 → 「0」` 的矩阵（PLAN §6.2 明确要求「首页与小组件共用同一套函数，不许各算一套」）没有任何直接断言。M1 交付里这一层是唯一无测试的模块 | `ls …/src/test` 无 `FormatTest`；`04-full-tests.txt` |
| D4 | LOW | `tools/fixtures/qryImportantData.sample.json` ↔ `android/app/src/test/resources/qryImportantData.sample.json` | 同一份 fixture 入库两份（16659 B，当前 sha256 一致 `2695ffa1…`），无自动同步检查；只改一处 → 单测与真机口径悄悄分叉 | `shasum -a 256` 两处 |
| D5 | INFO（流程） | `PLAN.md` v1.4 头 | v1.4 实际含**三条**修订：① 语音/欠费口径 ② `releaseLike` 证据分工 ③ `DEBUG_TOOLS_ENABLED` 契约。lead 给本任务的口径是「授权的两条」。③ 来自 M0 验收 F6 建议（task-9 落地，只加代码块注释，不改语义），需追认或回滚 | `git show 90145d6 -- PLAN.md` |
| D6 | INFO（设备） | 真机取证 | 复核时设备前台是第三方视频通话（`mCurrentFocus=com.tencent.mm/…VideoActivity`），`screencap` 只能拍到通话画面（含真人隐私）。该截图**已删除、不采信、未入库**；真机证据改用 `uiautomator dump`（包名 `com.keke.telecomflow`）文本 + `am start -W` 冷启动耗时 | `07-ui-dump.xml`、`08`（已删，见 §3 说明） |

## 4. 未验证

- 真机**导入真实 payload** 全链路（`AuthStore` 用 Keystore AES-GCM 加密，外部无法伪造密文；导入页只能手输 JSON，脚本无法可靠注入）。本次真机证据用「快照解析链产出的 `flow.preferences_pb` + 冷启动渲染」等价替代；导入/拒绝路径由 `PayloadParserTest`（15 例）与 `AuthStore` 代码复核覆盖。
- 首页「立即刷新」按钮的真实出网（真机复核期间设备在前台通话，未驱动 UI 点击）。
- `RealApiProbeTest` 在真机 instrumentation 上的等价探针（M1 不要求装机跑 instrumentation）。

## 5. 建议

1. D1 + D2 一起定口径：在 `Format.kt` 增加显示规格（金额是否裁尾零/加「元」、GB 是否 1 位小数/无空格），同步改 `IMPLEMENTATION.md` §6.2 那一行；顺带补 D3 的 `FormatTest`（null→「—」、0→「0」、正常值三格全覆盖）。
2. D4：把 fixture 收敛到一处（Gradle `sourceSets.test.resources.srcDir("../../tools/fixtures")` 或测试内加一条两文件相等断言），避免 M2 起单测与真机分叉。
3. D5：给 PLAN v1.4 的第三条（`DEBUG_TOOLS_ENABLED` 契约）补一句授权确认，或从版本头里摘掉。
4. M2 起真机验收前请确认设备不在通话/隐私界面，避免把第三方界面当成本应用截图（本次已按此处理）。
