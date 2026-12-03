# protocol：电信查询接口与 token 导入协议

本文是协议层的可执行描述。事实源：

- 契约：`PLAN.md` §4（实测结论）、§5（协议规格）、§8（数据模型）
- 查询实现：`android/app/src/main/java/com/keke/telecomflow/net/RequestBuilder.kt`、`net/TelecomApi.kt`、`net/ApiOutcome.kt`
- 解析实现：`android/app/src/main/java/com/keke/telecomflow/data/FlowParser.kt`
- 登录实现（电脑端）：`tools/get_token.py`
- 真实样本：`tools/fixtures/qryImportantData.sample.json`（已脱敏）

## 1. 查询接口

```
POST https://appfuwu.189.cn:9021/query/qryImportantData
Content-Type: application/json; charset=UTF-8
user-agent: <AuthCredential.userAgent>          # 缺省 P216010901
Accept: application/json
```

TLS 要求（实测结论，PLAN §4.1）：

- 服务器是 `TLSv1.3` + `AEAD-CHACHA20-POLY1305-SHA256`，证书 `*.189.cn`；
  OkHttp 默认配置即可，**不需要**自定义 `SSLAdapter`、不需要降低 SECLEVEL、不需要信任所有证书。
- **必须用域名访问**（SNI）。不带 SNI 会拿到 `*.ctcdn.cn` 的默认证书 → hostname mismatch。
- 禁止 IP 直连；禁止 `hostnameVerifier` 一律返回 true。
- 查询**不需要** RSA、不需要 Cookie：仅依赖 `token` 一个凭据（PLAN §4.3）。

超时（`OkHttpTelecomApi.defaultClient()`）：connect 10s / read 15s / write 10s / call 30s，
`retryOnConnectionFailure(false)`——重试由项目自己的退避控制，不让 OkHttp 叠加。

## 2. 请求体

```json
{"content":{"fieldData":{"provinceCode":"<provinceCode>","cityCode":"<cityCode>",
  "shopId":"<consts.shopId>","isChinatelecom":"0","account":"<手机号凯撒+2>"},"attach":"test"},
 "headerInfos":{"code":"userFluxPackage","clientType":"<clientType>",
  "timestamp":"yyyyMMddHHmm00","shopId":"<consts.shopId>",
  "source":"<consts.source>","sourcePassword":"<consts.sourcePassword>",
  "userLoginName":"<手机号凯撒+2>","token":"<token>"}}
```

硬约束：

- 请求体**只从** `AuthCredential` 取值；`consts` / `clientType` / `userAgent` 在**导入时**已解析为最终有效值，
  运行期请求构造不查任何默认值表（PLAN §5.1）。
- `user-agent` 头只接受可见 ASCII `0x20–0x7E`；落盘旧凭据若仍含非法值，构造请求时一律回落
  `ImportDefaults.USER_AGENT`。构造异常按 HTTP 失败参与 `failStreak` / 退避，**不得穿透出** `TelecomApi.query()`。
  判定唯一实现 `core/HttpHeader`（`isValidValue` / `sanitize`）。
- `account` 与 `userLoginName` 都是手机号凯撒 +2 的结果，两处必须一致。
- `timestamp` 固定 `yyyyMMddHHmm00`（14 位，秒位恒 `00`），按 `Asia/Shanghai` 生成，
  **不用设备时区**（中国无夏令时）。

常量缺省值（仅导入时使用，`data/model/Models.kt` 的 `ImportDefaults`）：

| 字段 | 缺省值 | 可否被 payload 覆盖 |
|---|---|---|
| `consts.source` | `110003` | 是 |
| `consts.sourcePassword` | `Sid98s` | 是 |
| `consts.shopId` | `20002` | 是 |
| `clientType` | `#12.2.0#channel50#iPhone 14 Pro#` | 是（改它不用重打包） |
| `userAgent` | `P216010901` | 是 |

## 3. 手机号混淆（凯撒 +2）

```kotlin
fun shift(value: String, delta: Int): String =
    value.map { ((it.code + delta) and 0xFFFF).toChar() }.joinToString("")
```

