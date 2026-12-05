# 安全策略

本仓库是一个自用侧载的 Android 应用：没有服务器、没有账号体系、不收集统计，所有数据留在本机。
对外部访客而言，攻击面主要是两条：**手机上的凭据**（token 与其派生状态）和 **电脑端的登录脚本**
（`tools/get_token.py`）。本文件说明怎么报问题、哪些版本会被修、以及几条你必须知道的事实。

## 支持版本

| 版本 | 是否接收安全报告 | 说明 |
|---|---|---|
| 1.1.x | 是 | 当前版本（versionName 1.1.0 / versionCode 4） |
| ≤ 1.0.0 | 否 | 仅保留历史，不再更新 |

本项目单设备自用、无服务端回滚通道；修复以新版本 APK 侧载的形式给出，不承诺补丁发布时间。

## 报告渠道

唯一渠道：**GitHub Security Advisories**（仓库 → Security → Report a vulnerability）。不公开、可私下讨论修复。
本仓库暂不提供邮件报告渠道；也不要在公开 issue 里复述漏洞细节。

请在报告里写清：受影响版本（`versionName` / `versionCode`）、复现步骤、你观测到的实际行为与预期行为、
能否稳定复现。**不要在公开 issue 里贴下列任何内容**：

- token、`login` / `token` 相关字段、`datastore/auth.preferences_pb` 的十六进制或 base64 内容
- 手机号（含打码后的完整号段）、服务密码、短信验证码、账号名
- 带设备序列号的 `adb` 输出、包含桌面浮窗/通知栏他人信息的截图

需要提供日志时，先按本文末尾的「脱敏」小节处理，或者只贴与本问题有关的几行。

## 凭据与隐私边界

这些是设计约束，不是承诺留给未来实现的口头说明；改动会破坏安全模型，请按缺陷报。

- **token 只在电脑端生成**：`tools/get_token.py` 在本机完成 RSA 登录（服务密码或短信验证码），
  产物 `tools/token_v2.json` 权限 600 且已 gitignore。手机端没有登录实现，不读剪贴板。
- **手机端只消费导出串**：手动粘贴导入，校验通过后用 Android Keystore 的 AES-GCM 加密落
  `datastore/auth.preferences_pb`；解密失败按损坏处理并清空凭据，不静默回退到明文。
- **原始响应不落库**：只有 debug 构建（`RAW_CACHE_ENABLED=true`）才会写 `cacheDir/last_raw.json`；
  release / releaseLike 都是 `false`。
- **无云端**：没有统计、推送、广告、崩溃上报 SDK；除中国电信接口外不发任何请求。
- **备份边界**：`allowBackup=false`，并在 `data_extraction_rules.xml` 里排除凭据文件，
  备份与换机迁移都不带走 token。
- **无前台服务**：刷新靠 alarm + WorkManager，通知由 `NotificationManager` 常驻。
- **权限最小化**：`INTERNET` / `ACCESS_NETWORK_STATE` / `RECEIVE_BOOT_COMPLETED` /
  `POST_NOTIFICATIONS` / `SCHEDULE_EXACT_ALARM` / `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` /
  `PACKAGE_USAGE_STATS` / `WAKE_LOCK`。其中「使用情况访问」只用于本机已用流量读数，可拒绝，拒绝后功能降级。

本仓库不含真实凭据：token、`.env`、`.jks`、`keystore.properties`、`evidence/`、`docs/shots/`
全部 gitignore；fixtures 已脱敏（手机号一律 `13800000000` 类占位）。若你发现某个提交里混进了真实
token 或手机号，请按上面的私密渠道报告，不要开公开 issue 复述内容。

## 关于签名

**发布包的证书**：GitHub Release 附件 `TelecomFlow-v1.1.0-release.apk` 用**自签发布证书**签名。

- DN：`CN=telecom-flow, OU=Personal, O=telecom-flow, L=Shanghai, ST=Shanghai, C=CN`
- 证书 SHA-256 指纹：`4a6dc6b21aaf1d5138b155a5b2e5571fdd98eb52630fdfeedb2ba44ac9f17d40`
- 签名方案：**V2 + V3 两块并存**（RSA 4096 / SHA384withRSA），v1 未启用；`minSdk 36` 设备按 v3 校验。
  注意 `apksigner verify -v` 默认只报「当前 SDK 区间用到哪个方案」，不报「包里有没有」：按
  `--min-sdk-version 24 --max-sdk-version 27` 校验可见 `v2=true`；直接解析 APK Signing Block 也可见
  v2 块 `0x7109871a` 与 v3 块 `0xf05368c0` 同时存在。

自签意味着没有第三方 CA 背书：安装器只校验「同包名 + 同签名」，不校验来源，所以请从本仓库的
Releases 页下载，不要信任第三方镜像站给的同一包名安装包。

**仓库的默认行为（本地自构建）**：`android/app/build.gradle.kts` 的 `signingConfigs.release` 在
找不到 `android/keystore.properties` 时回落 `$HOME/.android/debug.keystore`（alias `androiddebugkey`，
`CN=Android Debug`）。也就是说：**你自己 clone 后 `assembleRelease` 出来的包是调试证书**，与 Release
里的自签包签名不一致。

**两条切换代价（务必先读）**：

- 从旧的 debug 证书构建切到 Release 的自签包，签名不同，`adb install -r` 会失败，必须**先卸载再安装**，
  等于清空应用数据：`datastore` 里的加密凭据（要重新在电脑端导一次 token 并粘贴）、历史用量与对账状态、
  全部设置项。
- 反过来，今后若更换发布证书，同样要卸载重装；已装包的数据不会自动迁移。

**私钥怎么放**：发布证书通过 `android/keystore.properties` 注入（四项：`storeFile` / `storePassword` /
`keyAlias` / `keyPassword`），该文件与 `*.jks` / `*.keystore` 都在 `.gitignore` 里，**不入库**；
本机权限 600。换证不需要改代码，放好四项后重跑发布流程即可（`apksigner verify --print-certs` 复核指纹）。

## 已知不支持 / 未验证

- 未提供真机 instrumentation 的自动化执行结论（CI 只跑 JVM 单测，真机用例需手动跑，见 `docs/testing.md`）。
- vivo 负一屏（原子组件）未验证，不做支持承诺。
- 只支持中国电信；其他运营商的接口与字段未验证。

## 脱敏

要贴日志或截图前：

- 手机号 → `<PHONE>`；token → `<TOKEN>`；服务密码 → `<PASSWORD>`
- 设备序列号只保留后 6 位
- 截掉状态栏里的他人通知、实时网速/VPN 图标、桌面浮窗
- 仓库不含本机绝对路径，命令里统一用 `$ANDROID_TOOLCHAIN_HOME`、`<repo>` 或相对路径
