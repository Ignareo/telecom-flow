# operations：装机、取证、发布与故障排查

面向"要在真机上证明某件事"的人。测试策略与断言清单见 [testing.md](testing.md)；
刷新链为什么这样设计见 [refresh-policy.md](refresh-policy.md)。

## 1. 设备基线与前提

| 项 | 值 |
|---|---|
| 型号 | vivo `V2609A`（`ro.product.device` = `PD2609`） |
| Android | 17（SDK 37）；`minSdk 36`、`targetSdk`/`compileSdk` 37 |
| 厂商系统 | `ro.vivo.os.version` = `17.0`（与最初预期「OriginOS 7.x」不一致：该机厂商版本号与 Android 大版本同步；功能判据不变） |
| 屏幕 | 物理 1260×2750，密度 560 |
| 构建 | `ro.build.type=user`、`ro.debuggable=0`、`arm64-v8a` |
| 序列号 | 只留后 6 位脱敏；任何回执不写完整序列号 |

基线原始输出归档在 `tools/fixtures/device-baseline.txt`。复核命令：

```bash
adb shell getprop ro.build.version.release    # 17
adb shell getprop ro.build.version.sdk        # 37
adb shell getprop ro.vivo.os.version          # 17.0
adb shell getprop ro.product.model            # V2609A
adb shell wm size; adb shell wm density       # 1260x2750 / 560
```

Android 16：只记录"能否安装启动"，不列入验收；Android 15 及更低装不上（`minSdk 36`）。

## 2. 安装与替换

```bash
# 构建
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleDebug

# 装机（显式 -s，env.sh 里的 ANDROID_SERIAL 可能是别的机器）
adb -s <serial> install -r <repo>/android/app/build/outputs/apk/debug/app-debug.apk

# 变体路径
#   releaseLike → android/app/build/outputs/apk/releaseLike/TelecomFlow-v<版本>-releaseLike.apk
#   release     → android/app/build/outputs/apk/release/TelecomFlow-v<版本>-release.apk

adb -s <serial> shell am start -n com.keke.telecomflow/.MainActivity
```

三个变体的用途必须分清：

| 变体 | `RAW_CACHE_ENABLED` | `DEBUG_TOOLS_ENABLED` | `debuggable` | 用途 |
|---|---|---|---|---|
| `debug` | `true` | `true` | 是 | 日常开发；写 `cache/last_raw.json` |
| `releaseLike` | `false` | `false` | 是（可 `run-as`） | **只为取证**：证明关闭后不落原始响应（N6） |
| `release` | `false` | `false` | 否 | 发布产物；R8 裁剪 / 序列化存活 / 体积门禁只认它 |

注意：AGP 9 下 `debuggable = true` 会关闭 R8，所以 `releaseLike` **不是** R8 证据，也不是体积证据。

## 3. 状态取证（所有断言的基础）

debug 与 releaseLike 都能 `run-as`（release 不能）：

```bash
PKG=com.keke.telecomflow

# 看目录
adb -s <serial> shell "run-as $PKG sh -c 'ls -l files/datastore'"

# 导出四个状态文件
adb -s <serial> shell "run-as $PKG sh -c 'cat files/datastore/schedule.preferences_pb'" > /tmp/schedule.pb
adb -s <serial> shell "run-as $PKG sh -c 'cat files/datastore/flow.preferences_pb'"     > /tmp/flow.pb
adb -s <serial> shell "run-as $PKG sh -c 'cat files/datastore/daily.preferences_pb'"    > /tmp/daily.pb
adb -s <serial> shell "run-as $PKG sh -c 'cat files/datastore/auth.preferences_pb'"     > /tmp/auth.pb

# 解析成 JSON（不要直接 cat 二进制）
python3 tools/pb_state.py /tmp/schedule.pb
python3 tools/pb_state.py /tmp/schedule.pb --field nextAlarmAt
```

对比"前后是否变化"时：

- `schedule.preferences_pb`：解析后**逐字段**比较（`lastAttemptAt` / `lastSuccessAt` / `failStreak` / `nextEligibleAt` / `nextAlarmAt` …）。
  不要整文件比字节——合法的 alarm 重排会改 `nextAlarmAt`，整文件比对会误判。
- `auth.preferences_pb`：**只有导入拒绝类断言（N8）**用整文件 sha256：

