# 电信流量助手（Android 原生）—— 项目计划

> 版本 **v2.6** · 2026-12-07 · 修订明细见 §18（短表）
> 目标设备：Android 17 / vivo OriginOS（单设备自用；`compileSdk` / `targetSdk` = 37，`minSdk` = 36）
> 形态：自用原生 App，侧载安装，不上架应用商店
> 调度前提：全链路不使用前台服务（FGS = 0），刷新由 alarm + WorkManager 驱动（§7.2）
> Android 16：仅尽力安装，不做兼容验收；Android 15 及更低版本不支持（`minSdk 36`，§16.2）
> 文档分工：**本文件是契约真源**；理解文档见 `docs/`（入口 `docs/README.md`），上手纪律见 `AGENTS.md`

## 1. 背景

系统「流量管理」只有本地统计（需手动填总量，与运营商后台差数十至上百 MB），桌面没有「剩余套餐流量」入口。
社区方案（青龙、Docker API、Home Assistant 集成）都能取到数据，但都依赖一台常年在线的服务器，
本质只是替「登录」做 RSA 加密。电信 token 长效：登录只需一次，查询只要带 token。因此本项目只做两件事：

① 把「一次性登录」挪到电脑端：`get_token.py` 登录后写出 `token_v2.json` 并在终端打印同一份 JSON，
用户在 App 里**手动粘贴导入**；② 手机端只做「带 token 的 POST + 本地缓存 + 三处展示」，
无自建服务器、无第三方云端服务、无统计 / 推送 / 广告 SDK（OkHttp、Compose、WorkManager 属于本地开发库）。

**定位是单设备自用**：不为多账号、多机型、低版本兼容、导入便利性做额外工程；唯一导入路径是手动粘贴 JSON，
不需要任何采集类权限。

## 2. 目标与非目标
### 目标
- 桌面/通知栏常驻显示剩余通用流量，一眼可见（通知可关，语义见 §7.6）
- 定时刷新 + 手动刷新（间隔与静默期取值见 §7.1；Doze 下实际间隔会拉长，见 §7.2）；完整展示流量（通用 / 专用 / 各流量包）、语音、短信
- 日均可用与月底预测（口径见 §11）；APK ≤ 6 MB，无常驻前台服务（门禁见 §16.2）

### 非目标
- 不做多账号 / 家庭共享套餐管理（预留数据结构，不做 UI）
- 不做充值、办理、变更套餐等写操作
- 不联网上报数据，不集成统计 / 推送 / 广告 SDK；不兼容非电信运营商
- 不做实时监控 / 秒级轮询：触发间隔由系统调度器决定，App 不承诺准点（§7.2）
- 不做其它导入方式；首版唯一导入路径：电脑端 `get_token.py` 产出白名单 JSON → 手动粘贴

## 3. 需求清单

| 编号 | 需求 | 优先级 | 阶段 |
|---|---|---|---|
| R1 | 电脑端 `get_token.py` 一次性登录 → `token_v2.json` / 终端打印 JSON → App 手动粘贴导入 token | P0 | M0（脚本）/ M1（App） |
| R2 | 手动刷新，展示流量/语音/短信 | P0 | M1 |
| R3 | 定时刷新：15 / 30 / 60 分钟（默认值见 §7.1） | P0 | M2 |
| R4 | 夜间静默：00:00–07:00 不发请求 | P0 | M2 |
| R5 | 通知栏常驻显示剩余流量（可关闭，见 §7.6） | P0 | M2 |
| R6 | 桌面小组件（2×1 / 4×1） | P1 | M3 |
| R7 | vivo 负一屏展示 | P1 | M5（需调研） |
| R8 | 日均可用流量计算 | P1 | M4 |
| R9 | 月底用量预测与超支预警 | P2 | M4 |
| R10 | token 失效一键重导入 | P0 | M2 |
| R11 | 流量包明细列表 | P1 | M2 |
| R12 | 协议字段实测反推（原始 JSON 落盘 → 字段表） | P0 | M0 |
| R13 | APK 体积门禁（≤ 6 MB，AGP R8 混淆/裁剪 + 单 ABI） | P1 | M7 |

阶段列只写 M 编号，M0–M7 见 §13（状态表）。
**关于「短信」**：接口已知只有 `flowInfo` / `voiceInfo` / `balanceInfo`，**实测确认无短信节点**（V2 已结项）：
`smsLeft` 恒为 `null`，UI 显示「—」并标注「运营商未提供」，不编造。

## 4. 实测技术结论
本章 4.1–4.3 是**已在电脑端做过**的协议实测；4.4 是**真机实测**的基线记录，二者不混写。

### 4.1 TLS 可用，但必须带 SNI
```
openssl s_client -connect appfuwu.189.cn:9021 -servername appfuwu.189.cn
  subject = /C=CN/.../O=中国电信股份有限公司全渠道运营中心/CN=*.189.cn
  Protocol = TLSv1.3   Cipher = AEAD-CHACHA20-POLY1305-SHA256   Verify return code: 0 (ok)
```

- OkHttp 默认配置即可，**不需要** `SSLAdapter`、不需要降低 SECLEVEL、不需要信任所有证书；禁止 IP 直连；禁止 `hostnameVerifier` 返回 true
- **必须用域名访问**：不带 SNI 时返回 `*.ctcdn.cn` 的证书（CDN 默认证书），hostname mismatch

### 4.2 查询接口存活，错误码结构清晰
空 token 实测返回：

```json
{"headerInfos":{"code":"X110","reason":"登陆用户名、token、clientType或者outTime为空"},"responseData":null}
```

| 错误码 | 含义 | App 处理 |
|---|---|---|
| `0000`（resultCode） | 成功 | 正常渲染 |
| `X110` | 鉴权字段为空 | 本地无 token：拦截不出网；服务端返回：进重导入、不计数、不退避（§7.4） |
| `X201` | token 失效 | 停止本周期重试，只发一次重导入入口，不进入退避（§7.4） |

### 4.3 查询不需要 RSA，也不需要 Cookie
`ChinaTelecomMonitor` 每次启动都用本地缓存的 `login_info` 构造全新 session 发起查询，此时无任何 Cookie 残留仍成功 → 查询仅依赖 `token` 一个凭据，这是「App 端不需要 RSA」的依据。

### 4.4 真机基线记录（M0 已实测）
首版只保证一台自用设备（Android 17）。M0 已在目标机执行并留存输出，原样落盘 `tools/fixtures/device-baseline.txt`，作为「目标设备」的事实依据；记录与预期不符时先报偏差，不改判据（本次偏差见下）。

| 项 | 实测值 |
|---|---|
| 型号 | vivo `V2609A`（`ro.product.device` = `PD2609`） |
| Android | 17（SDK 37） |
| 厂商系统 | `ro.vivo.os.version` = `17.0` |
| 屏幕 | 物理 1260×2750，密度 560 |
| 构建 | `ro.build.type=user`、`ro.debuggable=0`、`arm64-v8a` |
| 序列号 | 只留后 6 位脱敏：`*********20021M` |

**偏差记录（只报偏差，不改判据）**：开工前预期 `ro.vivo.os.version` 为 OriginOS 7.x，实测为 `17.0`——该机厂商系统版本号与 Android 大版本同步，功能判据（Android 17 / SDK 37、`minSdk 36`、小组件与边缘吸附布局）不变。

复跑命令（输出已原样归档，见 `tools/fixtures/device-baseline.txt`）：

```bash
adb shell getprop ro.build.version.release    # 17
adb shell getprop ro.build.version.sdk        # 37
adb shell getprop ro.vivo.os.version          # 17.0（预期 7.x → 偏差，见上）
adb shell getprop ro.product.model            # V2609A
adb shell wm size; adb shell wm density       # 1260x2750 / 560
```

## 5. 协议规格
### 5.1 查询接口
```
POST https://appfuwu.189.cn:9021/query/qryImportantData
Content-Type: application/json; charset=UTF-8
user-agent: P216010901
Accept: application/json
```

```json
{"content":{"fieldData":{"provinceCode":"<AuthCredential.provinceCode>","cityCode":"<AuthCredential.cityCode>",
  "shopId":"<AuthCredential.consts.shopId>","isChinatelecom":"0","account":"<手机号经凯撒+2>"},"attach":"test"},
 "headerInfos":{"code":"userFluxPackage","clientType":"<AuthCredential.clientType>",
  "timestamp":"yyyyMMddHHmm00","shopId":"<AuthCredential.consts.shopId>",
  "source":"<AuthCredential.consts.source>","sourcePassword":"<AuthCredential.consts.sourcePassword>",
  "userLoginName":"<手机号经凯撒+2>","token":"<AuthCredential.token>"}}
```
请求体只允许从 `AuthCredential` 取值；上表的默认值只在**导入时**解析一次（§5.5），运行期请求构造不得再出现硬编码常量。
常量默认值（唯一出处；导入时即解析为 `AuthCredential` 的有效值，请求构造不再查本表，见 §5.5）：

| 字段 | 默认值 | 说明 |
|---|---|---|
| `source` | `110003` | 固定，可被 payload `consts.source` 覆盖 |
| `sourcePassword` | `Sid98s` | 固定，可被 payload `consts.sourcePassword` 覆盖 |
| `shopId` | `20002` | 固定，可被 payload `consts.shopId` 覆盖 |
| `clientType` | `#12.2.0#channel50#iPhone 14 Pro#` | 可被 payload 覆盖，改它不用重打包 |
| `user-agent` 头 | `P216010901` | 可被 payload 覆盖；运行期取 `<AuthCredential.userAgent>` |
| `timestamp` | `yyyyMMddHHmm00` | 14 位，秒位固定 `00`；时区见下 |
| `account` / `userLoginName` | 手机号凯撒 +2 | 见 §5.2 |

`timestamp` 固定按 `ZoneId.of("Asia/Shanghai")` 生成（中国无夏令时，全年 `+08:00`），**不使用设备时区**：

```kotlin
private val CN_ZONE = ZoneId.of("Asia/Shanghai")
fun timestamp(): String = ZonedDateTime.now(CN_ZONE).format(DateTimeFormatter.ofPattern("yyyyMMddHHmm00"))
```

### 5.2 手机号混淆（凯撒 +2）
```kotlin
fun shift(s: String, delta: Int = 2): String =
    s.map { ((it.code + delta) and 0xFFFF).toChar() }.joinToString("")
```
编码 11 位手机号 → 11 字符（8 个字符变为 `2`，形如 `35:22222222`）；反向 `delta = -2` 逐字符还原
（解码共享套餐号码）。具体测试向量在 `android/app/src/test/java/com/keke/telecomflow/core/ShiftTest.kt`。

### 5.3 响应结构
```
{"headerInfos":{"code":"...","reason":"..."},
 "responseData":{"resultCode":"0000","data":{
   "flowInfo":{
     "totalAmount":   {"used":KB,"balance":KB,"over":KB},      // 直取，不推导
     "commonFlow":    {"used":KB,"balance":KB,"over":KB},      // 只有 used/balance/over
     "specialAmount": {"used":KB,"balance":KB},
     "flowList":[{"title":"...","leftTitle":"...","leftTitleHh":"10.14GB",
                  "rightTitle":"...","rightTitleHh":"...","rightTitleEnd":"..."}]},
   "voiceInfo":   {"voiceDataInfo":{"used":分,"balance":分,"total":分},
                   "voiceBars":[{"title":"国内通用语音","leftTitle":"已用","leftTitleHh":"0分钟",
                                 "rightTitle":"剩余","rightTitleHh":"6002分钟","rightTitleEnd":"/6002分钟"}]},
   "balanceInfo": {"indexBalanceDataInfo":{"balance":"元","arrear":"元"}}}}}
```
解析规则（硬约束）：

| 规则 | 内容 |
|---|---|
| 剩余流量 | 一律取接口 `balance`（KB）。`commonFlow` **没有** `total`，禁止用 `total - used` 反推剩余 |
| 总流量 | `totalAmount` 的 `used` / `balance` / `over` 与 `specialAmount` 的 `used` / `balance` 原样落到模型（§8）；进度条需要通用总量时才用 `commonUsedKb + commonBalanceKb` 派生，该派生值不落盘 |
| 余额 / 欠费（v1.4） | `balanceInfo.indexBalanceDataInfo.balance` 是**字符串**（元），按 String 原样存为 `balanceYuan`；**欠费口径取 `arrear`**：非空优先落 `arrearYuan`，空/缺回落 `balance`。比较/计算转 Long 分；**不用 `Double`** |
| 语音（v1.4） | **主口径 = 通用语音**：`voiceInfo.voiceBars` 中标题含「通用」的条目，`rightTitleHh` → `voiceGeneralBalanceMin`、`leftTitleHh` → `voiceGeneralUsedMin`（解析「6002分钟」这类文案为分钟整数）；不存在「通用」条目时回落 `voiceDataInfo.balance` / `used`。标题含「专用」的条目 → `voiceDedicatedBalanceMin`（明细单列） |
| 语音合计 | `voiceDataInfo` 的 `used` / `balance` / `total` 全部保留为合计值（`voiceUsedMin` / `voiceBalanceMin` / `voiceTotalMin`），**不覆盖**主口径；真实数据里合计 = 通用 + 专用（如 8002 = 6002 + 2000） |
| `flowList` | `leftTitle` / `rightTitle` 多组合（已用+剩余 / 超出 / 达量降速），按 §8 的四分支处理，无法识别的条目保留原文或跳过，**不编造数值** |
| 字段缺失 | 接口未返回的节点一律落 `null`（模型字段可空），**禁止用 0 兜底**；0 表示「接口明确给了 0」，与 null 在 UI 与公式中语义不同（§8、N10） |

单位约定：流量 **KB**、语音**分钟**、余额**元（字符串）**；UI 统一转 GB / 分钟 / 元。文案型数值（`10.14GB`）的换算规则见 §8。

### 5.4 登录接口（仅电脑端）
```
POST https://appgologin.189.cn:9031/login/client/userLoginNormal
```

- `code = userLoginNormal`；`phoneNum` / `authentication`：凯撒 +2
- `loginAuthCipherAsymmertric`：RSA(PKCS1_v1_5) 加密 `iPhone 14 13.2.{uuid12}{手机号}{yyyyMMddHHmmss}{服务密码}0$$$0.`，公钥固定（见 `ChinaTelecomMonitor/telecom_class.py`）
- 成功：`responseData.resultCode == "0000"`，取 `loginSuccessResult` 的 `token` / `provinceCode` / `cityCode`
- 服务密码来源见 §16.3（env 或 `getpass`，禁止命令行参数与日志）
App 端不实现登录，只消费导出的结果。

### 5.5 导入 payload（v2）
`get_token.py` 输出 v2：写 `token_v2.json`，并在终端打印同一份 JSON 供手动粘贴（样例见 §17）：

| 字段 | 必填 | 说明 |
|---|---|---|
| `v` | 是 | 固定 `2` |
| `phone` | 是 | UI 展示确认 |
| `token` | 是 | 长效 token |
| `provinceCode` / `cityCode` | 是 | 登录返回 |
| `clientType` | 否 | 缺省用 §5.1 默认值；改它不需要重打包 APK |
| `userAgent` | 否 | 缺省 `P216010901` |
| `consts` | 否 | `source` / `sourcePassword` / `shopId`，缺省用 §5.1 默认值 |
| `at` | 是 | ISO-8601 带 offset（如 `+08:00`），用于提示「凭据已使用 x 天」 |

导入校验（**全有或全无**：全部通过才进入写盘流程，写盘本身跨两个文件、非原子，见下；任一致命项失败则旧凭据逐字节不变，§8、N8）：

| 情况 | 处理 |
|---|---|
| 必填字段缺失 / 空串 / 类型错误 | 整体拒绝，提示具体字段，**不覆盖**已存凭据 |
| `at` 缺失或不是带 offset 的合法 ISO-8601 | 整体拒绝（不做「现在」兜底） |
| `v` 缺失 / 非整数 / ≠ 2 | 整体拒绝，提示「payload 版本不支持」，不猜测解析 |
| 可选字段缺失 | 属正常路径：解析为 §5.1 默认值后写入有效值 |
| 可选字段存在但空串 / 类型错误 | 仅该项回落默认值并逐项提示，其余字段照常导入 |
| `userAgent` 存在但非法 | 可见 ASCII 之外（换行 / 制表 / 控制符 / 非 ASCII）或空串 → 按「可选字段非法」处理：`warning` + 回落 `ImportDefaults.USER_AGENT`，其余字段照常导入。判定唯一实现是 `core/HttpHeader`（`isValidValue` / `sanitize`，区间 `0x20–0x7E`） |
| `consts` 部分子字段错误 | 逐子字段回落（`source` / `sourcePassword` / `shopId` 各自独立） |

导入成功后 `AuthCredential` 内已全是**最终有效值**（并带 App 生成的新 `importId`），请求构造只读 `AuthCredential`。

**三步写序（唯一收口点 `AppGraph.importCredential()`）**，整体在 `NonCancellable` 中执行，页面退出 / 切换 Tab 不中断写序：

1. 原子写 `auth.preferences_pb`（新凭据，含新 `importId`）
2. 复位 `ScheduleState.needsReimport` / `reimportPrompted` / `failStreak` / `nextEligibleAt`，并写 `acknowledgedImportId = importId`
3. 重排 alarm（`AlarmScheduler`）

三步**跨 DataStore 非原子**（不引入跨库事务）：任一步之间崩溃由启动恢复规则兜底（§8）。无效 payload 在**任何写入之前**整体拒绝。payload 变更（`clientType` 换代、常量调整）只需改 `get_token.py` 常量后重新导入，与 APK 版本解耦。

**请求构造侧兜底**：落盘的旧凭据若 `userAgent` 仍含非法值（不在 `0x20–0x7E` 区间或空串），构造请求时一律回落 `ImportDefaults.USER_AGENT`；请求构造异常按 HTTP 失败参与 `failStreak` / 退避（§7.4），**不得穿透出 `TelecomApi.query()`**。

