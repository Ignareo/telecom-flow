# tools：电脑端脚本、fixtures 与凭据纪律

`tools/` 全部是**电脑端**脚本（纯标准库，Python 3.9 兼容），不进 APK。App 不实现登录，
只消费这里产出的 JSON。

| 脚本 | 作用 | 需要凭据 |
|---|---|---|
| `tools/get_token.py` | 登录 → 写 `tools/token_v2.json`（600）+ 终端打印同一份 JSON | 是 |
| `tools/fetch_sample.py` | 用 token 取真实响应 → 脱敏 → 写 `tools/fixtures/*.json` | 是（复用 token） |
| `tools/pb_state.py` | 解析 DataStore `.preferences_pb` → JSON（取证用） | 否 |
| `tools/check_size.sh` | APK 体积门禁（6 MiB） | 否 |
| `tools/probe_device.sh` | 真机**只读**取证（dumpsys / netstats），支持 `--dry-run` | 真机 |

## 1. `get_token.py`

### 1.1 两条登录路线

```bash
# 路线 A：服务密码（默认）
export TELECOM_PHONE=<PHONE>
export TELECOM_PWD=<PASSWORD>        # 或写 tools/.env（600）；也可运行时 getpass 输入
python3 tools/get_token.py

# 路线 B：短信验证码（政企号：客户密码由单位持有、无法重置）
python3 tools/get_token.py --sms              # ① 发码（必要时先要图形码）
python3 tools/get_token.py --sms              # ② 要求图形码时按提示输入 4 位
python3 tools/get_token.py --sms              # ③ 输入 6 位短信码 → 换 token 并落盘
python3 tools/get_token.py --sms --status     # 查看卡在哪一步
python3 tools/get_token.py --sms --reset-sms  # 清本地短信状态
python3 tools/get_token.py --sms --dry-run    # 只打印脱敏后的请求体，不联网不写文件
```

### 1.2 参数

| 参数 | 说明 |
|---|---|
| `--phone` | 手机号；缺省读 `TELECOM_PHONE` / `tools/.env` |
| `--device-model` | 覆盖加密串里的设备型号（缺省 `iPhone 14`） |
| `--env-file` | `.env` 路径（缺省 `tools/.env`） |
| `--token-path` | 输出路径（缺省 `tools/token_v2.json`） |
| `--timeout` | 网络超时秒数（缺省 20） |
| `--sms` / `--status` / `--reset-sms` | 短信路线开关与状态操作 |
| `--dry-run` | 不联网、不写文件，打印脱敏请求体 |

**不接受**服务密码 / 短信码 / 图形码的命令行参数——只从环境变量、`.env` 或 `getpass` 读。

### 1.3 短信路线状态机

```
getLoginRandomCode ──┬─ 1016 → getValidationCode（图形码，本地图片）→ 重发
                     └─ ok  → getSmsIdStatus ──┬─ 待验证 → userLoginNormal（6 位码）
                                               └─ 通过  → 取 token
```

- 状态与图片落在用户私有目录 `~/.cache/telecom-flow/`（目录 `0700`）：
  `sms-state.json`（阶段、`sms_id`、计数）与 `captcha-*.png`。
  不用 `/tmp` 固定文件名：固定名 + 先写后 chmod 会留权限窗口，`/tmp` 也可能被符号链接抢占。
- 短信**最多发 3 次**（计数在状态文件里），不自动重试；图形码由人工识别后输入。
- 换到短信路线时设备型号/UA/clientType 与服务密码路线不同（见 [protocol.md](protocol.md) §8）。

### 1.4 退出码表

| 码 | 含义 | 处置 |
|---|---|---|
| `0` | 成功（已写 token 文件 + 终端打印） | 复制终端 JSON 去 App 导入 |
| `1` | 未预期异常 | 看 traceback |
| `2` | 用法错误（参数组合非法、缺少必要的手机号等） | 看 usage |
| `3` | 网络错误（超时 / DNS / TLS） | 检查网络后重跑 |
| `4` | 服务端拒绝认证（账号/密码/设备信任问题） | 换路线或核对凭据 |
| `5` | 服务端要求短信验证 | 改用 `--sms` |
| `6` | 响应结构异常（不是预期的 JSON） | 抓包 / 看 `--dry-run` 对比 |
| `7` | 需要图形验证码（已取到并落盘） | 打开 `~/.cache/telecom-flow/captcha-*.png` 输入 |