```bash
shasum -a 256 /tmp/auth-before.pb /tmp/auth-after.pb
```

## 4. N6 专项：releaseLike 证明"不落原始响应"

目标：证明 `RAW_CACHE_ENABLED=false` 的构建在真机上**不会**写 `cache/last_raw.json`。

**前置（先读，否则会把负向证据当正面）**：`connectedDebugAndroidTest` 跑完会**卸载并重装** App，
设备端 `files/datastore/auth.preferences_pb` 与 Keystore 凭据一起消失。因此：

- 若本次取证发生在 instrumentation **之后**，App 内没有凭据 → 刷新会走 `NEEDS_REIMPORT` 分支、根本不出网；
  此时只能证明「**进程启动与刷新被拦后没有创建** `cache/last_raw.json`」，**不能**证明「有凭据、真实出网时也不写」。
- 要取得「有凭据且真实出网」的强证据：先重新粘贴导入 token，确认首页出现数据后，再执行下面第 4 步。
- 两种情形都要在回执里写明属于哪一种，不要混用。

```bash
PKG=com.keke.telecomflow

# 1) 装 releaseLike
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleReleaseLike
adb -s <serial> install -r <repo>/android/app/build/outputs/apk/releaseLike/TelecomFlow-v<版本>-releaseLike.apk

# 2) 确认可 run-as（flags 里应有 DEBUGGABLE）
adb -s <serial> shell dumpsys package $PKG | grep -i flags

# 3) 启动 App，走一次刷新（有凭据时最好真的出网一次）
adb -s <serial> shell am start -n com.keke.telecomflow/.MainActivity

# 4) 断言：文件不存在
adb -s <serial> shell "run-as $PKG sh -c 'test -e cache/last_raw.json; echo EXIT:\$?'"   # 期望 EXIT:1
adb -s <serial> shell "run-as $PKG sh -c 'find cache -maxdepth 1 -name \"*.json\"'"       # 期望空

# 5) 恢复 debug（末态必须是 debug，避免后续取证误判）
adb -s <serial> install -r <repo>/android/app/build/outputs/apk/debug/app-debug.apk
```

判读注意：

- 该断言证明的是"releaseLike 进程启动并刷新后没有创建该文件"。
  「有凭据、真实出网时也不写」另由代码门（`BuildConfig.RAW_CACHE_ENABLED=false`）与
  `cache.RawCacheTest.disabled_writesNothing_andCreatesNoFile`（连父目录都不建）共同覆盖。
- 反面正向对照（debug 有凭据时**会**写）需要先导入 token；若设备输入法把粘贴内容改成智能标点导致导入失败，
  这条对照就缺证据——**如实记录"未完成"，不要用其它证据替代**。
- `RAW_CACHE_ENABLED` 只影响这个旁路文件，不影响出网与渲染。

## 5. 调度取证

```bash
PKG=com.keke.telecomflow

# alarm 条目（唯一外部真源）：应与 nextAlarmAt 对应，且只有一条
adb -s <serial> shell dumpsys alarm | grep -A4 $PKG

# 确认没有自建前台服务
adb -s <serial> shell dumpsys activity services $PKG

# 通知（只读活动通知段，不读历史 records 段）
adb -s <serial> shell dumpsys notification --noredact | grep -A8 $PKG

# 近似出网证据（辅助）：应用 UID 的 rx/tx 前后差
adb -s <serial> shell dumpsys netstats detail | grep -A2 $PKG

# 日志（辅助，不作主证据）
adb -s <serial> logcat -s RefreshCoordinator:I RefreshWorker:I AlarmScheduler:W ReceiverJobs:W
adb -s <serial> logcat -c            # 清缓冲后再复现
```

对账规则：

- `dumpsys alarm` 里的 `origWhen` 与 `nextAlarmAt` **相等**才算一致；
  两者不等先看是否落在两次写之间的窗口（进程被杀 / 正在重排），再复跑一次，不以单次不一致判缺陷。
- `nextAlarmAt` 允许被提前或延后（改间隔、退避、静默期边界都会动它），**不要求单调**。
- 静默期（00:00–07:00）真机上不会有 `SCHEDULED` 出网；要观察拦截请用开机 / 回前台 / 回连触发，
  再读 `nextAlarmAt == nextAlarmCandidate`（通常下一 07:00）。