## 6. 架构
```
[电脑端 tools/get_token.py] ──登录(RSA)──▶ token_v2.json + 终端打印 JSON
        └─手动粘贴──▶ [App 导入页] ──校验 v/必填/at──▶ Keystore AES-GCM ──▶ DataStore(AuthCredential)
触发源（全部收敛到一个闸门）
  alarm setAndAllowWhileIdle（主通道） | PeriodicWorkRequest 15/30/60（恢复入口）
  BOOT_COMPLETED → OneTimeWork | 解锁/亮屏（App 前台注册）| 网络回连（进程活着时）
  手动：下拉 / 首页按钮 / 组件刷新键 / 通知 action
        ▼
  RefreshGate（唯一判定点）：token/重导入 · 离线 · 30 秒防抖(lastAttemptAt) · 静默期 · 最小间隔(lastSuccessAt) · 退避(nextEligibleAt)
        ▼ 通过
  enqueue 一次性 Worker（unique work 链：SCHEDULED/BOOT/CONNECTIVITY = KEEP；MANUAL = APPEND_OR_REPLACE）
        ▼
  RefreshWorker（薄壳，只读 input trigger）→ RefreshCoordinator（唯一出网点）：读最新 AuthCredential + ScheduleState → 以 input trigger 过权威闸门
        │  Verdict.Run：ScheduleStateStore 原子写 lastAttemptAt=now → 直接 POST（之间不再过闸）
        │  Verdict.Skip：Result.success()，不写 lastAttemptAt
        ├──▶ ScheduleState（先写 lastSuccessAt 等调度字段）
        ├──▶ AlarmScheduler（唯一候选时刻函数，§7.2）
        ├──▶ FlowSummary（后写 fetchedAt；仅 RAW_CACHE_ENABLED=true 的 debug 写 cacheDir/last_raw.json）
        └──▶ Glance 小组件 + 常驻通知 + UI 状态（只读缓存，不发请求）
```
设计原则：

1. 小组件、通知、App UI **只读缓存，绝不自己发请求**；所有网络活动收敛到 `RefreshCoordinator.runOnce()` 这一个出口（`RefreshWorker` 只是薄壳），避免并发、风控叠加、状态不一致。触发源有多个，判定只有一处 `RefreshGate`；alarm、periodic、手动共用同一 unique work 链（§7.2），保证不双触发。
2. 接收器/闹钟里**不做网络**：`AlarmReceiver` 与 `BootReceiver` 只做「过闸门 → enqueue」，且无论闸门结果如何都**无条件**调用 `AlarmScheduler` 重建下一次 alarm（§7.2）；`goAsync()` 的 ~10 秒预算不够一次带重试的 HTTPS 请求（执行契约见 §7.2）。不使用前台服务，常驻通知由 `NotificationManager` 直接维护（§7.2）。
3. 调度状态与展示数据分离：`FlowSummary.fetchedAt` 只是 UI 展示镜像，调度判定一律读 `ScheduleState`（§7.8）。

## 7. 刷新策略
### 7.1 周期与默认值（唯一出处）

| 设置项 | 默认 | 可选 / 取值 | 说明 |
|---|---|---|---|
| 刷新间隔 | 15 分钟 | 15 / 30 / 60 分钟 | `baseInterval`；目标节奏，非硬保证（§7.2） |
| 夜间静默 | 开启 | 00:00–07:00 | 静默期内定时类触发零请求（N1） |
| 静默期结束补刷 | 开启 | 07:00 后首次触发即执行 | 仍受 30 秒防抖与退避约束 |
| 常驻通知 | 开启 | 开 / 关 | 关闭语义见 §7.6 |
| 精确刷新 | 关闭 | 开 / 关 | 默认关；开启时由前台跳系统授权（§7.7） |
| 电池优化白名单 | 仅引导 | — | 不静默申请，不阻断功能 |
| 失败退避 | 开启 | 1× / 2× / 4×，上限 4× 间隔 | 仅对「在线且非 X201」的失败计数（§7.4） |
| 手动刷新频率 | 仅 30 秒防抖 | 无小时上限 | **刻意取舍**：手动不设每小时次数上限，理论上限 2 次/分钟；自用单设备接受该风控/耗电风险，换取「点了就能看到最新」 |

正文只引用本表，不重复写数值。

### 7.2 调度实现与闸门契约
- **时钟基准与重排常量**：alarm 一律 `AlarmManager.RTC_WAKEUP`（与 `nextAlarmAt`、静默期同为墙上时钟；`ELAPSED_REALTIME_WAKEUP` 无法与 `dumpsys alarm` 的 when 对照）。`MIN_ALARM_LEAD = 30 s`（重排最小提前量）、`SCHEDULED_SKEW = 5 s`（早触发容差），定义见下文代码块。
- **主通道**：`AlarmManager.setAndAllowWhileIdle`。alarm 到点 → `AlarmReceiver` 过闸门 + `enqueue` 一次性 Worker → **无条件**调用 `AlarmScheduler` 重排下次 alarm（见下文闭环）。选它而不是 `setExactAndAllowWhileIdle`：**不需要**精确闹钟权限，Doze 下仍被放行；代价是触发时刻由系统决定——非精确闹钟在 Android 12+ 且未关电池优化时可能延后到触发后一小时内，低电耗模式下投递频率进一步受限（官方口径「正常约每分钟一次上限，低电耗下可能显著更长」）。只验证触发链完整与间隔分布，不把「15 分钟准点」当硬门禁（M2、N9）。
- **恢复入口**：`PeriodicWorkRequest`，周期 = `baseInterval`（WorkManager 硬下限 15 分钟），只负责闹钟丢失后的自恢复；**必须**走同一 `RefreshGate` 与同一 unique work 链，不直接查询接口。用户修改 `baseInterval` 时用 `ExistingPeriodicWorkPolicy.UPDATE` 重排 periodic，随后统一调用 `AlarmScheduler` 重算 alarm。
- **唯一 work 链**：所有触发 enqueue 到同一个 unique work name；`SCHEDULED` / `BOOT` / `CONNECTIVITY` 用 `ExistingWorkPolicy.KEEP` 合并（已有在途任务就不再加）；`MANUAL` 用 `ExistingWorkPolicy.APPEND_OR_REPLACE` 排队。
- **MANUAL 合并语义（刻意）**：在途任务保留它自己的 `trigger`（可能仍是 `SCHEDULED`），追加任务才是 `MANUAL`；不取消在途请求，也**不承诺**「一定再发一次 POST」——追加任务执行时按自身 `MANUAL` 过权威闸门：距 `lastAttemptAt < 30 秒` → `Skip(DEBOUNCED)` 并展示刚完成的缓存，不延迟重试、不补发；`≥ 30 秒` → `Run` 并补一次 POST。
- **Worker 输入与权威闸门**：`OneTimeWorkRequest` 的 `inputData` 保留 `trigger`（含 `Trigger.MANUAL`）；Worker 执行时读取**最新** `AuthCredential` + `ScheduleState`，用自身 trigger 调 `shouldRun` 做权威判定，不沿用 enqueue 时的初判结果（排队期间 token / 网络 / 时间可能已变，S15）。
- **接收器执行契约**：`AlarmReceiver` / `BootReceiver` 的 `onReceive()` 只做三件事：取 `goAsync()` → 投递到 `Dispatchers.IO` 的受控协程 → 结束前 `PendingResult.finish()`。禁止 `runBlocking`、禁止裸 `GlobalScope`、禁止 `onReceive` 返回后仍在跑的协程（系统在 ~10 s 后杀进程）。协程预算分两段：

  | 段 | 常量 | 内容 |
  |---|---|---|
  | request | `RECEIVER_BUDGET_MS = 7000` | DataStore 读取 + `RefreshGate` 判定 + enqueue |
  | reschedule | `RESCHEDULE_BUDGET_MS = 2000` | `AlarmScheduler` 重排 + `nextAlarmAt` 落盘 |

  两段合计 9 s，给 `goAsync()` 的 ~10 s 留余量；某段超预算**不中断流程**，降级为「无预算」继续执行，保证 `finish()` 恰好一次且仍尝试重排。`finish()` 写在 `finally`，协程抛异常也必须 `finish` 并仍尝试 reschedule；reschedule 在 `finally` 之前调用——闸门 `Skip`、enqueue 被 `KEEP` 合并、协程异常，都不影响重建下次 alarm（N9）。
- **alarm 闭环（唯一出口 `AlarmScheduler`）**：所有 alarm 只由 `AlarmScheduler` 安排，且 `nextAlarmAt` 落盘（§7.8）。候选时刻只由一个函数计算（唯一口径）：

```kotlin
private val MIN_ALARM_LEAD: Duration = Duration.ofSeconds(30)

fun nextAlarmCandidate(now: Instant, s: ScheduleState): Instant {
    val bySuccess = s.lastSuccessAt?.plus(s.baseInterval)
    val byBackoff = s.nextEligibleAt
    // 两个门槛都存在时取更晚者：effectiveInterval >= baseInterval，正常情况下 byBackoff 不会早于 bySuccess
    val earliest = listOfNotNull(bySuccess, byBackoff).filter { it > now }.maxOrNull()
        ?: now.plus(s.baseInterval)
    val quietAdjusted = if (s.quietHoursEnabled && isQuietHours(earliest)) nextQuietEnd(earliest) else earliest
    val notBeforeBackoff = if (byBackoff != null && byBackoff > quietAdjusted) byBackoff else quietAdjusted
    // 早触发 / 时钟回拨会让候选落在 now 附近；setAndAllowWhileIdle 对亚秒级重排会限流延后数分钟
    return maxOf(notBeforeBackoff, now.plus(MIN_ALARM_LEAD))
}
```

  1. `AlarmReceiver` 与 `BootReceiver` 无论闸门结果是 `Run` 还是 `Skip`、enqueue 成功还是被 `KEEP` 合并，结束前都**无条件**调用同一个 `AlarmScheduler` 安排下一次，保证链不断（N9）；`BOOT_COMPLETED` 不依赖 Worker 成功与否才排。
  2. 重排的**唯一收口点**是 `RefreshCoordinator.runOnce()` 的 `finally`：`Run` 成功、各类 `Skip`、异常都覆盖，统一调用 `AlarmScheduler` 按上面函数重算并落 `nextAlarmAt`；`RefreshWorker` 只转发结果，不再重复重排——每轮 Work 恰好一次 `set*`、一次 `nextAlarmAt` 落盘。成功时 `nextEligibleAt` 清空，候选退化为 `lastSuccessAt + baseInterval`；失败时取未来 `nextEligibleAt`。
  3. 候选时刻落在静默期 → 移到下一 07:00 边界，按「静默期结束补刷」执行；且不早于未来的 `nextEligibleAt`，不做每 15 分钟一次的空唤醒。
  4. token 失效（`X201` / 无 token）时 alarm 与 periodic 仍继续自恢复，但闸门不出网；重新导入成功后 `needsReimport` 清零，下一次 alarm 恢复正常出网。
  5. App 冷启动 / 回前台只做补刷，**不**调用 `AlarmScheduler` 顺延既有 alarm（避免用户点开 App 反而把定时器越推越远）。
  6. `nextAlarmAt` 允许被合理提前或延后（改间隔、退避、静默期边界都会动它），**不要求单调推进**；断言只看「非空、与 `dumpsys alarm` 对应、无重复/断链」。
- **PendingIntent 固定**：alarm 的 `PendingIntent` 固定 `requestCode = 1001`、`FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT`；同 requestCode + 等价 intent 使每次 `set*` **覆盖**上一个 alarm，无需显式 cancel，也不会出现重复条目——N9「无重复」断言据此成立。只有用户关闭全部定时刷新时才 `cancel()`。
- **手动改表兜底**：`RTC_WAKEUP` 依赖墙上时钟：手动改表会让既有 alarm 偏移；不做额外 receiver——`clockRewound` 守卫使其不锁死，periodic（`ELAPSED` 基准）在 ≤ `baseInterval` 内自愈，M2 实测出现偏移再评估。
- **不用 `Result.retry`**：在线失败一律返回 `Result.success()`，退避完全由 `ScheduleState.nextEligibleAt` + `AlarmScheduler` 控制，避免系统退避与本项目退避叠加成双退避。

```kotlin
enum class Trigger { SCHEDULED, MANUAL, RESUME_UNLOCK, CONNECTIVITY, BOOT }

enum class Reason { NEEDS_REIMPORT, OFFLINE, DEBOUNCED, QUIET_HOURS, BACKOFF, TOO_SOON }

sealed interface Verdict {
    data object Run : Verdict
    data class Skip(val reason: Reason) : Verdict
}

private val DEBOUNCE: Duration = Duration.ofSeconds(30)
private val SCHEDULED_SKEW: Duration = Duration.ofSeconds(5)

// 唯一判定点：alarm / worker / receiver / 手动全部调这一个函数
fun shouldRun(now: Instant, s: ScheduleState, trigger: Trigger, online: Boolean, hasToken: Boolean): Verdict {
    // 时钟回拨（手动改表 / NTP 大幅回跳）后 lastAttemptAt / lastSuccessAt 会落在 now 之后，
    // 此时任何「最小间隔 / 防抖」比较都无意义，按可执行处理，避免被锁死在未来时刻
    val clockRewound = (s.lastAttemptAt != null && now < s.lastAttemptAt) ||
                       (s.lastSuccessAt != null && now < s.lastSuccessAt)
    return when {
        s.needsReimport || !hasToken -> Verdict.Skip(Reason.NEEDS_REIMPORT)   // token 类一律先拦
        !online                      -> Verdict.Skip(Reason.OFFLINE)
        !clockRewound && s.lastAttemptAt != null &&
            Duration.between(s.lastAttemptAt, now) < DEBOUNCE -> Verdict.Skip(Reason.DEBOUNCED)
        trigger == Trigger.MANUAL    -> Verdict.Run                            // 只跳过静默期 / 退避 / 最小间隔
        isQuietHours(now, s.quietHoursEnabled) -> Verdict.Skip(Reason.QUIET_HOURS)
        !clockRewound && s.nextEligibleAt != null && now < s.nextEligibleAt -> Verdict.Skip(Reason.BACKOFF)
        !clockRewound && s.lastSuccessAt != null &&
            now < s.lastSuccessAt.plus(s.baseInterval).minus(SCHEDULED_SKEW) -> Verdict.Skip(Reason.TOO_SOON)
        else                         -> Verdict.Run
    }
}
```

- **类型纪律**：时间类型统一 `java.time.*`；`Duration` 一律 `Duration.ofSeconds(...)` / `multipliedBy(...)`，`Instant` 用 `plus` / `minus` 方法调用；不用 `kotlin.time` 的 `seconds` / `minutes` 扩展属性，也不对 `Duration` 用 `*` 运算符（编译不过）。
- `isQuietHours` 按 **`Asia/Shanghai`** 本地时间判定（与 §5.1 同一时区）——这是 N1 的判定基准；`quietHoursEnabled=false` 时不做静默期判定。
- **三个时间字段分工固定**：30 秒防抖锚点 = `lastAttemptAt`（真正出网的时刻）；正常最小间隔 = `lastSuccessAt + baseInterval`（`TOO_SOON`）；失败退避 = `nextEligibleAt`（只由在线失败写入，成功后清空）。三者互不代用，`lastSuccessAt` 同时是陈旧度真源。
- **`clockRewound` 口径冻结（明确不改）**：`now` 早于**任一**已记录时刻（`lastAttemptAt` / `lastSuccessAt`）即判回拨，时间类判据（防抖 / 退避 / 最小间隔）**全部跳过**；不拆成各锚点独立判断。逐锚点判断会得出「防抖跳过、最小间隔不跳过」这类自相矛盾的组合，回拨期各锚点相对 `now` 的先后本就不可信。
- `Skip` 分支**不写**触发相关时刻：离线 / `NEEDS_REIMPORT` / `QUIET_HOURS` / 退避 / 防抖被跳过时，`lastAttemptAt`、`lastSuccessAt`、`nextEligibleAt` 全部保持原值；只有 `AlarmScheduler` 会更新 `nextAlarmAt`（兜底重排，§7.2）。
- **写入顺序（唯一）**：enqueue 时只做一次**初判**用于快速拒绝；`RefreshWorker` 执行时读最新 `AuthCredential` + `ScheduleState`，以自身 input trigger 调 `shouldRun` 做**权威判定**。只有 `Verdict.Run` 才由 `ScheduleStateStore` 原子写 `lastAttemptAt = now`，随后**直接 POST**——写入与 POST 之间不再过闸（否则会用自己的防抖把自己锁死）；`Verdict.Skip` 一律不写 `lastAttemptAt`。`needsReimport=true` 在判定到 X201 / 无 token 时立即落盘。

| 触发源 | `Trigger` | 重导入/无 token | 静默期 | 离线 | 最小间隔（`TOO_SOON`） | `nextEligibleAt` 退避 | 30 秒防抖 | enqueue 策略 |
|---|---|---|---|---|---|---|---|---|
| alarm / `PeriodicWorkRequest` | `SCHEDULED` | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | `KEEP` |
| `BOOT_COMPLETED` → OneTimeWork | `BOOT` | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | `KEEP` |
| 网络回连（进程活着） | `CONNECTIVITY` | 拦截 | 拦截 | 不适用（已回连） | 拦截 | 拦截 | 拦截 | `KEEP` |
| App 冷启动 / 后台恢复 / 解锁亮屏 | `RESUME_UNLOCK` | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | 拦截 | `KEEP` |
| 下拉 / 首页按钮 / 组件刷新键 / 通知 action | `MANUAL` | **拦截** | **放过** | **拦截** | **放过** | **放过** | **拦截** | `APPEND_OR_REPLACE` |

`MANUAL` 是唯一跳过静默期、最小间隔与 `nextEligibleAt` 退避的触发源（用户点了一次就应看到结果），但 token / 离线 / 30 秒防抖与其它源完全一致——这三个是状态前提，不是节奏控制。首装 `lastSuccessAt == null` 只是**不触发** `TOO_SOON`，仍完整受 token / 离线 / 防抖 / 静默期 / 退避约束，不存在「首装任何情况都直接 Run」。

**为什么不用 `delay`、也没有前台服务**

1. `delay()` 只是进程内定时器：Doze 或 CPU 深睡时进程被挂起，它不唤醒设备，触发可漂移数小时；进程被杀则直接消失。常驻进程 / 常驻通知**不等于**持 wakelock，Doze 下同样不被调度——把「保活」当调度手段从根上就是错的。
2. Android 12+ 除官方豁免外，后台 `startForegroundService()` 抛 `ForegroundServiceStartNotAllowedException`（豁免含用户可见动作、精确闹钟、`BOOT_COMPLETED` 接收器、关闭电池优化、FCM 高优先级），依赖「是否命中豁免」不可靠。
3. 因此不用前台服务：常驻通知用 `NotificationManager` + `setOngoing(true)` 就够；前台服务只带来后台启动限制、类型声明与专用权限、与「通知可关」的冲突，Doze 下也拿不到更密刷新（依据见 §12.4）；触发交给系统调度器，网络执行交给 Worker。

