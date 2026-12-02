# M5：OriginOS / Jovi 智慧桌面（负一屏）与原子组件调研

- 方式：web-first（官方文档优先，社区/论坛说法只作线索）。vivo 开放平台是 SPA，正文通过 `r.jina.ai` 渲染后读取；抓取日期 2026-12-02。
- 纪律：每条标 **事实 / 推断 / 未知**；官方文档没写的一律记「未知」，不等同于「不支持」。
- 本文不涉及真机取证；「待真机验证」清单里的命令由 android-dev 执行。

## 1. 结论

### C1 负一屏的第三方接入形态是「快应用卡片 / 原子功能」，不是原生 AppWidget —— **事实**

vivo 官方《快应用场景入口》明确写：负一屏「开发者服务以快应用卡片、原子功能形式接入，用户订阅后在快应用卡片、快捷功能区域快速拉起相关服务」，
用户右滑进负一屏后「设置-常驻服务-添加卡片」。
来源：<https://dev.vivo.com.cn/documentCenter/doc/439>（章节「一、负一屏」）

### C2 vivo 原子组件是「APK 内声明的组件」，但要申请权限 + 审核 + 商店上架才进组件库 —— **事实**

《原子组件接入流程》写明：应用须已在 vivo 应用商店上架 → 首次接入发邮件至 `oosyzzj@vivo.com` 申请接入权限 →
管理后台上传「携带原子组件的应用 apk」→ 审核 7–10 个工作日 → 通过后把含该组件的应用从应用商店上架 →
「更新应用后的用户将在手机原子组件库一级页面看到您的组件」。
来源：<https://dev.vivo.com.cn/documentCenter/doc/850>

### C3 原子组件平台对外宣称覆盖「手机桌面 + 智慧桌面（负一屏）」—— **事实（平台宣传口径）**

平台页称原子组件「应用信息零层级展示在桌面和负一屏」，优势包括「支持在手机桌面、智慧桌面展示」。
这只说明平台支持这两处触点，不等于任意 AppWidget 自动出现。
来源：<https://dev.vivo.com.cn/promote/atomiccomponent>

### C4 原子组件有三条硬约束，直接影响 M5 卡片设计 —— **事实**

- 桌面内存占用 ≤ 10 MB；
- **被动间隔刷新时间 ≥ 12 h**；
- 尺寸仅 `2x2` / `4x2` / `4x4` 三种（OS 5.0+ 展示在组件库一级页面）。
来源：<https://dev.vivo.com.cn/documentCenter/doc/841>（3.1 原子组件内容设计）

### C5 Jovi 卡片组件库是快应用（`.ux`）技术栈 —— **事实**

官方卡片组件库（vivo-cards-suits）的组件以 `<import src=".../jovi/component-list-item-a/index.ux">` 形式在快应用 `.ux` 文件中使用，
覆盖 Jovi 语音、智慧识屏、智慧桌面、Jovi 主页等场景。说明卡片生态与原生 Android View 体系分离。
来源：<https://vivoquickapp.github.io/vivo-cards-suits/guide/jovi/component-list-item-a.html>、<https://vivoquickapp.github.io/vivo-cards-suits/>

### C6 原生 Glance AppWidget 能在系统「组件」列表出现（项目内既有结论）—— **事实（项目内部实测，不来自 web）**

PLAN §10.1：OriginOS「原子组件」在系统层兼容标准 Android `AppWidget`，实现 `GlanceAppWidget` 后出现在「长按桌面 → 组件 → 更多组件」，
按 2×1 / 4×1 提供。本次 web 检索**未找到** vivo 官方文档对「原生 AppWidget 是否进负一屏」的正面说明。

### C7 负一屏大概率不收录普通 AppWidget —— **推断**

依据 C1（负一屏接入形式写明是快应用卡片/原子功能）+ C2（原子组件要审核上架）+ C5（卡片是快应用栈）：
原生 APK 的 AppWidget 没有出现在 vivo 文档的负一屏接入路径里。仍需真机确认（见 §3 T2）。

### C8 走原子组件路线需要应用商店上架与审核，自用侧载包进不了组件库一级页面 —— **推断**

C2 的流程要求「应用已在商店上架」并「审核通过后再从商店上架」；我们的 APK 是自用侧载（不入商店），因此即使声明了原子组件，
也不会进入用户可见的组件库一级页面。自用场景更适合继续用标准 AppWidget + 常驻通知。

### C9 Q1（Worker 主动 `updateAll()` 的频率限制）—— **未知**

官方文档只对原子组件写了「被动间隔刷新 ≥ 12h」（C4），没有对原生 AppWidget 的主动 `updateAll()` 说明频率上限。
检索到的论坛/博客说法（如第三方文章讨论 Glance 频繁更新失效）不足以作为结论。
来源（仅线索，非结论）：<https://www.volcengine.com/article/1223459>

### C10 Q3（负一屏自定义卡片：URL Scheme / 本地 HTML）—— **未知**

官方负一屏章节只列「快应用卡片 / 快捷功能」（C1），未提 URL Scheme 或本地 HTML 卡片；本次未检索到官方支持文档。按“未写明≠不支持”，列入真机验证。

### C11 Glance 自身已知崩溃 case（平台无关）—— **事实（AOSP issue 存在）/ 未知（OriginOS 是否更易触发）**

Google issue tracker 有 `Broadcast already finished` 类 Glance 崩溃单（257513022）；是否在 OriginOS 上高频出现，本次无证据。
来源：<https://issuetracker.google.com/issues/257513022>

### C12 Q5（应用被冻结/深度睡眠时组件刷新）—— **未知**

官方文档未说明；社区普遍讨论国产 ROM 后台限制，但无 vivo 官方口径。需真机（§3 T5）。