静默期与"零出网"的完整判定顺序见 `PLAN.md` N1（单测为主证据 + 真机为外部证据）。

## 6. 发布与体积门禁

```bash
# 1) 打 release（R8 混淆 + 资源裁剪 + 单 ABI arm64-v8a）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleRelease

# 2) 门禁：阈值 6 * 1024 * 1024 = 6291456 字节
tools/check_size.sh
tools/check_size.sh path/to/app.apk     # 指定产物
```

退出码：`0` 通过 / `1` 超限（不许发版）/ `2` 找不到 APK 或用法错误。

超限排查顺序：

1. `apkanalyzer files list <apk>` 找最大条目，同时复核传递依赖（`:app:dependencies`）。
2. 资源裁剪（`resourceConfigurations += listOf("zh")` 已开）+ 清理未使用资源。
3. 仍超限再考虑 `android.enableR8.fullMode=true` 并复核 keep 规则。

**R8 与 `kotlinx.serialization`**：R8 裁掉序列化器是本项目最常见的「体积下来了但运行时崩」点
（`SerializationException: Serializer for class ... is not found` 一类）。改 `proguard-rules.pro` 或
开 fullMode 后必须与 keep 规则**配对阅读**：`@Serializable` 模型、`serializer()` 调用与反射式 `Json.decodeFromString<T>` 都要有存活保证；
验证方式是 `assembleRelease` 后跑一次真机冷启动 + 一次导入/刷新，而不是只看体积门禁退出码。

发布前还应确认（release 无法 `run-as`，用 manifest 与 apkanalyzer）：

```bash
apkanalyzer manifest print <apk> | grep -i allowBackup      # 期望 false
apkanalyzer manifest print <apk> | grep -i debuggable       # 期望不存在/为 false
```

### 6.1 出正式包（签名 + 装机）

**版本号唯一来源**：`android/app/build.gradle.kts` 的 `versionCode` / `versionName`（当前 `5` / `1.2.0`）；
改版本只动这一处。

**签名策略**（`signingConfigs.release`）：

| 情形 | 用哪张证书 | 结果 |
|---|---|---|
| 无 `android/keystore.properties` | `$HOME/.android/debug.keystore`（`CN=Android Debug`） | 与设备已装包同证书，`install -r` 原地升级，datastore 里的凭据与历史保留 |
| 有 `android/keystore.properties`（gitignore，权限 600） | 文件里的 `storeFile` / `storePassword` / `keyAlias` / `keyPassword` 四项 | 覆盖默认，无需改代码 |

- **当前态（v1.1.0 起）**：发布包走仓库内自签证书 **`CN=telecom-flow`**（`android/keystore.properties` + `.jks` 均 gitignore，权限 600），
  不再依赖 debug 证书；换机/重装用同一套 `keystore.properties` 才能 `install -r` 原地升级。核对：
  `apksigner verify --print-certs`。
- 0.2.0 当时用 debug 证书出包（证书 SHA-256 `79e2c999ee85ae4380e55aa41bd4c8e8f44a7ae55393e2ce0a6b18e8fe941c84`，历史基线）。
- `releaseLike` 仍是 debug 签名，只作本机取证，不可发布。
- 以前会出 `app-release-unsigned.apk` 的原因：AGP 只对配置了 `signingConfig` 的 buildType 签名，
  而 `release` 当时没配。

**出包与校验**：

```bash
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleRelease
# → android/app/build/outputs/apk/release/TelecomFlow-v<版本>-release.apk（已签名，不再产出 unsigned）

APK=<repo>/android/app/build/outputs/apk/release/TelecomFlow-v<版本>-release.apk
apksigner verify --print-certs "$APK"     # 证书指纹必须与已装包一致
tools/check_size.sh "$APK"                # 0=未超限 / 1=超限 / 2=找不到 APK（阈值 6291456 字节）
shasum -a 256 "$APK"
```

0.2.0 实测：4,808,980 字节（4.58 MiB，阈值 6291456 字节，`check_size` 退出 0）；
`install -r` 原地升级成功、数据保留。

**装机**：

```bash
adb -s <serial> install -r <repo>/android/app/build/outputs/apk/release/TelecomFlow-v<版本>-release.apk
```