### 7.3 触发式刷新

| 触发入口 | `Trigger` | 行为 |
|---|---|---|
| App 冷启动 / 从后台恢复 | `RESUME_UNLOCK` | 走完整闸门；**只补刷，不调用 `AlarmScheduler` 顺延既有 alarm** |
| 下拉刷新 | `MANUAL` | 跳过静默期、最小间隔与 `nextEligibleAt`，仍受 token / 离线 / 30 秒防抖 |
| 首页手动刷新按钮 | `MANUAL` | 同下拉刷新 |
| 小组件「刷新」键（见 §9） | `MANUAL` | 同上，不打开 App |
| 通知「刷新」action | `MANUAL` | 同上，不启动 App |
| 解锁 / 亮屏（App 前台注册） | `RESUME_UNLOCK` | 非静默期、不在退避窗口且距 `lastSuccessAt` ≥ `baseInterval` 才补刷（否则 `TOO_SOON`） |
| 网络回连（`NetworkCallback`） | `CONNECTIVITY` | 数据陈旧且非静默期才补刷；**仅进程活着时有效**（§7.9） |

`MANUAL` 只受 30 秒防抖约束（token / 离线属状态前提，与其它触发源一致，见 §7.2 表）：< 30 秒回缓存值，≥ 30 秒即执行，不受 15/30/60 分钟最小间隔、静默期与退避拦截。**这是刻意取舍**（§7.1）：手动不设每小时上限，理论上限 2 次/分钟，自用单设备接受该风控/耗电风险。手动与定时共用一个 unique work 链——若触发时已有在途任务，`APPEND_OR_REPLACE` 只保证手动意图进链，不取消在途请求；追加任务执行时自己过闸，`< 30 秒` 就展示刚完成的缓存，**不补发**（§7.2）。

### 7.4 失败退避与离线处理
网络判定只发生在**权威闸门**：`online` 是 Gate 的输入快照（`cm.activeNetwork` + `NET_CAPABILITY_INTERNET`）。Gate 执行前已离线 → `Skip(OFFLINE)`，直接 `return Result.success()`——不计失败、不推进退避、不改 `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt`（N3 只覆盖这一情形）。**Gate 已 Run 并写入 `lastAttemptAt` 之后不再复检网络**：POST 阶段即使断网，也按「已尝试的在线失败」处理（`failStreak+1` / `nextEligibleAt` 退避），避免同一请求既出网又不计数。

`effectiveInterval`（唯一退避口径）与 `nextEligibleAt`：

```kotlin
fun effectiveInterval(base: Duration, failStreak: Int): Duration = when {
    failStreak <= 1 -> base                       // 0 次：基准；第 1 次失败：1×
    failStreak == 2 -> base.multipliedBy(2)       // 第 2 次失败：2×
    else -> base.multipliedBy(4)                  // 第 3 次及以后：4×（上限即 4×）
}

// 在线失败：失败时刻 + effectiveInterval 排下一次
fun onOnlineFailure(now: Instant, s: ScheduleState): ScheduleState {
    val streak = s.failStreak + 1
    val interval = effectiveInterval(s.baseInterval, streak)
    return s.copy(failStreak = streak, nextEligibleAt = now.plus(interval))
}

// 成功：清零 failStreak、清空 nextEligibleAt、恢复 baseInterval，并复位重导入提示去重位
fun onSuccess(now: Instant, s: ScheduleState): ScheduleState =
    s.copy(lastSuccessAt = now, failStreak = 0, nextEligibleAt = null,
           needsReimport = false, reimportPrompted = false)
```
落盘顺序：**先**写 `ScheduleState.lastSuccessAt`（调度真源），**后**写 `FlowSummary.fetchedAt`（UI 镜像）；允许 UI 短暂滞后，禁止反向（§7.8）。

| 情形 | 行为 |
|---|---|
| 离线 | 直接返回成功，`failStreak` / `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt` 全不变；注册默认 `NetworkCallback`，回连时以 `CONNECTIVITY` 走闸门，数据陈旧且非静默期才补刷 |
| 在线失败（5xx / 超时 / 解析异常） | `failStreak +1`，`nextEligibleAt = 失败时刻 + effectiveInterval`（第 1 / 2 / 3 次及以后分别为 1× / 2× / 4× base），Worker 返回 `Result.success()` 交给 `AlarmScheduler` 排下次 |
| `X201` | 本次请求已合法写过 `lastAttemptAt`（它确实出网了）；**处理 X201 本身不再推进 `lastAttemptAt`**。**不计数、不退避**：`failStreak` **保持原值**（本次不 +1）、`nextEligibleAt` **显式置 null**（退出已有退避窗口）、`needsReimport = true`，停止本周期重试，`reimportPrompted` 只在 `false→true` 时展示一次入口；此后 `NEEDS_REIMPORT` Skip 也不推进 `lastAttemptAt`；alarm 与 periodic 继续自恢复但不出网，直到重新导入成功才恢复（重导入成功同时 `failStreak = 0`、`nextEligibleAt = null`） |
| `X110`（本地无 token，Gate 前） | `NEEDS_REIMPORT` Skip，未出网，`lastAttemptAt` 不变 |
| `X110`（服务端返回，防御路径，理论上已被上一条拦住） | 本次已出网，`lastAttemptAt` 保持 Gate 写入值（不回滚）；`needsReimport = true`、`failStreak` 本次不 +1、`nextEligibleAt` 置 null（与 X201 同口径）、`reimportPrompted` 仅 false→true 一次 |
| 200 但解析异常 | 保留上次结果，`failStreak +1` 走正常退避；仅 `RAW_CACHE_ENABLED=true` 的 debug 把原始 JSON 落 `cacheDir/last_raw.json` 排障；UI 标注「数据可能已过期（xx 分钟前）」 |

### 7.5 运行状态矩阵（S1–S17）

| # | 维度 | 触发条件 | 期望动作 | 可观察断言 |
|---|---|---|---|---|
| S1 | 通知开关 | 开 | 建常驻通知（`setOngoing(true)`），带「刷新」action | 活动通知段有条目；点 action（`MANUAL`）在 ≥ 30 秒防抖窗口外即使距 `lastSuccessAt` < `baseInterval`（最小间隔未到）也执行一次（N2 对照） |
| S2 | 通知开关 | 关 | 不创建/取消通知；定时刷新与小组件继续 | 活动通知段无本应用条目；主证据 = 调度记录按实际 `Run` / 重排发生变化且 `nextAlarmAt` 非空（不要求「推进」）；`fetchedAt` 仅在接口正常返回时作辅助（5xx/X201 不算失败）（N2） |
| S3 | 静默期 | 内（00:00–07:00） | `SCHEDULED` / `BOOT` / `RESUME_UNLOCK` / `CONNECTIVITY` Skip；`MANUAL` 放行 | 定时类零出网、`lastAttemptAt` 不变；`nextAlarmAt == nextAlarmCandidate`：通常为下一 07:00，若未来退避的 `nextEligibleAt` 更晚则取 `nextEligibleAt`（N1 / N9）；两次手动刷新间隔 ≥ 30 秒时各自 Run 并写入 `lastAttemptAt` |
| S4 | 静默期 | 外 | 按间隔刷新 | 取实际触发记录（`dumpsys alarm` / 应用触发日志），时间满足 `07:00 <= t < 次日 00:00`；改间隔后 periodic 用 `UPDATE` 重排且 alarm 重算 |
| S5 | 网络 | 离线 | `Skip(OFFLINE)`，失败计数不变 | 解析 `schedule.preferences_pb` 后仅比较 `failStreak` / `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt` 四字段前后一致；`nextAlarmAt` 变化属合法重排（N3） |
| S6 | token | 失效（`X201`） | 停止本周期重试，只发一次重导入入口，不退避 | 处理 X201 不再推进 `lastAttemptAt`、后续 Skip 也不推进；`failStreak` 保持原值（本次不 +1）、`nextEligibleAt` 显式变 null、`reimportPrompted` 仅 false→true 一次（N4） |
| S7 | 电池优化白名单 | 有 / 无 | 有：间隔更接近设定值；无：间隔拉长但功能不中断 | 记录触发间隔分布；不崩溃、有陈旧提示 |
| S8 | App 状态 | 前台 / 后台 / 深睡 | 前台：解锁亮屏以 `RESUME_UNLOCK` 补刷（距 `lastSuccessAt` < `baseInterval` 则 `TOO_SOON`）；后台与深睡：仅依赖 alarm/periodic，间隔拉长，回前台补刷 | `dumpsys activity services` 无自建服务；回前台补刷不改变既有 `nextAlarmAt`；被 `TOO_SOON` 时 `lastAttemptAt` 不变 |
| S9 | 流量包总量 | `0`（接口明确给 0）与 `null`（接口未给）两种 | 都不做除法；不画进度环；原值按接口原样显示（`0` 就显示 `0`，缺失显示「—」），派生量显示「—」 | 两种输入均无 `ArithmeticException` / `NaN` / `Infinity`；`0` 与 `null` 的原值渲染可区分（N5 / N10） |
| S10 | 通知权限（33+） | 允许 / 拒绝 | 允许：通知可见；拒绝：降级「仅组件 + App 内」并提示 | 无崩溃、有降级提示（§7.6） |
| S11 | 首装 | `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt` 均为 null（从未尝试/成功） | 不做 null `Instant` 运算；`lastSuccessAt == null` 只是**不触发** `TOO_SOON`，仍受 token / 离线 / 防抖 / 静默期 / 退避约束；满足全部条件才 `Run` 并写 `lastSuccessAt` | 首刷前后 `schedule.preferences_pb` 可解析且无异常；首刷成功前 `TOO_SOON` 分支不参与，首刷成功后 `lastSuccessAt` 非 null（N9） |
| S12 | 接口未知字段 | 节点缺失 / `flowList` 无法识别 | 字段落 `null`，不写 0；公式输入不齐则不算日均/预测 | UI 显示「—」；DataStore 中该字段缺失或为 null（N10） |
| S13 | 精确闹钟 | 未授权 / 运行中被撤销 | `canScheduleExactAlarms()` 为 false 或抛 `SecurityException` → 回落 `setAndAllowWhileIdle`，alarm 链不断 | `nextAlarmAt` 非空、与 `dumpsys alarm` 条目对应、无重复/断链（允许被提前或延后，不要求单调）；§7.7、N9 |
| S14 | 进程死亡后回连 | 进程已被杀，网络恢复 | 无 `NetworkCallback` 回调（已随进程消失）；等下一 alarm / periodic | 恢复网络后无立即出网记录；下一次出网发生在 `nextAlarmAt` 到点（§7.9） |
| S15 | 运行中手动刷新 | 已有 Worker 在途（其 trigger 可能为 `SCHEDULED`） | 在途任务保留原 trigger 继续完成；`MANUAL` 以 `APPEND_OR_REPLACE` 追加到链尾，不取消在途 | ①在途请求不中断；②追加任务 input trigger = `MANUAL` 并再过权威闸门；③距 `lastAttemptAt < 30 秒` → `Skip(DEBOUNCED)`、展示刚完成缓存、**无第二次 POST**；④`≥ 30 秒` → `Run` 且恰好多 1 次 POST；两种情况都以 `lastAttemptAt` 与请求计数为证（§7.2） |
| S16 | 无效导入 | `v` 非 2 / 必填缺失 / `at` 非法 | 原子拒绝，不写盘 | `auth.preferences_pb` 执行前后 sha256 一致（N8） |
| S17 | 时钟 | 早触发（≤ 5 s）/ 手动改表回拨 / NTP 回跳 | 早触发不判 `TOO_SOON`；任何重排满足 `nextAlarmAt - now >= 30 s`；回拨后时间类闸门不锁死 | 单测：`now = lastSuccessAt + baseInterval - 3 s` → `Run`；`- 6 s` → `Skip(TOO_SOON)` 且 `nextAlarmCandidate >= now + 30 s`；`lastAttemptAt = now + 1 h`（**非静默期**，如注入 14:00）→ `Run`；真机 `dumpsys alarm` 仅一条本应用条目且 `when >= now + 30 s`（N11） |

### 7.6 常驻通知与「通知开关」权限语义
`NotificationManager.notify()` + `setOngoing(true)`，低优先级 channel，不使用前台服务。点击通知开 App；action「刷新」→ 一次性 Worker，不启动 App。

**通知 id（唯一出处 `notify/NotificationIds`）**：常驻通知 `1001`（= `Consts.NOTIFICATION_ID`），重导入提醒 `1002`。

| 撤销时机 | 撤销的 id |
|---|---|
| 常驻通知成功重建（`SHOW`） | `1002`（避免「token 已失效」提示长期滞留） |
| `cancel()`：通知开关关闭 / 权限被拒的降级路径 | `1001` + `1002`，不留孤儿通知 |

「该撤销哪些 id」是纯函数 `cancelIdsFor(NotifyAction)`，单测直接断言三态返回值。

`POST_NOTIFICATIONS`（Android 13+）**只允许在前台 Activity 可见时申请**。请求的**唯一触发条件**（五条全部成立）：

1. Activity 处于前台组合内（`ScheduleState` 尚未读到时不判定）
2. 已出现首次成功数据（`FlowSummary.fetchedAt != null`）
3. `notificationsEnabled == true`
4. 当前**未授权**
5. `notificationPermissionAsked == false`

申请**前**先置 `notificationPermissionAsked = true`：会话内用内存标志立即生效并异步落盘（落盘后跨进程生效），随后调起系统请求；被拒后**不再自动弹窗**——该标记随 `schedule.preferences_pb` 持久化，**不依赖** `rememberSaveable`。后台 Worker 只**检测**授权状态并降级，绝不调起权限请求（后台请求会被系统静默丢弃或抛异常）。设置页手动打开通知开关属**用户主动**动作，由开关回调直接发起一次系统请求，不参与上述自动门。

| 项 | 开关 = 开 | 开关 = 关 |
|---|---|---|
| 常驻通知 | 显示，含「刷新」action | 不显示，并 `cancel` 已有通知 |
| 定时刷新（alarm / worker） | 继续 | **继续**（不受影响） |
| 小组件 | 正常刷新 | 正常刷新 |
| App 内提示 | 无 | 顶部横幅「通知已关闭」+ 一键跳系统设置 |
| 重导入入口 | 用通知 | 降级为首页横幅 |

开关「开」但权限被拒 → 按「关」的降级路径表现，并标注原因是「权限被拒」。通知权限状态不影响 `ScheduleState` 与 `AlarmScheduler`（N2）。

### 7.7 权限与 manifest 清单

| 权限 / 配置 | 用途 | 声明方式 | 说明 |
|---|---|---|---|
| `INTERNET` | 查询接口 | manifest | 必需 |
| `ACCESS_NETWORK_STATE` | 离线判定（§7.4） | manifest | 必需 |
| `RECEIVE_BOOT_COMPLETED` | 开机重排 alarm | manifest | 必需；OriginOS 需开「自启动」 |
| `POST_NOTIFICATIONS` | 常驻通知 | manifest + 运行时（33+，仅前台 Activity 申请） | 被拒降级（§7.6） |
| `SCHEDULE_EXACT_ALARM` | 精确刷新（默认关） | manifest 静态声明 | 默认不申请；见下文 |
| `USE_EXACT_ALARM` | — | **不声明** | 本项目非闹钟/日历类应用，15/30/60 分钟级刷新没有精确到分钟的必要 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导加白名单 | manifest，仅跳系统页 | **不静默申请** |
| `android:allowBackup` | 备份 | manifest：`false` | Keystore 密文恢复到新设备会 `AEADBadTagException` |
| `android:dataExtractionRules` | 备份/迁移排除凭据 | `@xml/data_extraction_rules` | `cloud-backup` 与 `device-transfer` 均排除 `datastore/auth.preferences_pb`（§16.3） |
| `appwidget-provider` | 小组件 | `updatePeriodMillis="0"` | 系统不重复调度，由 Worker 主动 `updateAll()` |
| `targetSdk` / `compileSdk` | 构建 | 均为 `37`；`minSdk 36` | Android 17 强制 edge-to-edge，用 `enableEdgeToEdge()` + insets；Android 16 仅尽力安装、不设兼容验收；Android 15 及更低版本不支持（`minSdk 36` 直接装不上） |

**精确闹钟闭环**（默认关，开启才走精确通道）：

1. 静态 manifest 声明 `SCHEDULE_EXACT_ALARM`，但不主动请求授权，设置页默认「精确刷新 = 关闭」。
2. 用户在前台打开开关 → Activity 跳系统授权页（`ACTION_REQUEST_SCHEDULE_EXACT_ALARM`）。
3. 每次 `setExactAndAllowWhileIdle` 之前先 `alarmManager.canScheduleExactAlarms()`；返回 false 或调用抛 `SecurityException` → 回落 `setAndAllowWhileIdle`（主通道），并在设置页标注「精确刷新不可用，已回落」。
4. 监听 `AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`（授权变化广播），收到后调用 `AlarmScheduler` 重排下一次，避免授权被撤销后留下已失效的精确 alarm。
5. 撤销授权后不降级功能、不崩溃：alarm 链必须继续（S13、N9）。

### 7.8 调度状态持久化（`ScheduleState`）
闸门的全部输入/输出都落在 `datastore/schedule.preferences_pb`，与展示数据分离：