- 编码用 `delta = +2`，解码用 `delta = -2`；对 11 位手机号编码后仍是 11 字符。
- 断言落在 `android/app/src/test/java/com/keke/telecomflow/core/ShiftTest.kt`：
  ① 编码结果等价于逐字符 +2；② 往返还原；③ 长度不变且含 8 个 `2`；④ 空串保持空。
  （具体测试向量在代码内；本文不写手机号字面量。）
- 解码用于把共享套餐的号码还原成明文展示，**不是安全措施**，只是协议要求。

## 4. 响应结构

```json
{"headerInfos":{"code":"...","reason":"..."},
 "responseData":{"resultCode":"0000","data":{
   "flowInfo":{
     "totalAmount":   {"used":KB,"balance":KB,"over":KB},
     "commonFlow":    {"used":KB,"balance":KB,"over":KB},
     "specialAmount": {"used":KB,"balance":KB},
     "flowList":[{"title":"...","leftTitle":"...","leftTitleHh":"10.14GB",
                  "rightTitle":"...","rightTitleHh":"...","rightTitleEnd":"..."}]},
   "voiceInfo":   {"voiceDataInfo":{"used":分,"balance":分,"total":分},
                   "voiceBars":[{"title":"国内通用语音","leftTitle":"已用","leftTitleHh":"0分钟",
                                 "rightTitle":"剩余","rightTitleHh":"6002分钟","rightTitleEnd":"/6002分钟"}]},
   "balanceInfo": {"indexBalanceDataInfo":{"balance":"元","arrear":"元"}}}}}
```

解析硬约束（`data/FlowParser.kt`，PLAN §5.3）：

| 项 | 规则 |
|---|---|
| 剩余流量 | 一律取接口 `balance`（KB）。`commonFlow` **没有** `total`，禁止用 `total - used` 反推 |
| 总流量 | `totalAmount` 的 `used`/`balance`/`over` 与 `specialAmount` 的 `used`/`balance` 原样落模型 |
| 余额 / 欠费 | `balanceInfo.indexBalanceDataInfo.balance` 是**字符串**（元）→ `balanceYuan`；欠费取 `arrear`，非空优先，空/缺回落 `balance`。比较转整数分，**不用 `Double`** |
| 语音主口径 | `voiceBars` 中标题含「通用」的条目：`rightTitleHh` → `voiceGeneralBalanceMin`，`leftTitleHh` → `voiceGeneralUsedMin`；无「通用」条时回落 `voiceDataInfo.balance/used` |
| 语音合计 | `voiceDataInfo` 的 `used`/`balance`/`total` 全部保留（`voiceUsedMin`/`voiceBalanceMin`/`voiceTotalMin`），**不覆盖**主口径 |
| 语音专用 | 标题含「专用」的条目 → `voiceDedicatedBalanceMin`，明细单列 |
| 短信 | 只读 `smsInfo.left`；实测该节点**不存在** → `smsLeft` 恒 `null`，UI 显示「—」并标注运营商未提供 |
| 字段缺失 | 未返回节点一律落 `null`，**禁止 0 兜底**；`0` 表示接口明确给 0 |
| 数值形态 | 真实响应里 KB / 分钟都是**字符串**（`"used":"7577570"`），空串 `""` 表示没给值。解析器同时接受数字字面量与数字字符串，空串/非数字/null → `null` |

单位：流量 **KB**、语音**分钟**、余额**元（字符串）**；换算见 §5。

## 5. `flowList` 四分支与文案单位换算

| 分支 | 识别特征 | `usedKb` | `balanceKb` | `totalKb` |
|---|---|---|---|---|
| ① 已用 + 剩余 | `leftTitleHh` 有已用量且 `rightTitleHh` 有剩余量 | 解析值 | 解析值 | used + balance |
| ② 已超出 | `rightTitle`/`leftTitle` 含「超出」且有已用量 | 解析值 | `0L`（**唯一允许的规则推导零**） | used |
| ③ 达量降速 / 不限量 | 只有已用量 + 状态文案 | 解析值 | `null`（未知 ≠ 0） | `null` |
| ④ 无数值 | 只有标题文案 | `null` | `null` | `null`（整条跳过或保留原文） |