### 1.5 输出纪律

- 写文件**先写临时文件再 rename**，失败不留半成品；`token_v2.json` 权限 `600`。
- 常量集中在文件顶部（`LOGIN_URL` / `CLIENT_TYPE` / `USER_AGENT` / `SOURCE` / `SHOP_ID` …）：
  改常量不需要重打包 APK，重新导入即可。
- 终端打印的 JSON 与落盘内容**完全一致**（同一份文本），方便直接复制粘贴。

## 2. `fetch_sample.py`

用现有 token 抓一次真实响应，脱敏后写 fixtures。

```bash
python3 tools/fetch_sample.py                    # 取真实响应 → sample.json + missing.json
python3 tools/fetch_sample.py --dry-run          # 只打印将发送的请求体
python3 tools/fetch_sample.py --derive-missing-only   # 只从现有 sample 重新派生 missing.json
```

参数：`--token`（缺省 `tools/token_v2.json`）、`--out`、`--missing-out`、`--timeout`、`--keep-raw <路径>`（本地另存原文，600，禁止入库）。

退出码：`0` 成功 / `1` 未预期 / `2` 用法 / `3` 网络 / `4` token 失效 / `5` 服务端错误 / `6` 响应异常。

产出：

| 文件 | 内容 |
|---|---|
| `tools/fixtures/qryImportantData.sample.json` | 真实成功响应（脱敏），含 `_fixture` 元数据节点 |
| `tools/fixtures/qryImportantData.missing.json` | 由 sample 派生：删 5 个必需数据节点，专供"缺节点落 null"负向断言 |

`_fixture` 节点是样本元数据（来源、脱敏时间、替换计数、V2 检查结论），**不属于接口响应**，解析器只读 `responseData`。

## 3. `pb_state.py`

DataStore Preferences 的 `.preferences_pb` 是二进制 protobuf，直接用 `cat` 看不出内容。
这个脚本把任意 pb 文件解析成 JSON，是**所有状态类断言取证**的入口。

```bash
python3 tools/pb_state.py /tmp/schedule.preferences_pb
python3 tools/pb_state.py /tmp --file schedule        # 目录模式：按文件名筛
python3 tools/pb_state.py /tmp --field lastSuccessAt  # 只取一个字段
```

典型用法（debug 或 releaseLike 变体，二者都可 `run-as`）：

```bash
adb -s <serial> shell "run-as com.keke.telecomflow sh -c 'cat files/datastore/schedule.preferences_pb'" \
  > /tmp/schedule.pb
python3 tools/pb_state.py /tmp/schedule.pb
```

## 4. fixtures 清单

| 文件 | 内容 | 用途 |
|---|---|---|
| `tools/fixtures/qryImportantData.sample.json` | 真实成功响应（脱敏） | 解析器与显示口径的单测基准 |
| `tools/fixtures/qryImportantData.missing.json` | 删掉必需节点的派生样本 | 「缺节点落 `null`，不许写 0」负向断言 |
| `tools/fixtures/userFluxPackage.sample.json` | 另一接口（套餐明细）的脱敏样本 | 字段调研用，App 暂不消费 |
| `tools/fixtures/device-baseline.txt` | M0 真机 `getprop` / `wm` 原始输出 | 目标设备基线（序列号已脱敏） |
| `tools/fixtures/README.md` | 样本说明 + 脱敏规则 + 生成方法 | 改 fixture 前必读 |

单测直接引用仓库内 fixtures（`android/app/build.gradle.kts` 里
`sourceSets["test"].resources.srcDir("../../tools/fixtures")`），**不在 `src/test/resources` 留副本**：
样本只有一个真源。

## 5. 脱敏规则（入库前必须执行）