| 字段 | 类型 | 语义 |
|---|---|---|
| `lastAttemptAt` | `Instant?` | 最近一次**真正出网**的尝试时刻；30 秒防抖锚点。只在权威闸门 `Verdict.Run` 后原子写入，写入与 POST 之间不再过闸；首装 null |
| `lastSuccessAt` | `Instant?` | 最近一次成功时刻；负责「正常最小间隔」（`+ baseInterval` → `TOO_SOON`）与数据陈旧度；首装 null |
| `failStreak` | `Int` | 连续在线失败次数，成功清零；首装 0 |
| `baseInterval` | `Duration` | 用户选定间隔（§7.1），退避基准 |
| `quietHoursEnabled` | `Boolean` | 夜间静默开关（§7.1），默认 `true`；闸门读它决定是否执行静默期判定 |
| `notificationsEnabled` | `Boolean` | 常驻通知开关（§7.6），默认 `true`；只被通知层读取，不参与闸门判定 |
| `exactAlarmEnabled` | `Boolean` | 精确刷新开关（§7.7），默认 `false`；只被 `AlarmScheduler` 读取 |
| `nextEligibleAt` | `Instant?` | 失败退避后的最早可执行时刻，**只**由在线失败写入、成功清空；不承担最小间隔 |
| `needsReimport` | `Boolean` | X201 / 无 token / 解密失败时为 true，重新导入成功清零 |
| `reimportPrompted` | `Boolean` | 重导入入口是否已展示；**去重真源**，仅 false→true 时提示一次 |
| `notificationPermissionAsked` | `Boolean` | 「通知权限是否已由前台申请过」，默认 `false`；只被 UI 读取，**不参与闸门判定**；置位后跨进程生效，被拒不再自动弹窗（§7.6） |
| `nextAlarmAt` | `Instant?` | 最近一次交给系统的 alarm 时刻，供 `dumpsys alarm` 对照 |
| `acknowledgedImportId` | `String?` | 已确认处理过的最新 `AuthCredential.importId`；用于启动恢复，替代任何时间戳比较 |

- `FlowSummary.fetchedAt` 是 UI 展示镜像（「上次更新 xx 分钟前」），**不参与任何闸门判定**；闸门读 `lastAttemptAt`，正常最小间隔与陈旧度读 `lastSuccessAt`，两者都不从 `FlowSummary` 反推。
- 首装的 `null` 明确表示「从未尝试 / 从未成功」，代码里禁止对 `Instant?` 直接做时间运算（无 `?: Instant.now()` 之类的隐性兜底），只用 `null` 分支跳过对应判断；`null` 只让 `TOO_SOON` 不成立，其它闸门照常生效。
- 所有读写都经同一 `ScheduleStateStore`（DataStore 事务），避免 alarm 与 Worker 各写一半；`ScheduleState` 是 app-private 明文（不含 token 与原始 JSON，§12.2）。
- **成功写入顺序固定**：先写 `ScheduleState.lastSuccessAt`（调度真源），再写 `FlowSummary.fetchedAt`（UI 镜像）。允许 UI 短暂滞后，禁止反向（先写 `fetchedAt` 会让 UI 比调度真源更新）。
- 三个设置字段是 §7.1 设置项的本地镜像：`quietHoursEnabled` 参与闸门判定，`notificationsEnabled` / `exactAlarmEnabled` 只被通知层与 `AlarmScheduler` 读取；`notificationPermissionAsked` 不是设置项，而是一次性标记（只被 UI 读取）。以上字段均不含敏感数据，随 `schedule.preferences_pb` 明文存放，不新增第 5 个 DataStore 文件。

**`nextAlarmAt` 写入顺序（F6 定案）**：`AlarmScheduler.schedule()` 先 `set*` 交给系统、成功后再 `ScheduleState.update { nextAlarmAt = candidate }`。取舍理由：`dumpsys alarm` 是唯一可复核的外部真源，状态文件只是镜像；先落盘后 `set*` 会在「落盘成功、`set*` 抛异常」时留下**指向一个不存在的 alarm** 的镜像，而先 `set*` 后落盘最坏也只是镜像比系统少一次推进，下一次调用即自愈（同一 `PendingIntent` 覆盖，不产生重复条目）。因此：

- 真机对账以 `dumpsys alarm` 的 `origWhen` 为准，`nextAlarmAt` 与它**相等**才判一致；两者不等时先看是否处于两次写之间的窗口（进程被杀/正在重排），再复跑一次探针，不以单次不一致判缺陷。
- 重排被 `scheduleQuietly` 包住（F2）：失败只记日志，不改 `nextAlarmAt`，避免镜像指向未排上的时刻。

### 7.9 回连补刷与进程生命周期
`ConnectivityManager.NetworkCallback` 在 App 进程存活期间（前台 Activity 或前台触发的 WorkManager 进程内）提供**立即**回连补刷。

进程死亡后回调随进程消失：**明确不承诺即时补刷**，等下一次 alarm / periodic 到点再出网。UI 只按 `fetchedAt` 展示陈旧度，不写「网络恢复即更新」。开机后由 `BOOT_COMPLETED` 重建 alarm（OriginOS 需开自启动），App 冷启动只补刷一次、不无限顺延既有 alarm。

## 8. 数据模型
```kotlin
data class RequestConsts(
    val source: String, val sourcePassword: String, val shopId: String
)

data class AuthCredential(
    val phone: String, val token: String,
    val provinceCode: String, val cityCode: String,
    val clientType: String,                  // 导入时解析为最终有效值
    val userAgent: String,                   // 同上
    val consts: RequestConsts,               // 导入时解析为最终有效值
    val at: Instant,                         // payload 的 at（带 offset 解析）
    val importedAt: Instant,                 // 仅 UI 展示「已使用 x 天」
    val importId: String                     // App 生成的新 UUID，每次有效导入一个新值；非 payload 字段
)

data class FlowSummary(
    val phone: String,
    val balanceYuan: String?,                // API 原样字符串；缺失为 null，不写 "0"
    val voiceUsedMin: Int?, val voiceTotalMin: Int?, val voiceBalanceMin: Int?,
    val commonUsedKb: Long?, val commonBalanceKb: Long?, val commonOverKb: Long?,
    val totalAmountUsedKb: Long?, val totalAmountBalanceKb: Long?, val totalAmountOverKb: Long?,
    val specialUsedKb: Long?, val specialBalanceKb: Long?,
    val smsLeft: Int?,                       // null = 运营商未提供（V2）
    val arrearYuan: String? = null,          // v1.4：欠费，arrear 非空优先，回落 balance；旧数据无此键 → null
    val voiceGeneralBalanceMin: Int? = null, // v1.4：通用语音剩余（voiceBars「通用」条），无则回落 voiceBalanceMin
    val voiceGeneralUsedMin: Int? = null,    // v1.4：通用语音已用
    val voiceDedicatedBalanceMin: Int? = null, // v1.4：专用语音剩余（明细单列）
    val items: List<FlowItem>,
    val fetchedAt: Instant                   // UI 展示镜像；调度真源是 ScheduleState.lastSuccessAt
) {
    // 只在操作数齐全时派生；任一为 null 则为 null，不落盘
    val commonTotalKb: Long?
        get() = if (commonUsedKb != null && commonBalanceKb != null) commonUsedKb + commonBalanceKb else null
    val totalAmountTotalKb: Long?
        get() = if (totalAmountUsedKb != null && totalAmountBalanceKb != null) totalAmountUsedKb + totalAmountBalanceKb else null
}

data class FlowItem(
    val title: String, val leftTitle: String, val leftTitleHh: String?,
    val rightTitle: String, val rightTitleHh: String?, val rightTitleEnd: String?,
    val usedKb: Long?, val balanceKb: Long?, val totalKb: Long?   // 解析不出为 null，保留原文展示
)

data class DailySnapshot(
    val date: LocalDate,          // 采样日期，Asia/Shanghai
    val at: Instant,              // 采样时刻（当天首次成功）；仅排障与取证，不参与 UI
    val commonUsedKb: Long,
    val commonBalanceKb: Long,
    val totalAmountUsedKb: Long
)
```

`commonTotalKb` / `totalAmountTotalKb` 是**计算属性**（不是构造参数），kotlinx.serialization 不序列化它们，因此不落盘；需要「总量」的地方一律现算，输入不齐时为 `null`（N10）。`ScheduleState`（§7.8）与 `FlowSummary` 分属两个 DataStore 文件，互不覆盖。

启动恢复规则（防止跨文件非原子导致永久阻断，**不做任何时间戳比较**）：启动时若能解密出有效 `credential.importId`，且 `credential.importId != ScheduleState.acknowledgedImportId`，则执行「有效导入后复位」（`needsReimport=false`、`reimportPrompted=false`、`failStreak=0`、`nextEligibleAt=null`）并把 `acknowledgedImportId` 置为该 importId。同一 importId 后续发生 X201 时已确认过，重启不会误清阻断状态。无效 payload 在任何写入前就拒绝，不产生 importId、不写任何文件（N8）。

启动恢复的落点：`TelecomFlowApp.onCreate()` 以 IO 协程调用 `ScheduleStateStore.recoverIfNeeded()`（失败只记日志，不 `runBlocking`、不阻塞主线程）；**权威兜底**：`ScheduleStateStore.load()` 内部先执行同一个幂等 `recoverIfNeeded()`（进程内 `Mutex` + 原子标志），后台 alarm / Worker 不启动任何 Activity 也会完成恢复（N12）。`AuthStore.read()` 捕获 `AEADBadTagException` / `KeyStoreException` → 删除 auth 文件、`needsReimport = true`、`reimportPrompted = false`、`failStreak = 0`、`nextEligibleAt = null` 并返回 null；该路径在 Worker 内同样生效（N7 的后台分支）。

进程内 `recovered` 标志必须在**有效导入成功后失效**：`ScheduleStateStore.onCredentialImported(importId)` 先失效标志 → 落盘 `resetAfterImport(importId)`（`needsReimport=false`、`reimportPrompted=false`、`failStreak=0`、`nextEligibleAt=null`、`acknowledgedImportId=importId`）→ 再置真。否则同进程内后续 `load()` 的短路会返回导入前的缓存状态，`needsReimport` 卡死到进程重启。`onCredentialImported(importId)` 的职责：**接收导入成功后的新 `importId`，失效进程内恢复标志、执行「有效导入后复位」并落盘 `acknowledgedImportId`，最后把标志置真**——导入路径与启动恢复路径共用这一个复位入口。

存储布局：

| 位置 | 内容 | 说明 |
|---|---|---|
| `datastore/flow.preferences_pb` | `FlowSummary` 主对象 | **不含原始 JSON**；app-private 明文（`phone` 为自用展示数据）；组件刷新会反序列化，体积必须小 |
| `datastore/schedule.preferences_pb` | `ScheduleState`（§7.8） | 闸门唯一状态源；app-private 明文，不含 token/原始 JSON |
| `datastore/auth.preferences_pb` | Keystore AES-GCM 加密的 `AuthCredential` | `allowBackup=false` + `dataExtractionRules` 排除 |
| `datastore/daily.preferences_pb` | 最近 31 条 `DailySnapshot`；本机已用 `local_usage_v1`；本机逐日 `local_usage_daily_v1`（§8.1） | 环形缓冲，超限丢最旧；本机逐日键只保留「上月 + 本月」≤62 条；app-private 明文 |
| `cacheDir/last_raw.json` | 最近一次原始响应 | 唯一开关是 `RAW_CACHE_ENABLED`：**debug=true**（写）；**releaseLike=false、release=false**（都不写）——`releaseLike` 虽 `debuggable=true` 也不写。app-private 明文，不参与渲染（N6） |

**已知限制（类型化键的类型错配）**：`Preferences.Key<T>` 只按 name 判等，读取时假设盘上值的类型与声明一致；同名字段被写成其它类型（外部篡改、旧版本迁移、未来把字段改成 `bytes`）会让调用点 `checkcast` 抛 `ClassCastException`，而不是走「值缺失」路径。当前只有 `AuthStore.read()` 兜底：读取密文键时捕获 `ClassCastException` → 清键 + 走 `handleCorruption()`（`needsReimport = true`）→ 返回 `null`。`ScheduleStateStore` / `FlowStore` / `SnapshotStore` 的同类错配**未兜底**，属已知限制——仅外部篡改或字段类型迁移可触发，DataStore 自身的 protobuf 损坏仍走既有异常路径。

数据流（三段，各自只依赖上一段产物）：

1. **payload → `AuthCredential`**：解析 + 校验 + 可选字段解析为最终有效值并生成新 `importId`（§5.5）→ 三步写序（唯一收口点 `AppGraph.importCredential()`，整体在 `NonCancellable` 中，页面退出 / 切换 Tab 不中断）：原子写 `auth.preferences_pb` → 复位 `ScheduleState.needsReimport` / `reimportPrompted` / `failStreak` / `nextEligibleAt` 并写 `acknowledgedImportId = importId` → 重排 alarm。**跨 DataStore 非原子**（不引入跨库事务），中途崩溃由启动恢复兜底（见下）。
2. **触发 → Gate → Worker → `ScheduleState` → AlarmScheduler**：enqueue 时初判；Worker 执行时读最新 `AuthCredential`（token 可用性）与 `ScheduleState`，以自身 input trigger 做权威闸门；`Run` 才原子写 `lastAttemptAt` 后直接 POST，`Skip` 不写。请求结束后写 `failStreak` / `lastSuccessAt` / `nextEligibleAt`，再由 `AlarmScheduler` 写 `nextAlarmAt`。
3. **响应 → nullable model → UI / 快照**：未知字段落 null；UI 与公式只在输入齐全时计算；`DailySnapshot` 缺必需数据不写。成功时写入顺序固定为「先 `ScheduleState.lastSuccessAt`，后 `FlowSummary.fetchedAt`」（§7.8）。

`FlowItem` 四分支与单位换算（M0 定稿，解析层唯一口径）：

| 分支 | 识别特征 | `usedKb` | `balanceKb` | `totalKb` |
|---|---|---|---|---|
| ① 已用 + 剩余 | `leftTitleHh` 有已用量、`rightTitleHh` 有剩余量 | 解析值 | 解析值 | used + balance |
| ② 已超出 | 文案明确「超出」，无剩余量 | 解析值 | `0L`（**文档规则推导零**，不是接口原值；仅本分支允许） | used |
| ③ 达量降速 / 不限量 | 只有已用量 + 状态文案 | 解析值 | `null`（未知，不是 0） | `null` |
| ④ 无数值 | 只有标题文案 | `null` | `null` | `null` |

- 单位换算：后缀 `KB` / `MB` / `GB`（大小写不敏感）按 1 MB = 1024 KB、1 GB = 1024 MB 换算为 KB；无后缀按 KB 处理。换算结果与接口 KB 字段冲突时**以接口 KB 字段为准**，文案值只用于接口没给的条目。
- 无法归入 ①–④ 的条目：保留原始文案展示，或整条跳过；两种情况都**不填数值、不写 0**。
- **`FlowParser.toItem()` 冻结口径（明确不改）**：只有 `rightTitleHh`、没有 `leftTitleHh` 的条目仍归入「不填数值、只保留文案」，**不新增**「只有剩余」分支——单侧文案无法确定 used/total，硬填必然编造数值。
- 「0」的三种来源必须可区分：①接口原值给 0（已知零）；②分支 ② 的规则推导零（文档允许的唯一推导）；③字段缺失 = `null`（未知，不是 0）。三者都不得互相代用（N10）。

快照写入规则：

1. 当天**首次**刷新成功时写入；同一 `LocalDate` 只留一条，当日后续成功**不覆盖**。采样窗口因此固定在『每天首次成功时刻』，日差按采样间隔归一化后近似 24 h。
2. **缺必需数据不写**：`commonUsedKb` / `commonBalanceKb` / `totalAmountUsedKb` 任一为 `null` 时不写当天快照；不用 0 代替，也不影响其它日期正常的快照写入。
3. 缓冲上限 31 条，按 `date` 升序，超限丢最旧。
4. 与上一条**不在同一自然月** → 视为跨月：清空缓冲。
5. 套餐变化（`commonBalanceKb` 上升超过 1 MB 噪声门限且 `commonUsedKb` 未下降，或派生总量变化 > 5%）→ 清空缓冲；当天不出趋势提示——样本不足的自然结果，不需要额外标志位（该字段在模型中不存在）。变化率计算带 `previousTotal <= 0` 守卫（`DailySnapshot` 三个数值字段非空，只有 0 需要防除零），不除零。噪声门限写死：`curr.commonBalanceKb > prev.commonBalanceKb + 1024`（1 MB）。
6. 计费周期口径：**中国电信自然月（1 日 00:00 – 月末 23:59:59）**，不用账单日；跨月清零的是本月用量推导（缓冲、日均、预测），token 与历史不清。
7. **不重复写入**：`SnapshotStore.record()` 在 `SnapshotUpdate.Unchanged` 时不改键值（跳过序列化与赋值）；是否真正落盘由 DataStore 内部相等判定决定，代码**不承诺**「零磁盘写」。负向证据落在「键值 / 快照列表内容不变」，文件字节与 mtime 只作辅助对照、不作契约承诺。

序列化格式（自定义 `KSerializer`，不新增依赖）：`Instant` ↔ ISO-8601 UTC 字符串；`LocalDate` ↔ `yyyy-MM-dd`；`Duration` ↔ 毫秒 `Long`。全部时间类型用 `java.time`（`minSdk 36` 原生支持），**不引入 `kotlinx-datetime`**。

### 8.1 本机已用（`LocalUsage`，本地数据源）

读 Android 本机 `NetworkStatsManager`（`querySummaryForDevice(TYPE_MOBILE, subscriberId = null, …)`）得到的
**双卡合并**移动数据用量，只用于与电信账单**并列展示**，**永不替代账单**、不参与日均 / 预测 / 等级 / 偏差
（`PlanCalculator` 与 `SnapshotRules` 口径零改动）。纯本地读取：无 socket、无 shell、无 root。

```kotlin
enum class LocalUsageStatus { OK, NO_USAGE_ACCESS, EMPTY_WINDOW, UNSUPPORTED, ERROR }

@Serializable
data class LocalUsageSnapshot(
    val sampledAt: Instant, val windowStart: Instant, val windowEnd: Instant,
    val usedKb: Long?,          // rx+tx 合并；null = 读不到/不可信
    val coveredFrom: Instant?,  // 最早可用桶起点（覆盖度用）；null = 无桶
    val coverageHours: Long,
    val status: LocalUsageStatus,
    val schemaVersion: Int = 1,
)
```

- **窗口**：`windowStart = Asia/Shanghai 当月 1 日 00:00`、`windowEnd = now`；与电信账单同起点，因此**不需要**
  「账单周期起始日」设置。设备时区不参与推导（固定 `CN_ZONE`），无夏令时分支。
- **覆盖度**：平台不承诺统计保留窗口（实测 ≈ since-boot），取 `coverageStart = max(windowStart, coveredFrom, bootAt)`；
  `lostHours = coverageStart − windowStart`，≤ 2 小时视作整月可读（桶边界误差），否则为部分覆盖且必须显式声明（N17）。