单侧文案（**口径冻结**）：只有 `rightTitleHh`、没有 `leftTitleHh` 的条目归入 ④「不填数值、只保留文案」，
**不新增**「只有剩余」分支——单侧文案无法确定 used / total，硬填必然编造数值。

单位换算（`FlowParser.parseSizeKb`）：后缀 `KB`/`MB`/`GB`/`TB`/`B`（大小写不敏感），
1 MB = 1024 KB、1 GB = 1024 MB；无后缀按 KB。文案值只在接口没给 KB 字段时使用；
两者冲突时**以接口 KB 字段为准**。

分钟文案（`FlowParser.parseMinutes`）：从 `"6002分钟"` 这类文案里取第一段整数；无数字/空串 → `null`。

实测样本结论（`tools/fixtures/README.md`）：真实响应里 `flowList` 只有 1 条（分支①），
`specialAmount` 为 `null`（该号无专用流量），`commonFlow.total` 是空串 `""`（不是 0）。

## 6. 错误码与分类

`ApiClassifier.classify(httpCode, body)` 的判定顺序：

1. `httpCode` 不在 200–299 → `HttpError(code, "HTTP <code>")`
2. body 不是 JSON 对象 → `ParseError("响应不是 JSON 对象")`
3. `headerInfos.code == "X201"` → `AuthX201`
4. `headerInfos.code == "X110"` → `AuthX110`
5. 缺 `responseData` → `ParseError("缺少 responseData")`
6. `responseData.resultCode != "0000"` → `ParseError("resultCode=<值>")`
7. 否则 → `Success(root)`（root 交 `FlowParser` 继续解析）

| 错误码 | 含义 | App 处理（契约见 [refresh-policy.md](refresh-policy.md) §6） |
|---|---|---|
| `0000`（resultCode） | 成功 | 正常渲染 |
| `X110` | 鉴权字段为空 | 本地无 token：闸门拦截、不出网；服务端返回：与 X201 同口径（已出网，不计数、不退避） |
| `X201` | token 失效 | 停止本周期重试、只提示一次重导入、**不进入退避**、把 `nextEligibleAt` 显式置 null 退出已有退避 |
| 非 2xx / `IOException` | HTTP / 网络失败 | 按在线失败计数并退避（`IOException` 记为 code 0） |
| 200 但解析异常 | 结构变了或被风控替换 | 保留上次结果，计一次失败并退避；debug 下原始响应在 `cache/last_raw.json` |

X110 的空 token 实测样例（PLAN §4.2）：

```json
{"headerInfos":{"code":"X110","reason":"登陆用户名、token、clientType或者outTime为空"},"responseData":null}
```

## 7. 导入 payload v2

`tools/get_token.py` 输出（写 `tools/token_v2.json`，并在终端打印同一份 JSON 供粘贴）：

```json
{"v": 2, "phone": "<PHONE>", "token": "<TOKEN>",
 "provinceCode": "<PROVINCE_CODE>", "cityCode": "<CITY_CODE>",
 "clientType": "#12.2.0#channel50#iPhone 14 Pro#", "userAgent": "P216010901",
 "consts": {"source": "110003", "sourcePassword": "<SOURCE_PASSWORD>", "shopId": "20002"},
 "at": "2026-12-02T14:00:00+08:00"}
```

字段要求（`data/PayloadParser.kt`）：

| 字段 | 必填 | 校验 |
|---|---|---|
| `v` | 是 | 必须为整数 `2`；缺失 / 非整数 / 非 2 → 整体拒绝，提示「payload 版本不支持」 |
| `phone` / `token` / `provinceCode` / `cityCode` | 是 | 缺失 / 空串 / 类型错误 → 整体拒绝，提示具体字段 |
| `at` | 是 | 必须是带 offset 的 ISO-8601（`OffsetDateTime.parse` 可解）；缺失或非法 → 整体拒绝，**不做"现在"兜底** |
| `clientType` | 否 | 缺失属正常路径（用缺省值，不提示）；存在但空串/类型错 → 该项回落缺省并给一条警告 |
| `userAgent` | 否 | 缺失属正常路径（用缺省值，不提示）；存在但空串 / 类型错 / **含可见 ASCII `0x20–0x7E` 之外的字符**（换行 / 制表 / 控制符 / 非 ASCII）→ 回落 `ImportDefaults.USER_AGENT` 并给一条警告，其余字段照常导入 |
| `consts.source` / `consts.sourcePassword` / `consts.shopId` | 否 | 逐子字段独立回落；`consts` 不是对象 → 三项全回落并警告 |

