<p align="center">
  <img src="docs/media/banner.png" alt="电信流量助手：剩余流量一屏看清" width="100%">
</p>

<p align="center">
  <a href="#安装"><img src="https://img.shields.io/badge/5%20%E5%88%86%E9%92%9F%E8%A3%85%E5%88%B0%E6%89%8B%E6%9C%BA-%E8%87%AA%E6%9E%84%E5%BB%BA-48E5A0?style=for-the-badge&amp;logo=android&amp;logoColor=white" alt="5 分钟装到手机 · 自构建"></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/version-1.1.0-137A5B?style=flat-square" alt="version 1.1.0">
  <img src="https://img.shields.io/badge/license-MIT-blue?style=flat-square" alt="license MIT">
  <img src="https://img.shields.io/badge/minSdk-36-3DDC84?style=flat-square" alt="minSdk 36">
  <img src="https://img.shields.io/badge/APK-%E7%BA%A6%204.7%20MB-8CA69A?style=flat-square" alt="APK 约 4.7 MB">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-666?style=flat-square" alt="ABI arm64-v8a">
</p>

<p align="center">
  <b>把中国电信的剩余通用流量、语音、欠费与月底预测压成一屏。</b><br>
  桌面小组件 / 常驻通知 / 首页三处同源；约 4.7 MB，无服务器、无统计与推送 SDK。
</p>

## 亮点

- **一屏看全**：「剩余通用流量」大字读数 + 月额度进度 + 今天已用 + 本月共 / 日均可用，全在首屏，不用滚动。
- **三处同源**：桌面小组件（单 provider，默认 2×1，可拉到 4×1）、常驻通知、首页读同一份缓存、走同一套显示口径。
- **每日用量折线图**：当月 1 日到今天，7 格可视区横向滑动，点选看当日数值，近 7 日 / 本月切换。
- **本机读数对账**：把系统「使用情况访问」的本机流量与账单并排比对，差异 ≤ 50 MB 视为一致，不一致标出来源。
- **刷新自己说了算**：15 / 30 / 60 分钟三档，夜间静默可关，失败退避 1× / 2× / 4×，手动刷新 30 秒防抖。
- **隐私按最小化做**：token 只在电脑端产生，手机端 Keystore AES-GCM 存；无服务器、无统计、无推送、无广告 SDK。

## 界面预览

<p align="center">
  <img src="docs/media/preview-dark.png" alt="首页深色主题" width="30%">
  <img src="docs/media/preview-light.png" alt="首页浅色主题" width="30%">
</p>

<p align="center"><sub>界面预览（视觉稿，非真机截图）：字段取自当前实现，排版以真机为准。</sub></p>

## 安装

**仓库当前没有 Release 附件，需要自己构建一次**（首次要下载 Gradle 依赖，之后约 1 分钟）。

<!-- 发布 Release 后替换上面的锚点按钮：
     1) 在 GitHub 建 tag（如 v1.1.0）并把 TelecomFlow-v1.1.0-release.apk 上传为 Release 附件；
     2) 把首屏 CTA 的 href="#安装" 换成 href="../../releases/latest"，本注释一并删除。
     未建 Release 之前不要启用 ../../releases/latest，会 404。 -->

```bash
# 1) 出包（JDK 21 + Android SDK platforms;android-37.2；仓库自带 gradlew wrapper）
cd android && ./gradlew :app:assembleRelease && cd ..

# 2) 侧载到手机（Android 16+ / arm64-v8a）
adb -s <serial> install -r android/app/build/outputs/apk/release/TelecomFlow-v1.1.0-release.apk

# 3) 电脑端取 token，App「导入」页粘贴整份 JSON → 回首页点「立即刷新」
export TELECOM_PHONE=<PHONE> TELECOM_PWD=<PASSWORD>
python3 tools/get_token.py
```

装机后按提示授予「使用情况访问」权限，本机读数卡片才会出现（不授权只做提示，不影响账单数据）。

## 功能

**看数**

- 剩余通用流量：大字读数 + 月额度进度条 + 「更新于 N 分钟前」。
- 用量拆解：今天已用、月额度已用百分比、本月共 / 日均可用。
- 完整视图（默认折叠）：套餐总量、专用流量、专用语音、通用语音、欠费、余额、流量包明细。
- 每日用量折线图：本月曲线 + 近 7 日视图，样本不足时不评估趋势。
- 日均可用与月底预测：按自然月与分数化时间进度计算，落到「充裕 / 略快 / 偏快 / 已超量」四档。

**三处展示**

- 桌面小组件：单 provider，默认落位 2×1，可横向拉到 4×1、纵向拉高；主体与刷新键双热区。
- 常驻通知：剩余流量 + 今日用量，token 失效时多一个「重新导入」入口。
- 首页：深浅主题切换（仅进程内记忆，杀进程回默认）。

**刷新与恢复**