- **权限**：`PACKAGE_USAGE_STATS` 是 system-level appop，只能由用户在系统「使用情况访问」页授予；未授予时**不调 nsm**
  （`NO_USAGE_ACCESS`），也不做 appops 反射自授。Manifest 只声明意图（`tools:ignore="ProtectedPermissions"`）。
- **`null ≠ 0`**：`usedKb == null` ⇔ 读不到 / 不可信；`0` 仅当 `status ∈ {OK, EMPTY_WINDOW}` **且**窗口被开机完整覆盖时出现。
- **写规则**（`LocalUsageRules.decide`）：`OK` / `EMPTY_WINDOW` 且 `usedKb != null` → 覆盖写；其余（未授权 / 不支持 / 失败 /
  `usedKb == null`）→ **零写**（保留旧值、不写 0、不删 key）。跨月旧值不删除，由展示资格判定挡住。
- **展示资格**（`displayable`）：`Current` / `OtherMonth`（`windowStart != monthStart(now)`）/ `Stale`
  （`sampledAt` 距今超过 24 小时）/ `NoData`（无存值）；只有 `Current` 允许出主数值。
- **对账**（`LocalUsageReconcile`）：账单已用 = `commonUsedKb`，缺失时 `commonTotalKb − commonBalanceKb`，两者不可得 → `null`；
  差值 `delta = local − bill`，`|delta| ≤ equalKb` 判「基本一致」，否则「有差异」（符号与百分比保留，仅用于文案）；
  一致时首页卡片整卡不渲染。`equalKb` 是设置项（`ScheduleState.reconcileEqualKb`，30 / 50 / 100MB 三档，
  默认 `RECONCILE_EQUAL_KB = 50 × 1024`），不随账单量级缩放；任一为 `null` → 不判定、不出差值行（禁止拿 0 参与对账）。
- **写序**：成功路径固定为「`lastSuccessAt` → `FlowSummary` → 日快照 → **本机用量** → 通知 → 小组件」；
  `Skip` / `X201` / `HttpError` / `ParseError` 分支不采样、不写。采样失败**不改变** `RunReport`（网络成功与本机读不到是两件事）。
- **存储**：键 `local_usage_v1` 落在既有 `datastore/daily.preferences_pb`（**不新增第 5 个 preferences_pb**），
  与 `snapshots` 键互不影响；值损坏按 `null` 处理，不清其它键。逐日用量另落同文件的
  `local_usage_daily_v1`（JSON `{"yyyy-MM-dd": kb}`，只保留「上月 + 本月」≤62 条，损坏按空 map），
  **不写 `snapshotStore`**（合成快照会踩 first-of-day / 跨月 Reset / 换套餐 Reset，并污染小组件「今日已用」）。
  补量段另落同文件的 `local_today_gap_v1`（单值 JSON：`date` / `gapStart` / `gapEnd` / `usedKb` / `status` / `sampledAt` / `schemaVersion`），
  记「当天 00:00 → 当天首条快照 `at`」的本机移动流量；只落**完整可读**的值（`usedKb == null` 或窗口跨开机点 → 零写、不落偏低的数），
  `(date, gapEnd)` 已存在时**零写**（同日不重采）。跨日旧值不删除，由 `TodayLocalGapRules.matchesDay` 判死。
- **逐日口径（折线图，v2.2）**：本机逐日值用**逐日单独** `querySummaryForDevice(当日 00:00, 次日 00:00)` 取，
  不解析 `queryDetails` 的桶求和（同 dump 并存 3600s/7200s 两种桶，逐条相加会重复计数）；
  只有 `dayStart >= bootAt`（日窗口完全在开机之后）才产出值，更早或跨开机点 → `null`（不写 0）。
  图上一天最多一个点，来源优先级：**账单差分 > 本机逐日 > 不产点**；来源交界与断档日不连线。

## 9. UI
**显示口径（v1.6）**：数值与单位之间留一个空格；流量 ≥1GB 用两位小数去尾零（`77.31 GB` / `7.23 GB` / `0 GB`），<1GB 用整数 MB（`512 MB`）；语音整数分钟（`6002 分钟`）；金额去尾零（`5175.1 元`）；短信整数条（`100 条`）；`null` 一律 `—`。**唯一例外**：短信剩余 `null` 显示「运营商未提供」（`ui/Format.kt`），不套 `—`。唯一实现是 `ui/Format.kt`，首页、通知与小组件共用。

**百分比口径**：同样只有 `ui/Format.kt` 一处实现——`pctText()` 输出一位小数去尾零（如 `8.8%` / `9%`，用量占比用）、`signedPctText()` 输出带符号一位小数（如 `+3.2%` / `-1.0%`，偏差用）。唯一消费点是首页「今日已用」行右端的占比；`PlanCalculator` 只返回数值与状态，**不得**出现 `String.format` / `"%.1f%%"` 之类格式化字面量。

**首页**（信息三层：读数 → 轨道 / 趋势 → 折叠区）

- 首屏读数：`剩余通用流量`（60 级字号，取 `commonBalanceKb`，`null` → `—`）+ 状态标签（`PlanCalculator.statusLabel` + `statusColorArgb`，颜色只是辅助）+ 更新时间（`agoText`）；紧跟 `今日已用`（40 级，琥珀色）与同行右端的已用占比 `pctText()`（30 级）。底部一行元信息：套餐总量 + `PlanCalculator.allowanceLine()`。**接口没有 today 字段**，今日读数口径唯一实现是 `TodayUsageRules.compose()`（`local/TodayUsage.kt`，纯函数），**纯本机口径**、四级降级（顺序固定）：① **本机 `[今天00:00, now)`**（有权限 + 窗口被开机完整覆盖 + 读数可得）→ 来源 `LOCAL_WINDOW`；② 本机现查不可用但当天补量段已落盘 → `本机[今天00:00, 首条快照.at) + (当月累计 − 首条快照的月累计)`，来源 `GAP_PLUS_BILL`；③ 无补量段 → 只用 `当月累计 − 首条快照的月累计`，来源 `BILL_DELTA`；④ 全不可得 → `—`。本机读数由首页按需实时读（纯内存缓存 ≤1 次/分钟、超时 5 s、零落盘、零出网，不经过闸门与写序），**页面不在前台时不探**（`RESUMED` 才读）。界面按来源标注口径（`LOCAL_WINDOW` → 「本机读数（今天 00:00 起）· 含免流/定向与双卡合并，可能与电信计费有差异」；`GAP_PLUS_BILL` → 「本机暂不可读 · 按今日首条快照前的本机量 + 账单增量估算」；`BILL_DELTA` → 「本机不可用 · 仅用账单增量（自今日首次刷新起）」）。任一段不可得 → 不写 0；降级①的组合值 > 当月累计时钳到当月累计（`CLAMPED_TO_MONTH`），**主路径（纯本机）不钳制**（理由见 §11.1 已知限制 L7）。
- **不画进度条**（用户 v1.7 明确要求）：首屏没有横向轨道 / 环形进度，`timeProgress` / `exhaustProgress` 作为计算层 API 保留但当前无 UI 消费点。
- 每日用量折线图：Y 轴（宽度按最宽标签自适应、上限 40dp；1.5dp 竖轴 + `0 / max/2 / max` 三档**纯数字**刻度 `7 / 3.2 / 0`（无单位）+ 3 条淡网格线）+ 绘图区当月 1 日至今、一天一格、可视 7 格横向可滑动（**无「近 7 日 / 本月」切换**）；日期标签在基线下方；点位 = `LocalDailyUsage.merge(账单差分, 本机逐日)`：同一天两者都有取账单差分，账单缺该日取本机逐日（`local_usage_daily_v1`），都缺不产点（不补 0）；本机逐日只覆盖开机之后（`dayStart >= bootAt`），连续日统一主色连线，仅断档日不连线（本机读数以空心点与说明文字区分）。账单差分来自 `SnapshotRules.dailyUsageKb(snapshots, days)`（日期不连续或差值 ≤ 0 不产出）。纯 Canvas 自绘，不新增依赖。快照不足显示引导文案 + `PlanCalculator.trendText(trend.level)`。
- 告警行（原型 `.alert`）：一行文案取 `PlanCalculator.alertText(forecast, daysInMonth, now)`，珊瑚左边条 + 7% 淡底 + 右圆角；有预计用尽日时条为珊瑚色，否则中性。不单独占一张卡。
- **无卡片容器**（原型定稿）：读数 / 趋势 / 告警 / 折叠区全部为平面区块，区块间细线分隔；手动刷新与主题切换在顶部栏（账期文字 + 图标按钮），首页不放操作大按钮。
- 折叠区（默认全收起，欠费不露，原型 `.fold` / `.kv`）：顶部细线 + 标题行 + chevron；展开为**两列 kv 网格**（上标签弱化小字、下数值等宽加粗）：**当前欠费**（`arrearYuan`，警示色）、**剩余 / 已用通用语音**（`voiceGeneral*`）、**账户余额**（`balanceYuan`）、**短信剩余**（无节点 → 「运营商未提供」，txt 样式）、**套餐总量**（`totalAmountTotalKb`）、**专用流量**（`Format.specialFlowText`，两者齐全才给「已用 / 剩余」否则 `—`）、**专用语音剩余**、**号码**（全宽，`Format.maskPhone` 脱敏：前 3 后 4，中间 ` ···· `）。数值未知一律 `—`，全部走 `ui/Format.kt`。
- 流量包明细文案：逐条展示 `leftTitle` / `leftTitleHh`、`rightTitle` / `rightTitleHh`、`rightTitleEnd` 三组原样文案（唯一实现 `Format.detailLine()`）：`title` 为空显示 `—`，`rightTitleEnd` 缺失时不追加、不留尾随空格，不出现字面量 `null`，不做二次换算。
- 顶部栏：左「N 月账期 · 通用流量」，右主题切换 + 刷新图标按钮（手动刷新入口唯一在顶栏）；刷新反馈文案显示在告警行下；顶部横幅（条件出现）：通知关闭 / 通知权限被拒 / token 失效需重导入 / 数据过期。

**首页「本机已用」卡片**：位于首屏读数之后、趋势卡之前，标题恒为「本机已用（双卡合并）」（双卡不可拆，禁止「主卡 / 副卡」措辞）。
版式：主数值 `usedKb.flowText()`（`ui/Format.kt` 唯一口径）+ 采样时刻 `agoText(now)` + 覆盖 `coverageText(coverageHours)`；
覆盖不足时追加「本月已过 `elapsedText(...)`，更早数据本机已不可读（近 `coverageText(...)`）」。差值行仅在
本机值与本机账单已用都可得时出现：一致（阈值在设置页选 30/50/100MB，默认 50MB）→ 「与账单基本一致」；有差异 → 「差异 `signedFlowText(delta)`（`signedPctText(pct)`）」
+ 可展开一句：热点已计入本机读数（与系统流量页一致，不属于差异原因）+ 四条原因（免流/定向、结算延迟 ±≤2h 桶边界、双卡合并 vs 单卡账单、重启后保留窗口），不下「谁对谁错」的结论。
未授予「使用情况访问」且没有可展示旧值 → 整块不出数值，只给 Banner「本机流量统计需要『使用情况访问权限』」+「去开启」
（`SettingsIntents.usageAccessSettings()`）；授权被撤销但旧值仍在 → 展示旧值 + 「读数中断」。跨月 / 空窗口 / 不支持 / 失败 →
一档状态文案，不出 0。
**设置页「数据源」区**：授权状态 + 「去开启」、最近采样、窗口起点、覆盖时长、读取状态（`OK` / 未授权 / 窗口无数据 / 不支持 / 失败）
与本机已用；这是唯一能判断「本机为什么是 —」的地方，诊断信息不挤在首页。

**主题**：深浅双主题，跟随系统 `isSystemInDarkTheme()`，不引入持久化开关（不动 `ScheduleState` 契约）。语义色两套对应：玉色 = 剩余 / 安全、琥珀 = 今日用量、珊瑚 = 告警 / 预计用尽；具体 hex 在 `ui/Theme.kt#AppColors`，状态色仍由 `PlanCalculator.statusColorArgb` 给出。

**实现口径（M4 已落地，勿重新发明）**：数据过期横幅 = `summary.fetchedAt` 非空且 `now > fetchedAt + 2×baseInterval`；「距月底 x 天」= `floor(remainDays)`（`remainDays` 见 §11.1）。

**小组件交互与外观（v2.0；不设独立详情页：首页即全量信息，第三个入口只会带来状态不同步）**

| 热区 | 行为 |
|---|---|
| 信息区（左列 + 今日列） | 打开 App 首页 |
| 右上刷新图标 | `MANUAL` 静默刷新（不打开 App、不闪屏）；可在设置中隐藏 |

外观设置落在 `ScheduleState` 尾部镜像字段（设置页「小组件」区，变更后立即触发 `WidgetUpdater.updateAll()` 重绘，不等下个刷新周期；调度与 alarm 全程不受影响）：

- **卡片透明度** `widgetOpacityPct`：连续滑杆 0–100，默认 85（`Consts.WIDGET_DEFAULT_OPACITY_PCT`）。只作用于卡片底色 `#101418` 的 alpha，文字与图标恒全不透明；无下限钳制，浅色壁纸上的可读性风险由设置行描述提示。
- **显示今日用量** `widgetShowToday`（默认开）：开 → 双列布局，左列「剩余」标签 + 主值 + 更新时间，右列「今日已用」标签 + 值（琥珀 `#F9A825`，与首页语义色同源）。今日值口径 = **纯本机** `local_usage_daily_v1[今天]`（每次成功刷新时由 `sampleDaily` 更新，与首页同一口径，只差新鲜度），缺该值 → `—`，**禁止 0 兜底**；组件不接实时探针（`NetworkStatsManager` 不在 Glance 渲染里查），静默期 / 长时间未刷新时显示的是**上次成功刷新**的本机今日值（footer 的「更新时间」即新鲜度）；关 → 退回单值布局（主值 + 更新时间，无标签）。
- **显示刷新按钮** `widgetShowRefresh`（默认开）：关 → 不渲染图标，信息区即全部可点区域。
- 组件可读字段约束修订：组件**不出网**、不读调度时间戳 / 闸门字段；外观镜像字段（`widget*`）与今日口径输入（`SnapshotStore.read()`）允许只读访问。

**导入页**：唯一入口是**手动粘贴 JSON** 的文本框 + 「导入」按钮；粘贴后即时校验（`v` / 必填 / `at`），失败展示具体字段与原因且不覆盖旧凭据；成功后展示号码确认 + `at` 距今时长；**仅当**当前主剪贴板文本与刚导入的 JSON 全等时调用 `clearPrimaryClip()`（`minSdk 36` 恒可用）；内容不同则不动，避免清掉用户其它内容。

**其他**：常驻通知交互与开关语义统一见 §7.6。设置页（原型 `.set-row` 行式排版）：标题 + 副标题后是「名称/描述在左、控件在右」的行列表，细线分隔——刷新间隔（一体式分段控件 seg）、夜间静默、常驻通知、精确刷新（开关 + 实时可用性描述）、精确闹钟授权 / 电池优化白名单 / 重新导入 token（描边小按钮），「小组件」区（卡片透明度滑杆 0–100 默认 85、显示今日用量开关、显示刷新按钮开关；变更即落盘并立即重绘组件），运行状态默认折叠（下次 alarm / 最近出网 / 最近成功 / 失败计数 / 退避至）。
**未实现项（以代码为准）**：「小组件尺寸」「关于」两项尚未落地；要加需同步本节与 `docs/ui-spec.md`。

## 10. vivo 小组件与负一屏（M5，待办）
### 10.1 已确认
OriginOS 的「原子组件」在系统层兼容标准 Android `AppWidget`：实现 `GlanceAppWidget` 后即出现在「长按桌面 → 组件 → 更多组件」，按 2×1 / 4×1 提供（桌面小组件已在 M3 交付）。

### 10.2 需调研（M5 前完成）
| 编号 | 调研项 | 结论影响 |
|---|---|---|
| Q1 | OriginOS 对 Worker 主动 `updateAll()` 是否有额外频率限制 | 只影响刷新时机，不改 `updatePeriodMillis="0"` 决策 |
| Q2 | 负一屏（Jovi 智慧桌面）是否收录第三方 AppWidget | 若否，需另寻路径 |
| Q3 | 负一屏是否支持自定义卡片（如 URL Scheme 的本地 HTML） | 可能改为本地 HTML 承载 |
| Q4 | vivo 是否开放原子组件 SDK 给第三方 | 若开放可做更贴合系统的卡片 |
| Q5 | 应用被冻结/深度睡眠时组件刷新表现 | 决定是否引导加白名单 |

若负一屏不收录第三方组件，依次退：负一屏网页卡片 → 常驻通知 + 桌面小组件双入口 → Tasker/KWGT 补位（§12.3）。M5 开工前先真机验证（V4），不预设结论。小组件刷新由 `RefreshCoordinator` 成功路径经 `widget/WidgetUpdater.updateAll()` 触发（组件自己不出网），不经过前台服务。

## 11. 日均流量与规划（M4）
### 11.1 口径
```
计费周期：中国电信自然月（1 日 00:00 – 月末 23:59:59），中国时区，无夏令时
D           = 该自然月日历天数
elapsedDays = (dayOfMonth - 1) + secondsOfDay / 86400.0   // 分数化，非整数日期
remainDays  = D - elapsedDays
日均可用     = commonBalanceKb / remainDays                // 仅当 remainDays >= 0.5
```
输入齐全性（与 §8 一致）：`commonBalanceKb` / `commonUsedKb` 任一为 `null` 时**不算日均、不算预测**，UI 显示「—」，不把 null 当 0。

