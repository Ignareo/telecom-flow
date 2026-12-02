# 独立验收：M0-A 工程骨架（commit d238df7）

- 验收人：verifier（判断档，独立复核，不采信实施者回执）
- 被验提交：`d238df7`（前一个 `6a2749b`），分支 `main`
- 验收日期：2026-12-02
- 构建入口：`$ANDROID_TOOLCHAIN_HOME`（`source env.sh` → `gw`）
- 证据目录：`docs/review/stage-a-20261202/evidence/`
- 被验源码快照：`git archive d238df7` 解到 `docs/review/stage-a-20261202/verify/d238df7/`（验收结束后已删，只留证据）

## 0. 结论

**PASS（带 2 个需修文档缺陷 + 2 个计划级风险）**。构建、单测、占位符、敏感文件、配置链、Manifest 引用六类硬判据全部通过；
不通过项集中在 `IMPLEMENTATION.md` 的文档事实与渲染（F1/F2/F3）以及 PLAN 与 AGP 9 语义冲突（F4），均不影响 M0 可验收。

## 1. 硬判据结果

| # | 判据 | 结论 | 证据 |
|---|---|---|---|
| A1 | 写域只在 `android/**`、`.gitignore`、`IMPLEMENTATION.md`、`tools/fixtures/device-baseline.txt` | PASS | `04-git-negative.txt`（非允许路径命中 `NONE_OUTSIDE_ALLOWED`） |
| A2 | `PLAN.md` 零改动（逐字节）；`AGENTS.md`、`tools/*.py` 无新提交 | PASS | `04-git-negative.txt`（`PLAN_MD_BYTE_IDENTICAL=yes`；`git log -- PLAN.md …` 只到 `6a2749b`） |
| A3 | `:app:assembleDebug` 通过（冷构建） | PASS | `06-cold-build.txt`：`--rerun-tasks` 38 tasks executed，`COLD_ASSEMBLE_EXIT=0` |
| A4 | APK 路径与字节数 | PASS | `android/app/build/outputs/apk/debug/app-debug.apk`，40341701 B，sha256 `3222d7f293dbe09081f9643ee1675f483bf65a74cc2b6cfbc9e2ebdc008b41ec`（`06-cold-build.txt`） |
| A5 | `ShiftTest` + `TimestampTest` 独立复跑全绿 | PASS | `05-build-test.txt`：`tests=5 failures=0 errors=0` / `tests=6 failures=0 errors=0`，`TEST_EXIT=0` |
| A6 | 8 个占位符命中 0 且文档与 toml 取值一致 | PASS | `02-placeholder-grep.txt`（8/8 hits=0，无残留 `[XXX_VERSION]`）；toml 9 个版本键与 §1.3 表逐项 `MATCH` |
| A7 | `git ls-files` 不含 local.properties / .env / token_v2.json / .DS_Store / *.jks；`.gitignore` 覆盖 build/、.kotlin/、tools/.env 等 | PASS | `04-git-negative.txt`（`NO_SENSITIVE_TRACKED` + 6 条 `git check-ignore` 全部命中） |
| A8 | namespace / applicationId = `com.keke.telecomflow` | PASS | `07-config-facts.txt`（APK badging `package: name='com.keke.telecomflow'`） |
| A9 | compileSdk 37（含 compileSdkMinor）/ targetSdk / minSdk 与 PLAN §16.2 一致 | PASS | `07-config-facts.txt`：合并后 `minSdkVersion=36`、`targetSdkVersion=37`、`compileSdkVersion='37'`；`09-offlist-r8.txt` A 段为 compileSdkMinor 反向对照 |
| A10 | Manifest 未声明尚不存在组件，且所有引用可解析 | PASS | 手工脚本核对：`.TelecomFlowApp` / `.MainActivity` / `@xml/data_extraction_rules` / `@drawable/ic_launcher` / `@string/app_name` / `@style/Theme.TelecomFlow` 全部存在 |
| A11 | AGP 9.5.3 + Gradle 9.8.0 + JDK 21，且未应用 `org.jetbrains.kotlin.android` | PASS | `07-config-facts.txt`（`Gradle 9.8.0` / `Launcher JVM: 21.0.13.0.3`）；三个 `build.gradle.kts` 均无 `libs.plugins.kotlin.android` |
| A12 | debug 未引入 release 专属 signing/minify；`releaseLike`/`release` 的 `RAW_CACHE_ENABLED=false` 且 `debuggable` 语义正确 | PASS | `07-config-facts.txt`：debug `RAW_CACHE_ENABLED=true`、release 与 releaseLike 均 `false`；`aapt2` 对 release APK 无 `application-debuggable` 行 |
| A13 | 文档与代码单一真源（常量/工具/配置全文一致） | PASS | `03-doc-vs-code.txt`、`03b-doc-vs-code-basename.txt`：`settings.gradle.kts`、`gradle.properties`、`proguard-rules.pro`、`libs.versions.toml`、`Consts.kt`、`TimeUtil.kt`、`AppClock.kt`、`NetworkState.kt` 与 `IMPLEMENTATION.md` 代码块**逐字节一致** |
| A14 | 依赖纪律：无 `material-icons-extended` / 统计 / 推送 SDK | PASS | release APK dex 内 `material-icons-extended`、`firebase`、`umeng`、`jpush`、`bugly`、`appcenter`、`sentry` 类计数全 0；catalog 内无禁用项 |
| A15 | 体积门禁方向性核对（PLAN §16.2 ≤ 6291456 B） | PASS（M7 才正式判） | 未签名 release APK 3597503 B（`09` 各段命令，`app-release-unsigned.apk`），余量 2693953 B |