## 2. 对 M5 方案的影响

| 原计划（PLAN §10.2） | 本次调研后的判断 |
|---|---|
| Q2 负一屏是否收录第三方 AppWidget | 官方文档只写快应用卡片/原子功能（C1），**倾向于不收录**（C7），须真机确认；若不收录，按 PLAN 退路走「常驻通知 + 桌面小组件双入口」 |
| Q4 vivo 原子组件 SDK 是否对第三方开放 | **开放但门槛高**：商店上架 + 邮件申请权限 + 组件审核 7–10 天（C2）；自用侧载包不适配此路径（C8） |
| 卡片尺寸 2×1 / 4×1 | 原子组件只支持 2×2 / 4×2 / 4×4（C4）；标准 AppWidget 不受此限，继续按 2×1 / 4×1 做（C6） |
| 15 分钟主动刷新 | 原子组件要求被动刷新 ≥ 12h（C4）；我们的主动刷新逻辑只对标准 AppWidget 生效，走通知/Worker 通道，不受其约束 |
| Q3 本地 HTML 卡片 | 无官方支持证据（C10），不投入；若真机发现负一屏有「网页卡片」入口再评估 |

## 3. 必须真机验证的清单（命令给 android-dev 执行）

> 设备：Android 17 / OriginOS 7（PLAN §4.4）。所有结论以 `dumpsys` 输出与手工 UI 路径为准，不用社区说法替代。

| 编号 | 验证项 | 命令 / 操作 | 判据 |
|---|---|---|---|
| T1 | 标准 AppWidget 是否出现在「长按桌面 → 组件 → 更多组件」 | `adb shell dumpsys appwidget \| sed -n '/com.keke.telecomflow/,/^$/p'` | 输出含我们的 `FlowWidgetReceiver` 且 `bound=` 非空 |
| T2 | 负一屏（Jovi 智慧桌面）能否添加/收录我们的 AppWidget | 1) `adb shell dumpsys activity providers \| grep -i -E "jovi\|negativescreen\|smartdesktop"`；2) 手工：右滑进负一屏 → 设置/常驻服务 → 添加卡片，看列表是否出现 `com.keke.telecomflow` | 出现即「收录」，不出现即「未收录」（同时记录负一屏卡片列表里的三方条目作为反证） |
| T3 | 负一屏卡片是否支持自定义（URL Scheme / 本地 HTML） | 手工：负一屏 → 添加卡片 → 是否有「网页/链接」类入口；`adb shell dumpsys package com.vivo.jovi* \| head -40`（确认组件包名） | 有入口才评估，否则判「不支持/未知」 |
| T4 | 主动 `updateAll()` 的实际生效与频率 | 连续触发刷新（`adb shell am broadcast -a android.appwidget.action.APPWIDGET_UPDATE -n com.keke.telecomflow/.widget.FlowWidgetReceiver` 若干次，间隔 60s），每次后 `adb shell dumpsys appwidget \| grep -E "lastUpdate\|updatePeriod"`；配合 `adb logcat -s AppWidgetServiceImpl` | 记录实际生效次数与间隔，无需“准点”结论 |
| T5 | 冻结/深度睡眠/待机下组件刷新 | `adb shell am set-standby-bucket com.keke.telecomflow restricted`；`adb shell dumpsys deviceidle force-idle`；等待 ≥ 1 个刷新周期后 `adb shell dumpsys appwidget` + `adb shell dumpsys deviceidle \| head -30`；`adb shell am set-standby-bucket com.keke.telecomflow active` 复原 | 记录刷新是否被推迟、组件是否变旧值/空白 |
| T6 | 原子组件库一级页面是否出现我们的组件（自用侧载包） | 长按桌面 → 组件 → 一级页面翻找；`adb shell pm list packages \| grep -i -E "vivo.*(atomic\|widget)"` | 预期不出现（C8）；若出现需重新评估是否需要审核路径 |
| T7 | 通知栏常驻入口是否可用（退路） | `adb shell dumpsys notification --noredact \| sed -n '/com.keke.telecomflow/,/^$/p'` | 有活动通知即退路可用 |

## 4. 来源清单

- vivo 开放平台《快应用场景入口》负一屏章节：<https://dev.vivo.com.cn/documentCenter/doc/439>
- vivo 开放平台《原子组件接入流程》：<https://dev.vivo.com.cn/documentCenter/doc/850>
- vivo 开放平台《原子组件产品规范》（内存/刷新/尺寸）：<https://dev.vivo.com.cn/documentCenter/doc/841>
- vivo 开放平台原子组件平台页（桌面 + 智慧桌面触点、审核流程）：<https://dev.vivo.com.cn/promote/atomiccomponent>
- vivo 官方卡片组件库（快应用 `.ux` 组件）：<https://vivoquickapp.github.io/vivo-cards-suits/>
- Glance 崩溃 issue（AOSP）：<https://issuetracker.google.com/issues/257513022>
- 第三方文章（仅线索）：<https://www.volcengine.com/article/1223459>
- 项目内既有结论：`PLAN.md` §10.1 / §10.2

## 5. 未验证与风险

- 本次全部为 web 取证：官方文档未覆盖「原生 AppWidget 与负一屏的关系」，C7/C8/C10/C12 属推断或未知，结论以 §3 真机输出为准。
- vivo 文档站是 SPA，正文依赖 JS 渲染；本文引用的是渲染后的官方文本，若后续页面改版需重新核对（抓取日期 2026-12-02）。
- 原子组件若真要做，需商店上架 + 审核 7–10 个工作日（C2），与「自用工具、侧载安装」定位冲突，不建议在 M5 内投入。