语义（全有或全无）：

- **任一致命项失败** → 整体拒绝，**旧凭据逐字节不变**，不生成 `importId`，不写任何文件。
- 成功后 `AuthCredential` 内全是最终有效值，并带 App 生成的**新** `importId`（UUID，每次有效导入一个新值）。
- 导入写盘是**三步写序**，唯一收口点 `AppGraph.importCredential()`，整体在 `NonCancellable` 中执行
  （页面退出 / 切 Tab 不中断）：① 原子写 `auth.preferences_pb`；② 复位 `ScheduleState`
  （`needsReimport`/`reimportPrompted`/`failStreak`/`nextEligibleAt`）并写 `acknowledgedImportId`；
  ③ 重排 alarm。三步**跨 DataStore 非原子**（不引入跨库事务），中途崩溃由启动恢复兜底
  （见 [architecture.md](architecture.md) §4.1）。

## 8. 登录接口（仅电脑端，App 不实现）

```
POST https://appgologin.189.cn:9031/login/client/userLoginNormal
```

服务密码路线（`tools/get_token.py` 默认）：

- `code = userLoginNormal`；`phoneNum` / `authentication` 用凯撒 +2。
- `loginAuthCipherAsymmertric` = `RSA(PKCS1_v1_5)` 加密
  `{device_model} {protocol_version}.{uuid12}{手机号}{yyyyMMddHHmmss}{服务密码}0$$$0.`
  公钥固定（来源 `Cp0204/ChinaTelecomMonitor` 的 `telecom_class.py`，PLAN §5.4）。
- 成功：`responseData.resultCode == "0000"`，从 `loginSuccessResult` 取 `token` / `provinceCode` / `cityCode`。
- 服务密码只从环境变量 / `tools/.env` / `getpass` 读取，**禁止命令行参数与日志**。

短信验证码路线（`--sms`，政企号拿不到客户密码时用）：

```
getLoginRandomCode（发码） → [1016 时需要 getValidationCode 图形码] → getSmsIdStatus（轮询状态） → userLoginNormal
```

| 差异项 | 服务密码路线 | 短信路线 |
|---|---|---|
| 设备型号 | `iPhone 14`（可被 `--device-model` 覆盖） | `Xiaomi M2013` |
| `clientType` | `#12.2.0#channel50#iPhone 14 Pro#` | `#11.0.0#channel35#Xiaomi M2013#` |
| `user-agent` | `P216010901` | `Xiaomi M2013/11.0.0` |
| `systemVersion` | `13.2.3` | `13` |
| 场景码 `scene` | 无 | `55` |
| 验证码 | 服务密码 | 6 位短信码（最多发 3 次，不自动重试） |
| 图形码 | 无 | 返回 1016 时必需：4 位字符，图片落 `~/.cache/telecom-flow/captcha-*.png`（目录 0700） |

两条路线都只用标准库（`urllib` + `ssl`），Python 3.9 兼容。实现细节与状态机见 [tools.md](tools.md)；
调研记录见 `tools/research-sms-login.md`。

## 9. 协议变更的应对顺序

1. 先用 `python3 tools/fetch_sample.py` 抓一次真实响应（脱敏后写入 `tools/fixtures/`），确认结构差异。
2. 改 `data/FlowParser.kt`（字段映射 / 分支）或 `net/RequestBuilder.kt`（请求体）。
3. 若只是常量或 UA 变化：**改 `tools/get_token.py` 的 payload 输出并重新导入**，App 不需要重打包。
4. 同步更新 `PLAN.md` §5 / §8 与本文件，再补 `data.FlowParserTest` / `data.PayloadParserTest` 用例。