**今日已用（纯本机口径，四级降级）**：唯一实现是 `TodayUsageRules.compose(currentUsedKb, firstSnapshot, gap, live, now)`（纯函数，UI 只消费结果，不相加、不判断），**顺序固定，先命中先返回**：
- **主路径（纯本机）**：`usedKb` = 本机 `[今天 00:00, now)`，来源 `LOCAL_WINDOW`。条件是「本机探针读数可用」= `live != null && live.complete && live.usedKb != null && status ∈ {OK, EMPTY_WINDOW}`。本机读数由首页按需实时读（纯内存、零落盘、零出网、5 s 超时、≤1 次/分钟），**不进入 `Skip` 路径、不新增写点**；页面不在前台（非 `RESUMED`）时不探。
- **降级①（本机现查不可用，但当天补量段已落盘）**：`usedKb = gap.usedKb + (currentUsedKb − first.commonUsedKb)`，来源 `GAP_PLUS_BILL`。`gap` 是 `local_today_gap_v1` 里「本机 [今天00:00, first.at)」的补量段（首条快照写入的同一次 run 内采一次，缺失时由后续成功 run 补齐一次；`gapEnd` 与 `first.at` 毫秒截断后相差 ≤ 60 s 才算匹配，否则视为 `GAP_STALE`，只用账单增量）。
- **降级②（无补量段 / 补量段已失效）**：`usedKb = currentUsedKb − first.commonUsedKb`，来源 `BILL_DELTA`。
- **全不可得**：`—`，来源 `NONE`，**不写 0**。
- **守卫（降级原因，判定顺序固定）**：当前月累计缺失 → `NO_CURRENT`；账单增量 < 0（套餐重置 / 跨月残留）→ `BILL_DELTA_NEGATIVE`；首条快照时刻在未来（时钟漂移）→ `SNAPSHOT_IN_FUTURE`（只用账单增量）；补量段缺 / 端点不匹配 → `GAP_ABSENT` / `GAP_STALE`；本机读数不可用 → `LOCAL_ABSENT`（未探）/ `LOCAL_PARTIAL`（窗口跨开机点）/ `LOCAL_NO_ACCESS`（未授权）/ `LOCAL_UNSUPPORTED` / `LOCAL_UNREADABLE`（超时 / 读失败）；**降级①的组合值 > 当月累计 → 钳到当月累计（`CLAMPED_TO_MONTH`）**；主路径**不钳制**（L7）。
- `guard` / `live.status` 只用于文案与诊断：UI 文案唯一出处 `ui/TodayUsageCaption.kt`，取不到数时**先看 `live.status` 再看 guard**，保证「未授予使用情况访问」不会被 `LOCAL_PARTIAL` 吞掉。

日用量折线点仍由 `SnapshotRules.dailyUsageKb(snapshots, days)` 给出（相邻快照差，正值且日期连续才产出）；账单增量 `d = currentUsedKb − first.commonUsedKb` 由 `TodayUsageRules.withFirstSnapshot` 内联计算，**不存在独立的「今日已用」函数**（原 `SnapshotRules.todayUsedKb()` 已删除，避免与 `compose` 形成两套 delta 实现），`SnapshotRules` 只保留快照读写与 `update` / `planChanged` / `dailyUsageKb` / `trendWarning` 等规则。轨道的今天 / 预计用尽位置由 `PlanCalculator.timeProgress` / `exhaustProgress` 给出。

**已知限制（今日已用口径）**

| # | 限制 | 方向与量级 | 规避 / 说明 |
|---|---|---|---|
| L1 | 本机口径含免流 / 定向流量、个人热点、双卡合并；电信计费只算通用流量且按单卡 | 本机**偏高**（7 天实测本机月比账单月 **+0.2036%**；今天与系统「数据流量」页对照 **+0.44%**） | 与手机系统设置「今天已用」同源（都来自 `NetworkStatsManager`），因此它就是「今天已用」的定义；月累计不变（仍取 `commonUsedKb`） |
| L2 | 账单段只在降级路径（①②）参与；账单按块结算，呈「滞后 + 突跳」 | 实测 09:57→10:02 电信月累计一次跳 +455 MB | 主路径（纯本机）不受影响；降级②仅在无权限 / 读失败时短期出现 |
| L3 | 重启截断：`dayStart < bootAt` 时本机窗口不完整 | 本机段**偏低**（可能整段丢失） | 主路径自动不可用 → 降级①/②；`complete == false` 时不落偏低的数、不出数 |
| L4 | 桌面小组件不接实时探针（Glance 内做 binder 查询不可靠） | 组件值 = 上次成功刷新时的本机今日值；静默期 / 长时间不刷新时可能显示**数小时前**的值 | 与首页**同一口径**（本机）、同一窗口 `[00:00, now)`，差异只来自**取数时差 × 当时速率**：同分钟对读偏差 **≤0.5%**（实测 −0.5% / ≈0%）；实测 5 分钟时差落在高下载段（≈78 MB/min）时对应约 470 MB 差额，静默期时差大但速率通常极低。footer 的「更新时间」即新鲜度；点组件刷新键走 `MANUAL` 即刻更新 |
| L5 | 「首条快照」时刻由系统冻结决定（目标机实测 07:53:40，而非 07:00） | 补量段因此**更长**，不等于错误 | 口径按「首条快照」而非「07:00」定义，避免与调度实现耦合 |
| L6 | 免流 / 定向流量无法从 `NetworkStatsManager` 拆分 | 本机段含这部分流量 | 与既有「本机已用（双卡合并）」卡片同源，口径一致 |
| L7 | 主路径不钳制：本机「今天」**可能大于**账单「当月累计」 | 月初 + 免流/定向/热点不计费时尤其可能（今天本月 1 日实测本机 11.93 GiB vs 账单 11.74 GiB） | 这是纯本机口径的定义，钳制反而会显示错误的偏小数；只有**降级①的组合值**（本机段 + 账单增量）> 当月累计时才钳到当月累计并标 `CLAMPED_TO_MONTH` |

`totalAmount*`（§8 的 `totalAmountUsedKb` / `totalAmountBalanceKb` / `totalAmountOverKb`）只用于总量展示与 `DailySnapshot.totalAmountUsedKb`，**不参与**日均与预测——后两者只用 `common*`。`elapsedDays` 必须是分数：整数口径下月末最后一天 00:00 起时间进度恒 100%、偏差永远 ≤ 0，剩 10 MB 也判「充裕」；月初 1 日又会因 `/1` 剧烈失真。

### 11.2 进度对照
判定顺序固定：先超量、再不可算、最后按偏差分档；该节判据只有下面这一个函数。

```kotlin
fun evaluate(s: FlowSummary, elapsedDays: Double, daysInMonth: Int): PlanStatus {
    val over = s.commonOverKb
    if (over != null && over > 0L) return PlanStatus(PlanLevel.OVER, null, null)   // 1) 超量优先
    val total = s.commonTotalKb
    val used = s.commonUsedKb
    if (total == null || total == 0L || used == null)                          // 2) 不可算
        return PlanStatus(PlanLevel.NOT_APPLICABLE, null, null)
    val usagePct = used.toDouble() / total
    val deviation = usagePct - elapsedDays / daysInMonth                        // 3) 偏差分档
    val level = when {
        deviation <= 0.0  -> PlanLevel.AMPLE
        deviation <= 0.15 -> PlanLevel.SLIGHTLY_FAST
        else              -> PlanLevel.FAST
    }
    return PlanStatus(level, usagePct, deviation)
}
```

`usagePct = commonUsedKb / commonTotalKb`（`commonTotalKb` 为 `null` 或 `0` 时为 `null`），`timePct = elapsedDays / D`，偏差 = `usagePct - timePct`。

月末 `commonBalanceKb == 0` 且 `commonOverKb > 0` 时 `total = used`，`usagePct = 1.0`、`timePct ≈ 0.99`、偏差 ≈ +0.01；若先按偏差分档会被误判为「略快」。同一判据只在 `PlanStatus` 的 companion `evaluate()` 定义一处，UI 只消费结果，不各自算偏差。

0 与 null 的展示口径：原值按接口原样显示（明确 `0` 就显示 `0`，缺失显示「—」）；派生量（进度环 / `usagePct` / 偏差 / 日均可用 / 预测数值）在 `commonTotalKb` 为 `null` 或 `0` 时一律显示「—」。百分比文本不在这里拼：`usagePct` 与偏差只以 `Double` 返回，渲染统一经 `ui/Format.pctText()` / `signedPctText()`（§9）。

| 判定条件 | 等级 | 颜色 |
|---|---|---|
| ① `commonOverKb != null && commonOverKb > 0` | 已超量 | 红 |
| ② `usagePct == null`（`commonTotalKb` 为 `null` 或 `0`） | 不适用 | 灰，显示「—」，不显示偏差与日均（N5 / N10） |
| ③ 偏差 ≤ 0 | 充裕 | 绿 |
| ④ 0 < 偏差 ≤ 0.15 | 略快 | 黄 |
| ⑤ > 0.15 | 偏快 | 橙 |

### 11.3 月底预测（v2.3 完整日口径）
```
ratePerDay  = rollingDailyKb(每日用量, today)   // 近 7 个「完整日」（严格早于 today、当月、有数据）的日均
afterToday  = daysInMonth - today.dayOfMonth    // 只算今天之后的整天；今天的已用已在 used 里
预计月底用量 = commonUsedKb + ratePerDay * afterToday
预计剩余     = commonBalanceKb - ratePerDay * afterToday
```
**为什么不用小数日**：`elapsedDays` 含今天已过的小时，会把睡眠/未使用时段算进分母，速度被摊薄、预测偏乐观
（用户实测：早上 8 点前没用流量时按小数天算会失真）。`elapsedDays()` 保留给时间进度竖线，**不再作为预测分母**。
日值来源 = `LocalDailyUsage.merge(账单差分, 本机逐日)`；缺口日跳过、不插值，可用完整日 <
`FORECAST_MIN_FULL_DAYS = 2` → `TooEarly`。

守卫与抑制（判定顺序固定，先命中先返回）：`NoTotal` → `Metered` → `Exhausted` → `MonthAlmostOver` → `TooEarly` → `Value`。

| # | `ForecastState` | 条件 | 文案 |
|---|---|---|---|
| 1 | `NoTotal` | `commonUsedKb` / `commonBalanceKb` 任一为 `null`，或 `commonTotalKb` 为 `null`（字段缺失、数据不完整） | 「数据不完整，暂不预测」 |
| 2 | `Metered` | `commonTotalKb == 0`（接口**明确给** 0，原值仍显示 `0`） | 「按量计费/不限量，无预测」 |
| 3 | `Exhausted` | `commonOverKb > 0` 或 `commonBalanceKb <= 0`（正常路径即 `== 0`；负数作兜底） | 「本月通用流量已用尽」 |
| 4 | `MonthAlmostOver` | `today.dayOfMonth >= daysInMonth`（只剩今天，无完整未来日可乘） | 「本月剩余不足半天」 |
| 5 | `TooEarly` | 近 7 个完整日里**可用 < 2 天**（`rollingDailyKb == null`） | 「本月初，暂不预测」 |
| 6 | `Value` | 其余 | 预计月底用量 / 预计剩余 / 预计用尽日期 |

1. `Exhausted` 优先于 `MonthAlmostOver` / `TooEarly`：通用流量已用尽就只说「已用尽」，不再叠加「剩余不足半天」或「本月初」。
2. `remainDays < 0.5` → 不显示「日均可用」（`balance / remainDays` 会爆表）。`Value` 分支只有两种文案：`exhaustDate != null` → 「按当前速度，预计 M 月 D 日左右用尽」；`exhaustDate == null` → 「按当前速度，月底剩余约 x」（x 走 `ui/Format.flowText()`）。日期由 `ratePerDay` 反推，**不输出**「超出 y GB」这类文案。
3. 任意输入为 `null` → 整个预测区块显示「—」，不输出 `NaN` / `Infinity`；**不得**把 `null` 当成 0 走「按量/不限量」文案。

### 11.4 规划建议（可选展示）
- `日均可用 < 50 MB`：建议开省流或订购加油包；连续 3 个有效日消耗 > 日均可用 1.5 倍：提示「近期用量偏高」。日消耗 = `(curr.commonUsedKb - prev.commonUsedKb) × 86400.0 / (curr.at - prev.at)`（按采样间隔归一化到 24 h）。一个日差**有效**需同时满足：`ChronoUnit.DAYS.between(prev.date, curr.date) == 1L`、`(curr.at - prev.at)` ∈ [18 h, 30 h]、`commonUsedKb` 差 > 0。需要 **4 条快照 = 3 个连续有效日差**，且 3 个日消耗都 > 1.5 × 判定时刻的 `日均可用` 才提示。`日均可用` 为 null（输入不齐或 `remainDays < 0.5`）→ 不提示；快照不足或任一日差无效 → 不提示，不插值、不补算。
- 定向流量单独计算，不混入通用流量规划；快照在跨月 / 套餐变更时清空（§8 规则 4/5），清空当天不显示趋势提示