`INSTALL_FAILED_UPDATE_INCOMPATIBLE` = 新包与已装包证书不同。**不要 `adb uninstall`**（等于清
datastore：凭据、快照、调度状态全丢）。两条出路：

1. 回到与已装包同证书出包（默认路径）；
2. 接受清数据升级：卸载 → 装新包 → 重新粘贴导入 token。

**切换到独立发布证书**（可选，代价是清一次数据）：

```bash
keytool -genkeypair -v -keystore <repo>/android/release.jks \
  -alias telecomflow -keyalg RSA -keysize 2048 -validity 10000
# 再写 android/keystore.properties（600）四项，然后仍用上面同一套 assembleRelease 命令出包
```

`*.jks` 与 `keystore.properties` 已 gitignore；之后每次升级都必须用同一张证书，
否则重蹈 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。

## 7. 故障排查

| 症状 | 可能原因 | 检查与处置 |
|---|---|---|
| 长时间不更新 | 处于静默期 / 退避窗口 / 未导入 token / 通知关但调度正常 | 设置页看「下次 alarm / 最近出网 / 最近成功 / 失败计数 / 退避至」；`needsReimport` 横幅是否在 |
| 间隔远大于设定 | Doze / 厂商冻结 / 未加电池白名单 | 设置页跳白名单；`dumpsys deviceidle` 看是否进 Doze；非精确闹钟被延后属预期 |
| 重启后不自恢复 | OriginOS 未允许「自启动」/ 后台被禁 | 系统设置里开自启动；用 `dumpsys alarm` 过滤包名看开机后是否重建 |
| 精确刷新开关打开后仍不准 | 未授权或授权被撤销 | 设置页标注应为"已回落 `setAndAllowWhileIdle`"；点「打开精确闹钟授权页」重授权 |
| 通知不显示 | 通知权限被拒 / 开关关 | 首页横幅区分两种原因（互斥）；开关关时调度仍正常，这是设计 |
| 小组件不更新 | 无数据 / 进程未装配 / 刷新键点击被外层吞掉 | 组件只读缓存；断网保留上次值属预期；确认外层没有挂 clickable |
| 刚刷新完马上又点没反应 | 30 秒防抖 | UI 会提示"刚刚已刷新过"；等 30 秒 |
| 导入后仍提示 token 失效 | 导入的 payload 是旧的 / 服务器已把该 token 挤掉 | 重跑 `get_token.py`；不要在手机端登录电信 App/小程序（会挤 token） |
| 装机报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名不同（debug ↔ releaseLike/release） | 先 `adb uninstall com.keke.telecomflow`（**会清凭据，需重新导入**） |
| 卸载重装后要重新导入 | Keystore 密文与新设备/新装不匹配（`AEADBadTagException`） | 预期行为；`allowBackup=false` 是刻意的 |

## 8. 结束态清理（取证后必做）

一次真机取证结束时应回到可复现的干净状态：

```bash
PKG=com.keke.telecomflow

# 1) 装回 debug 变体（若中途装过 releaseLike）
adb -s <serial> install -r <repo>/android/app/build/outputs/apk/debug/app-debug.apk

# 2) 停掉进程，避免后台继续触发干扰下一次观察
adb -s <serial> shell am force-stop $PKG

# 3) 若清过 App 数据 → 需要重新导入 token（提醒，不自动做）
#    adb -s <serial> shell pm clear $PKG      # 会清凭据，谨慎

# 4) 清本地临时文件（不入库）
rm -f /tmp/schedule.pb /tmp/flow.pb /tmp/daily.pb /tmp/auth*.pb

# 5) 确认工作树没有被测试产物污染
git status --short
```

末态要求：设备上装的是 **debug** 变体、App 进程已停、无崩溃记录、本地 `evidence/` 与 `docs/shots/`
仍被 gitignore（`git status` 干净）。

## 9. 只读取证脚本

`tools/probe_device.sh` 用一条命令拿 M2/M3 验收要的 dumpsys 事实（不安装、不启动、不改设备状态）：

```bash
tools/probe_device.sh --dry-run      # 先看会执行哪些 adb 命令
tools/probe_device.sh                # 只读执行，输出可直接贴进回执
```

输出里的序列号需人工脱敏（只留后 6 位）后再引用。