命令与退出码（可复跑）：

```bash
source $ANDROID_TOOLCHAIN_HOME/env.sh
gw "$SNAP/android" :app:assembleDebug --rerun-tasks          # EXIT=0（38 tasks executed）
gw "$SNAP/android" :app:testDebugUnitTest --rerun \
   --tests "com.keke.telecomflow.core.ShiftTest" \
   --tests "com.keke.telecomflow.core.TimestampTest"         # EXIT=0
gw "$SNAP/android" :app:assembleRelease                      # EXIT=0（R8 minify 通过）
```

## 2. 清单外发现（finding）

| # | 等级 | 位置 | 问题 | 证据 |
|---|---|---|---|---|
| F0 | INFO（流程） | 工作树 | 验收时工作树含未跟踪目录 `android/app/src/main/java/com/keke/telecomflow/data/`（他人并发实施中）。**就地构建不是 d238df7 的构建**：第一次 `assembleDebug` 编进了该目录的 `data/serial/TimeSerializers.kt`。本报告的构建/单测全部改在 `git archive d238df7` 快照上重跑 | 首次构建日志中的 `TimeSerializers.kt` 告警；`git status --porcelain` |
| F1 | MEDIUM | `IMPLEMENTATION.md:42-47` | §1.1 表头被写成两层：`| 项 | 本机状态 | 施工动作 |` + 分隔线 + 一段正文 + **再次**表头 + 分隔线。渲染结果是「一张只有表头的空表 + 一段文字 + 真正的表」，属本次提交引入的渲染缺陷 | `IMPLEMENTATION.md:42-47`；diff hunk `@@ -39,20 +39,24 @@` 的第一条 `+` 行 |
| F2 | MEDIUM | `IMPLEMENTATION.md:44`、`:49` | 「SDK / JDK / Gradle 缓存 / 工程缓存全在 toolchain 内」与事实不符：`android-toolchain/jdk/current -> /opt/homebrew/opt/openjdk@21/…`（Homebrew 系统 JDK）；`sdk/platforms/android-35`、`android-37` 是指向 `~/Library/Android/sdk/platforms` 的软链。换机、卸载 Homebrew JDK 或删旧 SDK 目录时会静默失效，而这段正是后来 AI 的上岗入口描述 | `07-config-facts.txt`（`readlink` 与 `ls -l $ANDROID_HOME/platforms`） |
| F3 | LOW | `IMPLEMENTATION.md:4216`、`:4240`、`:4242` | 越界改动：本次允许的文档改动只有 版本回填/§1.1/§1.5/§1.6/§1.7/§1.8，实际还改了 §10 的 M0 里程碑行与 §11 的风险 4 行。内容方向正确（同步 toolchain 路径、catalog 键名），但属越权；且同表 §11 风险 2（`:4240`）仍留旧结论「优先 AGP 8.14.x + Gradle 8.14.3 + `~/.gradle/wrapper/dists/…`」，与新落地的 AGP 9.5.3 + toolchain 入口直接矛盾 | `git diff -U0 6a2749b d238df7 -- IMPLEMENTATION.md` |
| F4 | MEDIUM（计划级） | `PLAN.md:807-811`、`IMPLEMENTATION.md:253-257`、`:4241` | `releaseLike = initWith(release) + isDebuggable=true` 在 AGP 9.5.3 下不再是「与 release 同一套 minify」的等价物：构建期明确告警 `BuildType 'releaseLike' is both debuggable and has 'isMinifyEnabled' set to true. All code optimizations and obfuscation are disabled for debuggable builds.`。N6 的 `RAW_CACHE_ENABLED` 断言仍成立（BuildConfig 字段确为 false），但「R8 裁剪后行为」不能在 releaseLike 上验，`IMPLEMENTATION.md:4241` 风险 3 仍写「用 `releaseLike` 复现」是错的。**建议 M7 前把 R8 侧证据改挂真 release**（本次已验证 `:app:assembleRelease` 可跑） | `09-offlist-r8.txt` B 段；`07-config-facts.txt` releaseLike 字段 |
| F5 | LOW | `android/gradle/libs.versions.toml:43` | `kotlin-android = { id = "org.jetbrains.kotlin.android" … }` 是死条目：AGP 9 下该插件不允许应用，全仓无任何 `libs.plugins.kotlin.android` 引用。文档 §1.4 同步保留（单一真源一致），但属残留，删掉不影响构建 | `grep -rn "kotlin.android"` 仅命中 toml 该行 |
| F6 | LOW（契约） | `IMPLEMENTATION.md:243,251` | `DEBUG_TOOLS_ENABLED` 这个 buildConfigField 在 `PLAN.md` 全文 0 提及，只有施工文档与代码有。属契约外开关（`6a2749b` 的文档已有，非本提交新增，但本提交把实现落地了）。要么在 PLAN 补一句，要么删 | `grep -c DEBUG_TOOLS_ENABLED PLAN.md` = 0 |
| F7 | LOW | `android/app/src/main/java/com/keke/telecomflow/MainActivity.kt:23-36` | 未调用 `enableEdgeToEdge()`；`targetSdk 37` 强制 edge-to-edge，M0 壳的 `Text` 会压到状态栏下。PLAN §16.2 明确要求用 `enableEdgeToEdge()`，属 M1 必补项（M0 只验能构建能启动，不构成本阶段 FAIL） | 源码；`07-config-facts.txt` targetSdk=37 |
| F8 | INFO | 合并后 Manifest | 依赖合并引入 `WAKE_LOCK`、`FOREGROUND_SERVICE`、`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` 三个本层未声明的权限。与 PLAN「无常驻前台服务」不冲突（只是权限声明），但 M2 审计 `dumpsys activity services` 时需确认没有真正的 foreground service | `07-config-facts.txt`（APK badging `uses-permission`） |
| F9 | LOW（敏感信息） | `tools/fixtures/device-baseline.txt:6,30+` | 入库了完整设备序列号 `10AG960U320021M`。PLAN §4.4 要求落真机基线，序列号不是账号凭据，但按 `AGENTS.md`「个人信息删除或 gitignore」可退一步只留后 6 位。本次不判 FAIL | 文件内容；手机号/IMSI/ICCID 扫描 `NO_PHONE_LIKE_STRINGS` |
| F10 | MEDIUM（工具链，非本仓库代码） | `android-toolchain/gw:10` | `CACHE="$TC/project-cache/$(basename "$PROJECT_ABS")"` 只按目录名做键：凡是叫 `android/` 的工程都共用一个 `project-cache/android`。本次实测该目录的 `executionHistory.bin` 同时含真实仓库与 `docs/review/…/verify/d238df7` 快照两个工程根，且存在 `buildOutputCleanup/`——两工程互相把对方 `app/build/outputs` 判成 stale 于是清掉（本次观测到快照里的 `app-debug.apk` 在一次别的构建后凭空消失，重跑即恢复）。**并发验收/多工程同时构建时，任何一方的 APK 都可能被另一方的清理删掉** | `gw:10`；`grep -l` 同时命中两个工程根；`ls project-cache/android/buildOutputCleanup` |