- 5 个触发源（alarm / periodic、开机与应用更新、网络回连、冷启动与回前台、手动）全部收敛到 `RefreshGate.shouldRun`。
- 15 / 30 / 60 分钟三档，夜间静默 00:00–07:00（可关），失败退避 1× / 2× / 4×，手动刷新 30 秒防抖。
- token 失效（`X201`）只提示一次重导入、不进入退避；电脑端重跑脚本换 token，不用重装。
- 无常驻前台服务：刷新靠 `AlarmManager` + `WorkManager`，通知由 `NotificationManager` 维护。

**设置**

- 15 项开关与阈值：刷新间隔、夜间静默、常驻通知、通知权限、精确刷新、精确闹钟授权、电池优化白名单、
  卡片透明度、显示今日用量、显示刷新按钮、本机流量统计、视为一致的阈值（30 / 50 / 100 MB）、
  登录凭据（重新导入）、运行状态折叠、本机读数诊断行。明细见 [docs/ui-spec.md](docs/ui-spec.md)。

## 已知限制

| 限制 | 说明 |
|---|---|
| 不承诺准点刷新 | 非精确闹钟会被系统合并 / 延后，Doze 与厂商冻结下间隔会明显变长；只保证链路完整、无重复、无断链 |
| 单设备基线 | 只在一台 vivo `V2609A` / Android 17 上验收。`minSdk 36`，Android 15 及以下装不上；Android 16 只尽力安装，未做兼容验收 |
| 只支持中国电信 | 移动 / 联通不适用，接口与字段都是电信的 |
| 短信条数拿不到 | 实测响应没有短信节点，界面直接显示「运营商未提供」 |
| 只能手动粘贴导入 | 不做扫码 / 深链 / 读剪贴板；输入法的智能标点会让自动化导入不可靠 |
| 负一屏未验证 | 桌面小组件可用，但 vivo 负一屏是否收录第三方 AppWidget 未在真机确认 |
| 签发证书 | 发布包用自签发布证书（`CN=telecom-flow`），指纹见 Release 说明；仓库缺 `android/keystore.properties` 时本地构建回落 debug 证书。与旧 debug 包不能 `install -r`，切换需卸载重装、本地凭据与历史会丢 |
| 本机用量要授权 | 「使用情况访问」未授权时卡片只做提示，不显示本机读数 |
| 接口字段会漂移 | 运营商内部接口没有契约承诺，字段变化可能让某项变成「运营商未提供」 |
| 没有多语言 | 资源只保留 `zh`，界面文案全为中文 |

<details>
<summary>构建与自测（开发者）</summary>

前置：JDK 21、Android SDK `platforms;android-37.2`（compileSdk 37 + minor 2）、Python 3.9+。
命令都从仓库根出发，Gradle 用仓库自带的 `gradlew`。

```bash
# 编译 debug 并装机
cd android && ./gradlew :app:assembleDebug && cd ..
adb -s <serial> install -r android/app/build/outputs/apk/debug/app-debug.apk

# 全量单测（413 个用例；真实网络探针默认跳过）
cd android && ./gradlew :app:testDebugUnitTest --rerun-tasks && cd ..

# 发布构建 + 体积门禁（阈值 6,291,456 字节，超限即失败）
cd android && ./gradlew :app:assembleRelease && cd .. && tools/check_size.sh

# 真机 instrumentation（通知开关、设置页跳转、手动刷新共用链）
cd android && ./gradlew :app:connectedDebugAndroidTest && cd ..
```

`android/local.properties` 不入库：`ANDROID_HOME` / `ANDROID_SDK_ROOT` 已导出时不用建；否则在里面写
`sdk.dir=/path/to/android-sdk`（需含 `android-37.2`）。作者本机的包装命令 `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android <task>`
会自动注入 JDK / SDK 环境，与上面的 `./gradlew` 等价。

要发版：按 [docs/release-checklist.md](docs/release-checklist.md) 逐项打钩（版本号、体积门禁、签名、tag 与 Release 附件、证据留存）。

</details>

<details>
<summary>项目结构与三条红线</summary>

```
telecom-flow/
├── android/app/src/main/java/com/keke/telecomflow/
│   ├── worker/    # RefreshGate 唯一闸门 + RefreshCoordinator 唯一出网点
│   ├── net/       # 电信接口：请求构造、凯撒 +2、响应判定
│   ├── data/      # 解析、模型、DataStore（凭据 / 快照 / 本机用量）
│   ├── local/     # 本机流量采样、窗口、对账规则
│   ├── plan/      # 日均、预测、四档判级
│   ├── ui/        # 首页 / 设置 / 导入；Format.kt 是唯一格式化出口
│   ├── notify/    # 常驻通知（无前台服务）
│   ├── widget/    # Glance 小组件
│   └── alarm/     # alarm 调度与候选时刻
├── tools/         # 电脑端脚本、脱敏 fixtures、体积门禁、真机取证
├── docs/          # 10 篇理解文档（入口 docs/README.md）
├── PLAN.md        # 契约真源
└── AGENTS.md      # AI / 新接手者的写域、不变量与检查清单
```