## 12. 参考开源方案
### 12.1 协议来源
| 项目 | 语言 | 用途 | 备注 |
|---|---|---|---|
| [Cp0204/ChinaTelecomMonitor](https://github.com/Cp0204/ChinaTelecomMonitor) | Python | 本项目协议权威来源 | 登录 RSA、凯撒、四接口、`to_summary` |
| [wintersyan/ChinaTelecomMonitor](https://github.com/wintersyan/ChinaTelecomMonitor) | Go | 同协议 Go 实现 | 并发与重试写法 |
| [hlhk2017/ChinaTelecomMonitor-Homeassistant-Integration](https://github.com/hlhk2017/ChinaTelecomMonitor-Homeassistant-Integration) | Python | HACS 集成 | 传感器命名与字段映射 |
| [yahooor/cn-carrier-monitor](https://github.com/yahooor/cn-carrier-monitor) | Python | 四运营商 HA 集成 | 支持短信验证码登录 |
| [gsons/boxjs](https://github.com/gsons/boxjs) | TypeScript | 手机侧方案 | 证明协议可在客户端跑通 |
| [ChinaTelecomOperators/ChinaTelecom](https://github.com/ChinaTelecomOperators/ChinaTelecom) | — | DeviceId 获取 | 登录遇「设备未信任」时参考 |

登录普遍带「信任设备」参数，部分环境要求短信验证——把登录放电脑端正是为了隔离这部分复杂度。

### 12.2 Android 技术组件
| 组件 | 用途 | 关键约束 |
|---|---|---|
| Jetpack Compose (Material3) | UI | `minSdk 36`；`targetSdk 37` 强制 edge-to-edge |
| Glance (`glance-appwidget`) | 桌面小组件 | `updatePeriodMillis="0"`，刷新由 Worker 主动 `updateAll()`；系统最小 30 分钟不可控 |
| WorkManager | 恢复入口 + 一次性执行 | **周期硬下限 15 分钟**；`OneTimeWorkRequest` 承担所有实际刷新；unique work 链见 §7.2 |
| AlarmManager | 主通道定时触发 | `setAndAllowWhileIdle`（无需精确权限，Doze 放行，时刻由系统决定）；receiver 内不做网络；`nextAlarmAt` 可与 `dumpsys alarm` 对照 |
| OkHttp + kotlinx.serialization | 网络与 JSON | OkHttp 默认 TLS 1.2/1.3 + CHACHA20，EventListener 做请求计数取证；`JsonElement` 宽松解析，字段缺失落 null 不抛 |
| DataStore + Keystore (AES-GCM) | 凭据 / 结果 / 快照 / 调度状态 | 仅 `AuthCredential` 用 Keystore AES-GCM 密文；`FlowSummary` / `DailySnapshot` / `ScheduleState` 是 app-private **明文**，内容不含 token 或原始 JSON（`FlowSummary.phone` 为自用展示数据）；`allowBackup=false` + `dataExtractionRules` 排除凭据；解密失败清凭据重导入 |
| 禁用 `material-icons-extended` | — | 几 MB，与 6 MB 预算冲突（§16.2） |

依赖纪律：只允许「本地开发库」与「零云端依赖」两类——OkHttp / kotlinx.serialization / Compose / Glance / WorkManager / DataStore 属本地库，可接受；统计、推送、广告、云端配置类 SDK 一律不引入。时间 API 用 JDK `java.time`，不引入 `kotlinx-datetime`。

### 12.3 备选 / 降级方案与已排除方案
| 方案 | 说明 | 分辨率 |
|---|---|---|
| HTTP Request Shortcuts（开源） | 定时 POST + 通知栏显示，零代码 | 降级项：不能做 RSA 登录，仍需电脑端取 token |
| Tasker + KWGT | Tasker 请求写全局变量，KWGT 渲染卡片 | 降级项：付费、调试成本高 |
| Home Assistant Companion | 组件直接绑 `sensor.telecom_general_data_remaining` | 降级项：需常年在线的 HA |
| 青龙 + 推送 | 每天推送到微信 / Bark / 钉钉 | 降级项：纯被动、仍需服务器 |
| 中国电信官方 App 小组件 | 需装 150MB+ App 并常驻 | **排除**：与「不装电信 App」冲突 |
| 短信 `108` → 10001 | 体验割裂，无法结构化展示 | **排除** |
| 浏览器网页版 | 跨域（CORS）无法直连电信接口 | **排除** |
| 电信小程序 / 公众号 | 仍需逐层点击，不满足「一眼可见」 | **排除** |
| 常驻前台服务作为刷新链一环 | 常驻通知用 `NotificationManager` 即可；Doze 下前台服务同样不被调度。技术上还叠着 12+ 后台启动限制（除官方豁免外抛异常）、14+ 的 `specialUse` 类型声明与专用权限、`dataSync` 在 15+ 有 6 小时/日上限、`BOOT_COMPLETED` 被 OriginOS 默认拦 | **排除**：代价高于收益 |

## 13. 里程碑（状态表）

| 阶段 | 状态 | 一句话结果 | 验收指针 |
|---|---|---|---|
| M0 | ✅ 已完成 | 登录脚本跑通、真实响应落 fixtures、字段表与凯撒/时区单测 | `ShiftTest` / `TimestampTest`；V1/V2 已结项；§4.4 基线留存 |
| M1 | ✅ 已完成 | App 骨架 + 手动粘贴导入（唯一路径）+ `AuthCredential` 有效值 + 启动恢复 | N8 / N12；`PayloadParserTest`、`ScheduleStateStoreTest` |
| M2 | ✅ 已完成 | 调度链（闸门 + alarm + Worker + `ScheduleState`）、静默期、常驻通知、退避、X201 重导入 | N1–N4、N9、N11、S17；`RefreshGateTest`、`CoordinatorFlowTest`、`AlarmCandidateTest` |
| M3 | ✅ 已完成 | Glance 小组件 2×1/4×1、主体与刷新键双热区、断网保留上次值 | `ManualAppendTest`（真机）；组件只读缓存 |
| M4 | ✅ 已完成 | 日均可用、月底预测、分级色、31 天快照与趋势提示 | N5 / N10 / N13；`PlanCalculatorTest`、`SnapshotStoreTest`、`FormatTest` |
| M5 | ⬜ 待办 | vivo 小组件与负一屏适配（依赖 §10.2 调研） | 负一屏可展示；不可行则给出替代路径结论（V4） |
| M6 | ✅ 已完成 | 稳定性：持续运行观察、OriginOS 白名单引导、real release 签名 | 重启后自恢复；进程被杀后下一 alarm 恢复；自签证书 `CN=telecom-flow` 出包并真机 `install -r` 通过 |
| M7 | ✅ 已完成 | 体积门禁与发布：R8 + 单 ABI + 资源裁剪、门禁脚本、签名 APK | `tag v1.1.0` 已发布；`assembleRelease` 产物 4,909,394 字节 < 6,291,456（§16.2）；`tools/check_size.sh` 一条命令可跑 |

阶段验收的具体断言一律以 §7.5（S1–S17）与 §15.2（N1–N18）为准，本表只做状态索引。

## 14. 风险与对策
| 风险 | 概率 | 影响 | 对策 |
|---|---|---|---|
| Doze / 深度睡眠 / OriginOS 杀后台导致刷新变稀、开机不自恢复 | 高 | 数据陈旧、定时失效 | 如实标注「上次更新 xx 分钟前」；alarm + periodic 双通道；开机与解锁补刷；引导「自启动 / 电池白名单」；不承诺准点（§7.2） |
| 非精确闹钟被系统延后/合并，15 分钟退化为小时级 | 高 | 期望落差 | 只验证触发链完整与间隔分布，不把准点当门禁；periodic 走同一闸门自恢复（§7.2、M2） |
| 多触发源叠加造成重复请求或双退避 | 中 | 风控风险、电量浪费 | 唯一 `RefreshGate` + 同一 unique work 链（`KEEP` / `APPEND_OR_REPLACE`）+ `lastAttemptAt` 防抖；不用 `Result.retry`（§7.2、§7.4） |
| `POST_NOTIFICATIONS` 被拒 / `SCHEDULE_EXACT_ALARM` 未授权或被撤销 / Keystore 恢复后 `AEADBadTagException` | 中高 | 通知不可见、精确刷新不可用、启动崩溃 | 权限只在前台申请一次、被拒降级并提示；精确刷新默认关、回落主通道并监听授权变化广播重排；`allowBackup="false"` + `dataExtractionRules` + 解密失败清凭据重导入（N7） |
| 导入 payload 结构变化 / 手误粘贴 | 中 | 导入被拒或覆盖旧凭据 | `v=2` 版本校验 + 必填/`at` 严格校验 + 可选字段逐项回落 + 原子写入（无效导入旧凭据逐字节不变，N8） |
| token 被挤下线 | 中 | 数据停止更新 | 不在手机登录电信 App/小程序；`X201` 一次重导入入口（`reimportPrompted` 去重）；电脑端脚本一键重跑 |
| 接口变更 / 风控 | 中 | 功能失效 | 解析层宽松容错、未知字段落 null；仅 `RAW_CACHE_ENABLED=true` 的 debug 才落 `cacheDir` 原文排障；UA 与常量随 payload 可改（不重打包）；失败退避 |
| 负一屏不收录第三方组件 | 中高 | R7 无法达成 | M5 前真机验证（V4），准备 §10.2 备选路径 |
| 短信字段不存在 | 中高 | 短信需求无法完全达成 | M0 用原始 JSON 确认（V2）；不存在则标注「运营商未提供」 |
| 体积超限 | 中 | 门禁不过 | 只保留 `material-icons-core`；资源裁剪只留 `zh`；门禁不过按 §16.2 顺序排查 |
| 合规 | 低 | — | 仅自用侧载，不分发、不上架、不提供公开 API |

## 15. 验收与待验证
### 15.1 待验证清单（V）
| 编号 | 事项 | 验证方式 | 时机 | 状态 |
|---|---|---|---|---|
| V1 | 登录链路：是否触发短信验证 / 设备信任、服务密码是否必需、可否改用短信码登录 | 电脑端实跑 `get_token.py`；参考 `cn-carrier-monitor` | M0 | ✅ 已结项（服务密码与短信码两条路线均跑通） |
| V2 | 原始响应字段：是否存在短信节点、`flowList` 四分支实样、文案单位换算是否与接口 KB 字段一致 | 原始 JSON 落盘后全字段检索 | M0 | ✅ 已结项：无短信节点；`flowList` 实测 1 条（分支①） |
| V3 | token 实际有效期 | 记录导入与失效时间，长期观察 | 长期 | 观察中 |
| V4 | AppWidget 与负一屏：OriginOS 主动 `updateAll()` 的频率限制、负一屏是否收录第三方组件 | 真机测试 | M5 前 | 待办 |
| V5 | Doze / OriginOS 下 alarm 实测触发间隔、`BOOT_COMPLETED` 与白名单的实际放行 | 触发记录 + `dumpsys alarm` 对照；只记录间隔分布，不承诺准点 | M2 前 | 持续观察 |
| V6 | `SCHEDULE_EXACT_ALARM` 被拒 / 运行中撤销后的回落行为，以及授权变化广播是否触发重排 | 真机撤销权限后观察 `nextAlarmAt` 与 `dumpsys alarm` | M2 前 | 待真机复验 |

### 15.2 负向断言（N1–N18）
每条都是「触发条件成立且目标状态确实没变」，不允许用打印文案或退出码充当证据。状态读取统一走 `adb shell run-as <pkg> sh -c 'cat files/datastore/*.preferences_pb'`（debug 与 `releaseLike` 均可读；release 不可 `run-as`，用 `releaseLike` 等价取证）。**整文件 sha256 比对只用于 N8 的 auth**；其余断言按字段解析后比较（N3），`nextAlarmAt` 单列（N9）。

| 编号 | 断言 | 验证方式 |
|---|---|---|
| N1 | 静默期 00:00–07:00 内定时类触发**零**出站请求；`lastAttemptAt` 不因这类触发推进（`MANUAL` 是唯一例外，§7.2） | ①单测（主证据）：注入 CN 时钟到 00:30，`SCHEDULED` 调 Gate 断言 `Verdict.Skip(QUIET_HOURS)` 且 `lastAttemptAt` 不变——静默期内 `SCHEDULED` 本就不排 alarm，真机无可观察触发；②真机（外部证据）：用 `BOOT` / `RESUME_UNLOCK` / `CONNECTIVITY` 触发（闸门同样拦截）并读 `nextAlarmAt` = `nextAlarmCandidate`（通常下一 07:00，若未来退避更晚则取 `nextEligibleAt`），二者共同证明零出网；③应用 UID 流量前后差（`dumpsys netstats detail` 该 uid rx/tx）+ 请求计数 + `adb logcat` 仅作辅助 |
| N2 | 通知开关关闭时**不创建**常驻通知、**不启动**任何前台服务，但定时刷新与小组件继续 | 只解析 `dumpsys notification --noredact` 的**活动通知**段（不读历史/records 段）；`dumpsys activity services <pkg>` 无自建服务；调度继续的主证据 = 观测窗口内发生实际 Run / alarm 重排，`lastAttemptAt` 随实际 Run 更新且 `nextAlarmAt` 非空（允许提前或延后，不要求单调）；`fetchedAt` 仅在接口正常返回时作辅助（5xx/X201 不算失败）。观测窗口与非精确闹钟口径一致，**不承诺两个间隔内必然成功** |
| N3 | Gate 执行**前**已离线时零请求，`failStreak` / `lastAttemptAt` / `lastSuccessAt` / `nextEligibleAt` 四字段前后不变（**不覆盖** Gate 已 Run 后 POST 阶段断网的竞态，后者按在线失败计数，§7.4） | debug 构建：开飞行模式跑一个周期，`run-as` 导出 `schedule.preferences_pb` 并**解析后只比较这四个字段**（整文件字节会因合法重排的 `nextAlarmAt` 变化而误判）；`nextAlarmAt` 按 N9 单独断言；回连后补刷一次 |
| N4 | `X201` 时停止本周期重试、只发一次重导入入口、**不进入**退避，并退出已有退避窗口 | 单测：①先注入一次在线失败，使 `failStreak=1`、`nextEligibleAt != null`；②再注入 `X201`，断言 `nextEligibleAt` **变 null**、`failStreak` **仍为 1**（本次不 +1）、响应处理阶段 `lastAttemptAt` 不变、后续 `NEEDS_REIMPORT` Skip 也不推进；③有效重导入后 `failStreak=0`、`nextEligibleAt=null`；④`reimportPrompted` 仅 false→true 一次（读持久化字段）；真机观察活动通知只出现一次 |
| N5 | `commonTotalKb` 为 `null` 与为 `0` 两种情况下都**不做除法**、无崩溃；派生字段均为「—」；对照组原值字段分别显示「—」与 `0`；派生状态无 `NaN` / `Infinity`（不只依赖 `grep FATAL`） | Compose 单测分别渲染 `null` 与 `0` 两个对象，断言派生文本为「—」、原值文本分别为「—」与 `0`，且派生状态无 `NaN` / `Infinity`（不只依赖 `grep FATAL`） |
| N6 | 原始 JSON **不写入** DataStore 主对象；且只在 `RAW_CACHE_ENABLED=true`（仅 debug）写 `cacheDir/last_raw.json` | ①debug（`RAW_CACHE_ENABLED=true`）：`grep` 主对象不含更可靠的原始特征（`headerInfos` 及 fixture 特有完整节点，不只 `responseData`）且 `cache/last_raw.json` 存在；②`releaseLike` 变体（`initWith release`、minify/shrink 保持、`RAW_CACHE_ENABLED=false`、`debuggable=true`）：刷新若干次后 `run-as` 断言该文件**不存在**；③真 release：`debuggable=false` 且与 `releaseLike` 共用同一 `RAW_CACHE_ENABLED=false` 配置（release 无法 `run-as`，故用 ② 作等价负向证据） |
| N7 | `allowBackup=false` 时备份/迁移不含凭据；Keystore 解密失败**不崩溃**，走清凭据 + 重导入 | 先用同工程 `allowBackup=true` 的对照包跑 `adb shell bmgr backupnow <pkg>` 拿到阳性结果，再对 release 包断言不可备份（不单靠 `bmgr` 结论推断所有厂商 D2D）；`apkanalyzer manifest print <apk> \| grep allowBackup` 为 `false`；Keystore 失败用 instrumentation 调 `KeyStore.deleteEntry()` 或向 `auth.preferences_pb` 注入坏密文触发 `AEADBadTagException` 路径，断言进导入页且无崩溃 |
| N8 | 无效导入（`v` 非整数/≠2、必填缺失、`at` 非法）**不覆盖**旧凭据、**不生成 importId**、**不写任何文件** | 导入前记录 `auth.preferences_pb` 的 sha256 与 `schedule.preferences_pb` 的 `acknowledgedImportId`；逐类构造无效 payload 导入；导入后 auth sha256 与文件字节完全一致（整文件比对仅限 auth，测试期间不产生其它 auth 写入）、auth 内 `importId` 不变、`acknowledgedImportId` 不变；随后用合法 payload 导入成功（证明未被锁死） |
| N9 | 任何 `Skip`（`QUIET_HOURS` / `OFFLINE` / `NEEDS_REIMPORT` / `DEBOUNCED` / `BACKOFF` / `TOO_SOON`）都**不更新** `lastAttemptAt`，但 `nextAlarmAt` 必须有效且 alarm 链不断；`BOOT_COMPLETED` 在 quiet / offline / needsReimport 下也必须重建 alarm | 逐类构造 Skip 条件并读 `schedule.preferences_pb`：`lastAttemptAt` 前后相同、`nextAlarmAt` 非 null 且与 `dumpsys alarm` 条目对应（允许提前/延后，不要求单调）；静默期起点触发后 `nextAlarmAt` = `nextAlarmCandidate`（通常下一 07:00，若未来 `nextEligibleAt` 更晚则取它）；开机广播后即使闸门 Skip，`dumpsys alarm` 仍有新条目 |
| N10 | 接口未知字段落 `null`，**不被写成 0**；0 与 null 在 UI/公式中表现不同；分支 ② 的推导零不得扩散到缺节点场景 | 缺节点 fixture：`flow.preferences_pb` 对应键不存在或为 null（字面 `0` 视为失败），UI 显示「—」，预测区显示「数据不完整，暂不预测」；「接口明确给 0」fixture：数值显示 `0`、预测区显示「按量计费/不限量，无预测」；「已超出」fixture：`balanceKb == 0L` 且 `totalKb == usedKb`，其余条目仍为 null |
| N11 | `SCHEDULED` 早触发 ≤ 5 s 不判 `TOO_SOON`；任何重排的 `nextAlarmAt - now >= 30 s`；时钟回拨后闸门不锁死；alarm 无重复条目 | 单测三例（`-3 s` → `Run`；`-6 s` → `Skip(TOO_SOON)` 且候选 `>= now + 30 s`；`lastAttemptAt = now + 1 h`（**非静默期**，如注入 14:00）→ `Run`）；真机 `dumpsys alarm \| grep <pkg>` 只有一条且 `when >= now + 30 s` |
| N12 | 启动恢复**不依赖** Activity：auth 已写、schedule 未复位后杀进程，仅走后台路径（`BOOT_COMPLETED` / Worker）仍完成复位并写 `acknowledgedImportId` | instrumentation 直接调 `ScheduleStateStore.load()`（不起 Activity）断言 `needsReimport=false`、`acknowledgedImportId == importId`、`failStreak=0`、`nextEligibleAt=null`；`BOOT_COMPLETED` **仅系统可发**（shell 端用 `am broadcast` 发该 protected broadcast 会被系统拒绝，实测抛异常），等价验证用 instrumentation 直调 `BootReceiver.onReceive(context, Intent(ACTION_BOOT_COMPLETED))` 后读状态；`AEADBadTagException` 注入同路径断言 `needsReimport=true` 且无崩溃 |
| N13 | 超量优先级：`commonUsedKb=1000, commonBalanceKb=0, commonOverKb=500` → 等级 = 已超量（不得判「略快」）；`commonOverKb=0` 不得判「已超量」 | 单测 `StatusLevelTest` 覆盖 `over ∈ {null, 0, 正数} × total ∈ {null, 0, 正数} × 偏差三档` 矩阵，断言 `PlanStatus.level` 与 `usagePct` / `deviation` 的 null 传播 |
| N14 | 未授予「使用情况访问」或本机读数不可信时**零写**：`local_usage_v1` 键值不变，且界面不出现 `0 GB` | 单测：`LocalUsageRules.decide` 对 `NO_USAGE_ACCESS` / `ERROR` / `UNSUPPORTED` / `usedKb == null` 一律返回 `Kept`，且 `LocalUsageStore.record` 后 `daily.preferences_pb` 字节不变；`LocalUsageCardStateTest` 断言未授权无旧值时为 `NoAccess`（不产生带数值的 `Reading`）；真机：撤销 appop 前后 `sha256(daily.preferences_pb)` 相同 |
| N15 | 本机采样失败**不改变** `RunReport.Success` 与成功路径写序（`lastSuccessAt` / `FlowSummary` / 日快照照常写）；`Skip` / `X201` / `HttpError` / `ParseError` 分支**不采样、不写**本机键 | 单测：`CoordinatorFlowTest` 注入抛异常的采样 → `RunReport.Success` 且 `flow` 已写、本机未写；防抖 `Skip` 与 `HttpError` 下采样调用计数为 0；真机：失败响应后 `local_usage_v1` 字节不变、调度三字段按既有规则变化 |
| N16 | 跨月**不重用**上月本机值、不写 0、不删除旧 key | 单测：`LocalUsageRules.displayable` 对 `windowStart != monthStart(now)` 返回 `OtherMonth`；`LocalUsageCardStateTest` 断言该场景为 `Unavailable(OTHER_MONTH)`；`LocalUsageRulesTest` 断言无权限读数不删除跨月旧值 |
| N17 | 覆盖不足时**不宣称整月数据**：必须同时给出「实际可读时长」与「本月已过时长」 | 单测：`LocalUsageWindowTest` 断言 `lostHours` 三档（0 / 3 / 无桶）与 `coverageHours`；`LocalUsageCardStateTest` 断言 `coverageLostHours > 2` 时卡片进入「近 N 天」分支；真机：重启设备后 `lostHours` 变大，首页出现覆盖不足文案 |
| N18 | 「今天已用」补量段（`local_today_gap_v1`）的四条拦截规则都**零写**：① 读数不可信（`usedKb == null` / `NO_USAGE_ACCESS` / `ERROR` / `UNSUPPORTED`）→ `Kept`；② 窗口跨开机点（`complete == false`）→ `Kept`；③ 同日同端点已有值 → `Kept`（不重采）；④ `Skip` / `X201` / `HttpError` / `ParseError` 分支**不采样**；另：首页静默期实时探针**无写入者**（打开首页不改变 `daily.preferences_pb` 字节） | 单测：`TodayLocalGapRulesTest` 断言 `decide` 对 ①②③ 四类输入返回 `Kept`；`TodayLocalGapStoreTest` 用真实 `PreferenceDataStoreFactory`（临时目录）断言 `Kept` 后 `daily.preferences_pb` **字节不变**、`Recorded` 后等值读回；`CoordinatorGapSamplingTest` 断言 `Skip(QUIET_HOURS)` / `HttpError` 下 gap 采样计数为 0、gap 采样抛异常时 `RunReport.Success` 与写序不变（N15 同款）；真机：静默期内用 `BOOT` / `RESUME_UNLOCK` 触发后被闸门拦截，`run-as` 读 `daily.preferences_pb`，`local_today_gap_v1` 键不存在或字节不变；打开首页前后 `sha256(daily.preferences_pb)` 相同 |

### 15.3 真机验收环境
- 目标机：vivo `V2609A` / Android 17（SDK 37），§4.4 的 getprop 输出留存于 `tools/fixtures/device-baseline.txt`；`ro.vivo.os.version` 实测 `17.0`（与「OriginOS 7.x」的预期偏差见 §4.4，不改判据）。
- Android 16：只记录「能否安装启动」，不列入验收判据；Android 15 及更低版本不支持（`minSdk 36` 装不上）。
- 所有真机结论以 `dumpsys` / UID 流量 / 持久化状态文件为准，logcat 仅辅助。

## 16. 工程结构
### 16.1 目录
```
telecom-flow/
├── PLAN.md              # 契约真源（本文件）
├── AGENTS.md            # AI 上手手册（写域 / 不变量 / 提交检查清单）
├── README.md            # 对外落地页
├── docs/                # 理解文档：README / onboarding / architecture / refresh-policy /
│                        # ui-spec / protocol / tools / testing / operations
├── tools/               # 电脑端：get_token.py、fetch_sample.py、pb_state.py、
│                        # check_size.sh、probe_device.sh、research-*.md
│   └── fixtures/        # 脱敏真实响应（sample / missing / userFluxPackage）、device-baseline.txt
└── android/app/src/
    ├── main/java/com/keke/telecomflow/
    │   ├── TelecomFlowApp.kt、AppGraph.kt、MainActivity.kt
    │   ├── core/        Consts、TimeUtil（CN_ZONE/isQuietHours/nextQuietEnd/shift）、AppClock、NetworkState
    │   ├── net/         RequestBuilder、TelecomApi（OkHttp）、ApiOutcome（ApiClassifier）、NetworkMonitor
    │   ├── data/        AuthStore、CredentialRepository、PayloadParser、FlowParser、FlowStore、
    │   │                ScheduleStateStore、SnapshotStore、DataStores、model/Models
    │   │                serial/（AppJson、TimeSerializers）
    │   ├── worker/      RefreshGate、RefreshCoordinator、RefreshWorker、WorkEnqueuer、
    │   │                RefreshEnqueuer、Backoff
    │   ├── alarm/       AlarmScheduler、AlarmReceiver、BootReceiver、ManualRefreshReceiver、
    │   │                ExactAlarmPermissionReceiver、ReceiverJobs
    │   ├── plan/        PlanCalculator（PlanStatus / ForecastState / 文案与色值）
    │   ├── notify/      RefreshNotifier（notifyAction 三态）、OngoingNotifier
    │   ├── widget/      FlowWidget、FlowWidgetReceiver、WidgetRefreshCallback
    │   ├── ui/          AppRoot、HomeScreen、ImportScreen、SettingsScreen、SettingsIntents、Format、Theme
    │   └── cache/       RawCache（受 RAW_CACHE_ENABLED 控制）
    ├── main/res/xml/flow_widget_info.xml         # updatePeriodMillis="0"，单 provider 拉伸
    ├── main/res/xml/data_extraction_rules.xml    # 排除 auth DataStore 的 cloud-backup/device-transfer
    ├── main/AndroidManifest.xml
    ├── test/java/.../                            # JVM 单测（闸门 / 协调器 / 解析 / 快照 / 计算 / 格式化 …）
    └── androidTest/java/.../device/              # 真机：ManualAppendTest、NotifyPermissionTest、SettingsEntryTest
```
`androidTest` 与 `src/main` 同级（`android/app/src/androidTest/...`），不得放在 `src/main/androidTest` 下。
`get_token.py` 输出约定：写 `token_v2.json`（`chmod 600`，字段同 §5.5，`at` 用带 offset 的 ISO-8601），并在终端打印同一份 JSON 供手动粘贴；常量集中在文件顶部（改常量不用重打包）；fixtures 入库前脱敏。
Keystore 失败注入（`KeyStore.deleteEntry()` / 向 `auth.preferences_pb` 写坏密文）走 instrumentation 的等价路径；本仓库不设单独的 review 答复文件，结论一律回流本文件。

### 16.2 构建配置与体积门禁
```kotlin
android {
    compileSdk = 37
    buildFeatures { buildConfig = true }                 // AGP 8+ 默认关闭，buildConfigField 需要显式开启
    defaultConfig { minSdk = 36; targetSdk = 37; ndk { abiFilters += "arm64-v8a" } }
    signingConfigs {                                     // 需 import java.util.Properties
        create("release") {                              // 默认回落 debug 证书：与设备已装包同证书，install -r 原地升级、数据保留
            val propsFile = rootProject.file("keystore.properties")   // 可选，已 gitignore、权限 600
            if (propsFile.exists()) {
                val props = Properties().apply { propsFile.inputStream().use { load(it) } }
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            } else {
                storeFile = File(System.getProperty("user.home"), ".android/debug.keystore")
                storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
            }
        }
    }
    buildTypes {
        debug   { buildConfigField("boolean", "RAW_CACHE_ENABLED", "true")  }
        release {                                        // AGP R8 混淆 + 裁剪
            isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("boolean", "RAW_CACHE_ENABLED", "false")
            signingConfig = signingConfigs.getByName("release")   // 发布产物已签名，不再产出 unsigned
        }
        create("releaseLike") {                          // 只作 N6 的 BuildConfig/RAW_CACHE 与可 run-as 证据，不是 R8 证据
            initWith(getByName("release"))               // 与 release 同一套 minify/shrink/RAW_CACHE_ENABLED=false
            isDebuggable = true                          // ⚠️ AGP 9：debuggable=true 会关闭 R8（构建期给 DEBUGGABLE_AND_MINIFIED_ENABLED 警告）
            signingConfig = signingConfigs.getByName("debug")  // 取证变体固定 debug 签名；release 走 signingConfigs.release
        }
        // buildConfigField("boolean", "DEBUG_TOOLS_ENABLED", ...)：debug=true；release 与 releaseLike=false。
        // 契约：它只允许控制「原始响应落盘 / 调试入口」这类本地诊断开关，不得改变调度与出网语义。
    }
    splits { abi { isEnable = false } }                  // 单 ABI，不做 split
}
```
`releaseLike` 与 release 共用 `RAW_CACHE_ENABLED=false`，只把 `debuggable` 打开以便 `run-as` 断言 `cache/last_raw.json` 不存在；真 release 另断言 `debuggable=false`（`apkanalyzer manifest print`），二者配置同源。
签名：`signingConfigs.release` 缺省回落 `$HOME/.android/debug.keystore`（`CN=Android Debug`，与设备已装包同证书），存在 `android/keystore.properties`（gitignore，600）时用四键覆盖，代码无需改动；`release` 已配 `signingConfig`，产物是已签名的 `TelecomFlow-v<版本>-<buildType>.apk` 而非 `unsigned`（`androidComponents.onVariants` 统一改 `outputFileName`，AGP 只对配置了 `signingConfig` 的 buildType 签名）。
`minSdk = 36` 是刻意选择：首版只服务这台 Android 17 设备。Android 16 仅尽力安装、不保证运行、不设兼容验收；Android 15 及更低版本不支持（`minSdk 36` 装不上），不写低版本测试承诺。依赖纪律：只用 `material-icons-core`，**禁止** `material-icons-extended`；图标用自绘或少量 vector；无第三方云端服务与统计/推送/广告 SDK。
`releaseLike` 与 `release` 的证据分工（v1.4）：`releaseLike` 只证明 `RAW_CACHE_ENABLED=false`、`BuildConfig` 取值与「可 `run-as` 取证」；**R8 裁剪 / `kotlinx.serialization` 存活 / 体积门禁只认 `:app:assembleRelease` 的产物**，因为 AGP 9 下 `isDebuggable = true` 会让 R8 不生效。

门禁（M7 验收）：`apkanalyzer apk summary <apk>`、`stat -f '%z bytes' <apk>`。阈值 `6 * 1024 * 1024 = 6291456` 字节，超出即不通过、不许发版。
超限动作：① `apkanalyzer files list` 定位最大条目并复核传递依赖（`./gradlew :app:dependencies`）；② 资源裁剪（只留 `zh`）与未使用资源清理；③ 仍超限则开 `android.enableR8.fullMode=true` 并复核 keep 规则。

### 16.3 敏感信息与本地文件纪律
| 对象 | 规则 |
|---|---|
| 服务密码 | 只从环境变量或 `getpass` 读取；**禁止**命令行参数、日志、shell history、仓库文件 |
| `token_v2.json` | `chmod 600`，所在目录进 `.gitignore`（含 `tools/.env`） |
| 签名 keystore 与密码 | `signingConfigs.release` 默认回落 `$HOME/.android/debug.keystore`（与设备已装包同证书，`install -r` 保数据）；可选 `android/keystore.properties`（已 gitignore、权限 600）用 `storeFile` / `storePassword` / `keyAlias` / `keyPassword` 四键覆盖。换独立证书需卸载一次（清 datastore 与凭据），步骤见 `docs/operations.md` §6.1 |
| fixtures | 真实响应脱敏后才能入库：手机号、token、姓名、任何账号标识替换为占位符 |
| `cacheDir/last_raw.json` | 仅 `RAW_CACHE_ENABLED=true` 的 debug 写 app-private 目录；`releaseLike`（`debuggable=true`）与 release 均为 `false`，不写（N6） |
| 备份 | `allowBackup="false"` + `dataExtractionRules`：`cloud-backup` 与 `device-transfer` 都排除 `datastore/auth.preferences_pb`；不承诺单靠 `bmgr` 能证明所有厂商 D2D 行为 |

## 17. 附录：电脑端登录产出的 JSON
```json
{"v": 2, "phone": "<PHONE>", "token": "<TOKEN>",
 "provinceCode": "<PROVINCE_CODE>", "cityCode": "<CITY_CODE>",
 "clientType": "#12.2.0#channel50#iPhone 14 Pro#", "userAgent": "P216010901",
 "consts": {"source": "110003", "sourcePassword": "<SOURCE_PASSWORD>", "shopId": "20002"},
 "at": "2026-12-02T14:00:00+08:00"}
```
上图所有敏感值均为占位符（真实值只在本地 `tools/token_v2.json`，权限 600、不入库）。
导入校验：`v == 2` 且必填字段齐全、`at` 为带 offset 的合法 ISO-8601 → 解析为最终有效值并原子写入；任一致命项失败 → 整体拒绝且旧凭据逐字节不变（N8）；可选字段缺项或类型错误 → 该项回落 §5.1 默认值；导入成功后展示号码确认 + `at` 距今时长。

## 18. 修订记录（短表）

| 版本 | 关键变更 |
|---|---|
| v1.4 | ① 语音主口径改为「通用语音」（`voiceBars` 中含「通用」的条目），欠费改取 `arrear` 优先；`voiceDataInfo` 与 `balance` 保留为合计/原值，新增字段一律可空默认 `null`（§5.3、§8、§9）。② `releaseLike` 只作 N6 的 `RAW_CACHE_ENABLED`/`BuildConfig` 与可 `run-as` 证据；**R8 裁剪与序列化存活证据改挂真 `:app:assembleRelease`**（AGP 9 下 `debuggable=true` 会关闭 R8）。③ 补 `DEBUG_TOOLS_ENABLED` 契约（§16.2）。 |
| v1.5 | ① 显示口径统一为「数值与单位无空格、流量 ≥1GB 两位小数去尾零、<1GB 整数 MB、金额去尾零」，唯一实现 `ui/Format.kt`（§9）。② 追认 `DEBUG_TOOLS_ENABLED` 的写入属已授权改动，其契约（debug=true / release 与 releaseLike=false，只控本地诊断）保持不变。 |
| v1.6 | ① `userAgent` 限可见 ASCII `0x20–0x7E`，非法即回落默认值；请求构造侧同样兜底且异常不穿透 `query()`（§5.5）。② 导入三步写序收口 `AppGraph.importCredential()`（`NonCancellable`）；`ScheduleState` 新增 `notificationPermissionAsked`；进程内恢复标志在有效导入后失效（§7.8、§8）。③ 通知权限申请唯一条件与 id `1001`/`1002` 撤销规则（§7.6）。④ 重排唯一收口点改为 `RefreshCoordinator.runOnce()` 的 `finally`；接收器两段预算 7000 / 2000 ms（§7.2）。⑤ 快照 `Unchanged` 不改键值、不承诺零磁盘写（§8）。⑥ 首页次级卡片实际渲染项写实；百分比口径扩展 `pctText()` / `signedPctText()`（§9、§11.2）。⑦ 预测新增 `ForecastState.Exhausted` 并固定判定顺序（§11.3）。⑧ `clockRewound` 与 `toItem()` 单侧文案两条口径写为冻结项（§7.2、§8）。 |
| v1.7 | 首页信息层级重排为「读数 → 趋势 → 折叠区」：新增今日读数（接口无 today 字段，由 `SnapshotRules.todayUsedKb()` 从当天首条快照派生，缺口 / 负差 → `—`，界面标注口径）、自绘每日用量折线图（近 7 日 / 本月可切换，点位来自 `SnapshotRules.dailyUsageKb()`，断档留缺口不填 0）；欠费与账户细节默认收起。深浅双主题跟随系统，语义色集中在 `ui/Theme.kt#AppColors`，不动 `ScheduleState`（§9、§11.1）。v1.7 微调：用户确认删除进度条，占比改为「今日已用」行右端的 30 级字号；剩余 60 级、今日 40 级。`timeProgress` / `exhaustProgress` 保留为计算层 API，当前无 UI 消费点。 |
| v1.8 | 按设计原型统一显示口径（v1.6）：数值与单位间留一个空格、`pctText()` 一位小数去尾零；告警文案新增「比月底早 N 天」（`PlanCalculator.alertText`）；趋势卡补「日均 / 今天」脚注与不满 7 日也画折线；主题可手动切换（`rememberSaveable`，不动 `ScheduleState`）；本月视图 x 按日期比例定位（§9）。 |
| v1.9 | 按设计原型完成排版对齐：① 首页去除全部卡片容器，读数 / 趋势 / 告警 / 折叠区为平面区块 + 细线分隔；刷新入口收进顶部栏图标（账期文字 + 主题 + 刷新），删除首页操作大按钮。② 折叠区改两列 kv 网格，欠费警示色、号码全宽脱敏（`Format.maskPhone`）、专用流量行（`Format.specialFlowText`）。③ 告警行加珊瑚左边条 + 淡底。④ 设置页重写为 `.set-row` 行式排版：分段控件选间隔、描边小按钮做授权/引导、运行状态折叠（§9）。 |
| v2.0 | 小组件外观设置（§9）：`ScheduleState` 尾部新增镜像字段 `widgetOpacityPct`（默认 85）/ `widgetShowToday` / `widgetShowRefresh`；组件改双列「剩余 / 今日已用」（琥珀值，口径仍 `SnapshotRules.todayUsedKb()`，缺数据 `—`），卡片底色 alpha 可调、文字恒不透明；刷新图标可隐藏；设置页新增「小组件」区（滑杆 + 两开关），变更即重绘组件。组件可读字段约束由「不读 `ScheduleState`」修订为「不出网、不读闸门字段，`widget*` 镜像与快照只读」。 |
| v2.1 | 新增本机已用数据源（§8.1、§9）：读 `NetworkStatsManager` 双卡合并值，与账单已用并列展示；自然月 + `Asia/Shanghai` 对齐电信口径，覆盖度显式声明（不假设 30 天），差值由 `LocalUsageReconcile` 单点判定；本机值不进通知与小组件、不参与日均 / 预测 / 等级；存储复用 `daily.preferences_pb` 的 `local_usage_v1` 键（不新增第 5 个 pb）；新增负向断言 N14–N17（§15.2）。 |
| v2.2 | ① 每日用量折线图接入本机历史：新增 `local_usage_daily_v1`（`daily.preferences_pb`，上月+本月 ≤62 条，逐日单独 `querySummaryForDevice`，避开 3600/7200 双桶重复累加；仅 `dayStart >= bootAt` 产点），图上一天一点、账单差分优先、本机逐日兜底、都缺不产点、交界与断档不连线（§8.1、§9）。② 对账阈值固定 100MB（删除百分比缩放），一致时首页卡片整卡不渲染。③ 点位均值收进 `TrendSeries.averageKb`，删除生产 0 引用的 `SnapshotRules.dailyAverageKb`（§9、§16）。 |
| v2.3 | ① 月底预测速度改「近 7 个完整日（不含今天）」日均：删除小数日公式，缺口跳过、可用完整日 < 2 → `TooEarly`，剩余只乘今天之后的整天（今天已用不重复计入）；预期速度 2.33 → ≈2.77 GB/天、月底剩余 ≈12 → ≈1.2GB（§11.3）。② 对账阈值可配置：`ScheduleState.reconcileEqualKb`（30/50/100MB，默认 50），`reconcile()` 带默认值形参；一致时首页整卡不渲染（§8.1）。③ 折线图交互重做：当月 1 日至今、一天一格、可视 7 格、今天固定第 6 格、横向拖动看更早、点选气泡只显示数值；删除「近 7 日 / 本月」切换与「7 日均」文案（§9）。 |
| v2.4 | 「今天已用」改为覆盖 00:00 起：`TodayUsageRules.compose()` = 本机 `[今天00:00, 首条快照.at)` 补量段（`local_today_gap_v1`，首条快照时采一次、同日零写） + 账单增量；当天无首条快照（00:00–07:00 静默期）改显示本机 `[今天00:00, now)`（首页按需实时读、纯内存、零落盘、不碰闸门与写序）。新增守卫：组合值 > 当月累计钳到月累计、账单增量 < 0 不出数、首条快照在未来只用账单增量。已知限制：两段口径不同（本机含免流/定向、双卡合并，7 天实测 +0.2036%）、重启截断、组件静默期不出数（§9、§11.1、§8.1）。 |
| v2.5 | 「今天已用」改**纯本机口径**（`TodayUsageRules.compose` 只改优先级）：主路径 = 本机 `[今天00:00, now)`（`LOCAL_WINDOW`，探针改为**始终启动**、仅前台 `RESUMED` 时读）；降级① 本机补量段 + 账单增量（`GAP_PLUS_BILL`）、降级② 仅账单增量（`BILL_DELTA`）、全无 `—`。**主路径不钳制**（本机今天可能 > 账单月累计，见 L7），仅降级①组合值钳到当月累计。小组件改读 `local_usage_daily_v1[今天]`（与首页同口径、仅新鲜度不同；缺值 `—`）。动因：账单按块结算「滞后 + 突跳」（实测两次刷新月累计不动、随后一次跳 455 MB），纯本机与系统「数据流量」页同源（今天实测 +0.44%）。已知限制 L1–L7 同步改写（§9、§11.1）。 |
| v2.6 | 文档清理（无契约变更）：删除过程性施工文档；同步测试计数与测试类数量、版本号与签名当前态、显示口径空格与短信 `null` 例外；负向断言标题统一为 N1–N18；§18 修订表按版本号排序（此前 v2.5 排在 v1.7 之前）。 |