## 3. 逐条回答「清单外发现」的必答项

**读了哪条数据流 / 配置链**：`libs.versions.toml`（版本唯一真源）→ `settings.gradle.kts`（仓库与插件仓库）→ `build.gradle.kts`（插件表）→ `app/build.gradle.kts`（SDK 口径/变体/BuildConfig/R8 接线）→ `gradle.properties` → `proguard-rules.pro` → `gradle-wrapper.properties`（9.8.0）→ `AndroidManifest.xml` → `core/*` + `net/RequestBuilder.timestamp` → 两个单测 → 实际产物（APK badging / 合并 Manifest / R8 `configuration.txt` / `mapping.txt` / `usage.txt`）→ 与 `IMPLEMENTATION.md` §1.4–§1.6、§5.0、附录 B 的代码块做逐字节比对。

**AGP 9 去掉 kotlin plugin 后，R8 keep 是否仍覆盖 serialization / Glance**：**仍覆盖，且不由项目规则承担**。

- R8 实际加载的配置里含库自带的 consumer rules：`kotlinx-serialization-core-jvm:1.13.0` 的 `META-INF/com.android.tools/r8/kotlinx-serialization-common.pro` 与 `-r8.pro`（`configuration.txt:689-769`），`glance-appwidget:1.2.0` 的 `proguard.txt` 含 `-keep public class * extends androidx.glance.appwidget.action.ActionCallback`（`:137-160`）。这些规则经 AAR/JAR 传递，与 Kotlin 插件在不在无关。
- 正向实测（本次新增探针，不改实现）：在 d238df7 快照里加两个 `@Serializable` data class（`data/model/` 命中文档显式 keep 的包、`data/other/` 不在显式包）+ `Json.encodeToString` 保证可达，跑 `:app:assembleRelease`（R8 minify）→ 两个包里的 `$$serializer` 及其 `deserialize(...)` 在 dex 中均存活（各 13 条符号）。见 `10-serial-probe.txt`。
- 结论：serialization keep 无缺陷；`proguard-rules.pro` 里 `com.keke.telecomflow.data.model.**` 那条显式规则其实已被通用规则覆盖，属冗余但无害。