三条不能碰的红线：

1. **唯一出网点**：所有网络请求只能来自 `worker/RefreshCoordinator.runOnce()`，receiver / 组件 / 通知 / UI 禁止直接发请求。
2. **唯一闸门**：`worker/RefreshGate.shouldRun()` 是唯一判定点，分支顺序（token → 离线 → 防抖 → 手动放行 → 静默 → 退避 → 最小间隔）不可重排。
3. **唯一显示口径**：数值格式化只允许 `ui/Format.kt` 一处实现，首页 / 通知 / 小组件共用，禁止各算一套。

</details>

<details>
<summary>文档地图</summary>

| 入口 | 内容 |
|---|---|
| [docs/README.md](docs/README.md) | 文档总索引 + 三条阅读路线（新人 / 改刷新链 / 改 UI） |
| [docs/onboarding.md](docs/onboarding.md) | 5 分钟跑起来、常用命令、已知坑 |
| [docs/architecture.md](docs/architecture.md) | 分层、四条数据流、关键类职责、存储布局 |
| [docs/refresh-policy.md](docs/refresh-policy.md) | 刷新链唯一契约：触发源、闸门顺序、退避、alarm 闭环 |
| [docs/ui-spec.md](docs/ui-spec.md) | 显示口径、页面结构、通知与小组件、本机用量卡片 |
| [docs/protocol.md](docs/protocol.md) | 查询接口、凯撒混淆、响应结构、token payload v2 |
| [docs/tools.md](docs/tools.md) | 电脑端脚本、退出码、fixtures 与脱敏规则 |
| [docs/testing.md](docs/testing.md) | 测试矩阵、命令、负向断言摘要、证据规范 |
| [docs/operations.md](docs/operations.md) | 真机取证、体积门禁、设备基线、故障排查 |
| [PLAN.md](PLAN.md) | 契约真源（协议 / 刷新 / 数据模型 / 显示与计算口径 / 验收） |
| [AGENTS.md](AGENTS.md) | 给 AI 接手者的写域、不变量与提交检查清单 |
| [docs/release-checklist.md](docs/release-checklist.md) | 把当前工作区发成 Release 的逐项清单（命令 + 证据路径） |
| [CHANGELOG.md](CHANGELOG.md) | 逐版本变更（用户可感知的部分） |
| [SECURITY.md](SECURITY.md) | 安全模型、支持版本、漏洞报告方式 |

</details>

## 已验证

以下数字来自一次完整的本地取证（2026-12-05），原始日志在 `evidence/release-prep/build/`（本地目录，不入库）。

| 项 | 结果 | 证据 |
|---|---|---|
| 全量单测 | 413 tests / 0 failures / 1 skipped（31 个测试类）；唯一跳过的是真实网络探针 `RealApiProbeTest`，设计上默认 skip | `01-unit-tests.log` |
| 发布构建 | `:app:assembleRelease` 成功，R8 + 资源裁剪生效；产物 `TelecomFlow-v1.1.0-release.apk`，4,911,290 字节（4.68 MiB） | `02-assemble-release.log`、`00-SUMMARY.md` |
| 体积门禁 | `tools/check_size.sh` 退出码 0，阈值 6,291,456 字节，余量约 1.31 MiB | `03-check-size.log` |
| 包信息 | `versionName 1.1.0` / `versionCode 4` / `minSdk 36` / `targetSdk 37` / 单 ABI `arm64-v8a` / 无 debuggable 标志 | `04-aapt2-badging.log` |
| 未验证 | 真机 instrumentation（`connectedDebugAndroidTest`）本次无在线设备，只做了编译，未运行 | `06-compile-androidtest.log` |

## 数据来源与免责

- **非官方**：本项目与中国电信无任何关联，未获其授权或认可，不代表其立场。
- **仅自用**：数据取自运营商内部接口（`qryImportantData`），不是公开 API，随时可能变更、限流或封禁；
  公开分发与使用风险自负，建议只在自己的账号与设备上试。
- **凭据不随仓库分发**：`tools/token_v2.json`、`tools/.env`、`android/keystore.properties` 都在本机生成并被 gitignore；
  仓库里没有真实手机号、token 或设备序列号。
- **数据不出本机**：没有服务器，App 只直连运营商接口；原始响应只在 debug 变体落盘，release 不写。
- 协议实现细节（接口地址、凯撒 +2 混淆、字段表）见 [docs/protocol.md](docs/protocol.md)。

## License

[MIT](LICENSE)。第三方依赖以 Apache-2.0 为主（androidx / OkHttp / kotlinx.serialization），未引入 GPL 组件。

更多入口：[文档索引](docs/README.md) ｜ [5 分钟上手](docs/onboarding.md) ｜ [刷新策略](docs/refresh-policy.md) ｜
[界面与显示口径](docs/ui-spec.md) ｜ [契约真源](PLAN.md) ｜ [AI 上手手册](AGENTS.md)