1. 键名命中敏感表（`token` / `phoneNum` / `account` / `userName` / `custName` / `sharePhoneNum` /
   `broadAccount` / `idCard` / `deviceUid` …）→ 占位符 `<TOKEN>` / `<PHONE>` / `<NAME>` / `<ACCOUNT>` / `<ID>` / `<DEVICE_ID>`。
2. 独立的 11 位手机号（带数字边界，避免误伤 CDN 图片长数字串）→ `<PHONE>`。
3. 兜底：用验收同款正则（无边界）再扫一遍，把长数字串里"号码形态子串"→ `<NUM>`，保证 fixtures 命中数恒为 0。
4. 长十六进制串 / 长 base64 串 → `<TOKEN>`。
5. 落盘前再断言一次手机号正则命中数为 0；命中则**拒绝写文件**、退出码 1。
6. 原始响应只在本地 `--keep-raw` 路径以 `600` 另存，**禁止入库**。

自检命令：

```bash
python3 -m json.tool tools/fixtures/qryImportantData.sample.json > /dev/null
grep -c "1[3-9][0-9]\{9\}" tools/fixtures/*.json     # 期望全部 0（grep 退出码 1）
```

## 6. 凭据与敏感文件纪律

| 对象 | 规则 |
|---|---|
| 服务密码 | 只从环境变量 / `tools/.env` / `getpass` 读；禁止命令行参数、日志、shell history、仓库文件 |
| `tools/.env` | 权限 `600`，已 gitignore；文件内是 `TELECOM_PHONE` / `TELECOM_PWD`（可选 `TELECOM_DEVICE_MODEL`） |
| `tools/token_v2.json` | 权限 `600`，已 gitignore；含 token，等同账号凭据 |
| 短信状态与图形码 | `~/.cache/telecom-flow/`（`0700`），不入库 |
| 签名 keystore | 默认用 `$HOME/.android/debug.keystore`（与设备已装包同证书）；改独立证书时写 `android/keystore.properties`（已 gitignore、权限 600）的 `storeFile` / `storePassword` / `keyAlias` / `keyPassword`；`*.jks`、`*.keystore` 同样已 gitignore。流程见 `operations.md` §6.1 |
| 真机日志 / dumpsys | `*.log`、`logcat*.txt` 已 gitignore；正文引用只留序列号后 6 位 |

`git check-ignore` 可用于确认某个文件确实被忽略：

```bash
git check-ignore -v tools/token_v2.json tools/.env evidence
```

## 7. 生成新 fixture 的完整流程

```bash
# 1) 拿 token（已有 token 可跳过）
python3 tools/get_token.py

# 2) 抓真实响应 → 自动脱敏 → 覆盖 fixtures（会重新派生 missing.json）
python3 tools/fetch_sample.py

# 3) 断言脱敏干净
grep -c "1[3-9][0-9]\{9\}" tools/fixtures/*.json   # 必须 0
python3 -m json.tool tools/fixtures/qryImportantData.sample.json > /dev/null

# 4) 跑解析层单测（样本变更后第一时间验证）
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks \
  --tests "com.keke.telecomflow.data.FlowParserTest"
```

若样本新增了未知节点：先只更新 fixture 并跑单测（确认落 `null` 不崩），
再决定是否映射到新字段——**不要**为了让测试过而给新字段填 0。

## 8. 常见问题

| 现象 | 原因 / 处置 |
|---|---|
| `get_token.py` 退出 5 | 账号要求短信验证 → 改用 `--sms` 路线 |
| 退出 7 后终端阻塞 | 需要图形码：打开 `~/.cache/telecom-flow/captcha-*.png` 输入 4 位 |
| 退出 4 | 凭据错误 / 设备未信任；确认没有在手机端登录电信 App 把 token 挤掉 |
| 导入 App 失败提示「payload 版本不支持」 | 用了旧版脚本产出 → 重跑 `get_token.py` 生成 `v=2` |
| 导入 App 失败提示 `at` 非法 | 手工改过 JSON，`at` 必须带 offset（如 `+08:00`） |
| `pb_state.py` 输出空对象 | 抓的不是 `.preferences_pb`，或 App 还没写过该文件 |
| `check_size.sh` 退出 2 | 找不到 APK：先 `:app:assembleRelease`，或用参数指定路径 |