**compileSdkMinor 是否影响 targetSdk 语义**：**不影响，只解析编译平台目录**。

- 反向对照：把 `compileSdkMinor = 2` 从快照删掉、其余不动 → `:app:checkDebugAarMetadata` 直接失败（6 条 AAR metadata 问题，`:app is currently compiled against android-37.0`，`EXIT=1`），AGP 自己的提示就是「更新 compileSdk 可以与更新 targetSdk 分开做」。见 `09-offlist-r8.txt` A 段。
- 正向：带 `compileSdkMinor = 2` 时合并后 Manifest 仍是 `targetSdkVersion="37"`、`minSdkVersion="36"`，APK badging `compileSdkVersion='37'`。即 `compileSdk 37 + compileSdkMinor 2` 满足 PLAN 的 targetSdk 口径，没有偷偷把 targetSdk 变成 37.2。

**Glance / Compose 版本同批**：compose BOM `2026.11.01` → `compose.ui 1.13.0` / `material3 1.5.0`，`glance-appwidget 1.2.0` 与 compose 1.13.0 runtime 同批（`configuration.txt` 中两者的 keep 规则都在同一次 R8 配置里，无 `Duplicate class`）；`:app:checkDebugDuplicateClasses`、`:app:assembleRelease` 均通过。M3 组件出现后仍需在真机复核 `provideContent` 反射路径。

## 4. 未验证

- 真机运行行为（本任务明确不要求装机）：冷启动是否崩、edge-to-edge 表现、N6 的 `run-as` 断言。
- release / releaseLike 的**运行时** R8 结果：本次只到「R8 配置正确 + 序列化器存活 + APK 可产出」，未在设备上跑反序列化。
- M7 体积门禁脚本与签名 APK：只给了未签名 release 的 3597503 B 方向性数据。
- Glance 组件（`FlowWidgetReceiver` / `ActionCallback`）尚不存在，其反射 keep 只有规则层证据。

## 5. 建议（给 lead 排后续）

1. 把 F1/F2/F3 合成一个文档修补小任务（只改 `IMPLEMENTATION.md`，不碰实现）：§1.1 去掉重复表头、把「JDK 在 toolchain 内」改成「`jdk/current` 软链到 Homebrew openjdk@21」、§11 风险 2 与 §1.8 口径统一。
2. F4 回 PLAN 重开：`releaseLike` 明确降级为「N6 的 BuildConfig 证据」，R8 侧证据改挂 `:app:assembleRelease`；同步修 `IMPLEMENTATION.md:4241`。
3. F5/F6 二选一：删 `kotlin-android` 死条目与 `DEBUG_TOOLS_ENABLED`，或在 PLAN 补契约。
4. 流程：并发实施期间禁止就地验收——一律 `git archive <commit>` 快照构建（本次 F0 就是活例子）。
5. F10 建议给 `gw` 加一层键：`project-cache/$(basename "$(dirname "$PROJECT_ABS")")-$(basename "$PROJECT_ABS")"` 或直接 `shasum <<<"$PROJECT_ABS"`，否则「所有人统一入口」本身会变成并发破坏源（APK 被别的工程清掉）。
