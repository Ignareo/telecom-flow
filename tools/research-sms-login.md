# 短信验证码登录（政企号取 token 的替代路线）

状态：**已跑通**。2026-12-02 用政企号（客户密码由单位持有、无法重置）走短信验证码登录拿到 token，
并证明该 token 可正常调用 `qryImportantData`（`headerInfos.code = 0000`，返回真实套餐数值）。
实现落在 `tools/get_token.py --sms`。

## 1. 结论

| 问题 | 结论 |
|---|---|
| 手机号 + 短信码能否换到 token | **能**。`userLoginNormal` 的 `loginType=2` 分支用短信码替代服务密码，返回同样的 `loginSuccessResult` |
| token 是否与 `qryImportantData` 通用 | **通用**。同一 token 调用查询接口返回 `headerInfos.code=0000` / `responseData.resultCode=0000`，含 `flowInfo`/`voiceInfo`/`balanceInfo` 真实数值（见 §6） |
| 是否需要客户密码 | 不需要。短信码 + 图形验证码即可 |
| 是否需要图形验证码 | 首次发码返回 `1016` 时**需要**（本号每次都触发）；图形码有效期很短（实测约 1–2 分钟，过期返回 `0011`） |

## 2. 端点清单

| # | 用途 | 方法 | URL | 关键参数 |
|---|---|---|---|---|
| 1 | 发起短信下发 | POST | `https://appgologin.189.cn:9031/login/client/getLoginRandomCode` | `headerInfos.code=getLoginRandomCode`；`content.fieldData.phoneNum`（凯撒 +2）、`androidId`（凯撒 +2）、`scene="55"`、`validationCode` / `key`（有图形码时填） |
| 2 | 取图形验证码 | POST | `https://appgo.189.cn:9200/query/getValidationCode` | `headerInfos.code=getValidationCode`；`content.fieldData={}`；返回 `data.key` + `data.image`（base64 **JPEG**） |
| 3 | 查短信状态 | POST | `https://appgologin.189.cn:9031/login/client/getSmsIdStatus` | `content.fieldData.smsId`；返回 `data.smsIdStatue`（`1` = 已送达） |
| 4 | 换 token | POST | `https://appgologin.189.cn:9031/login/client/userLoginNormal` | `headerInfos.code=userLoginNormal`、`userLoginName`=凯撒+2(手机号)；`content.fieldData.loginType="2"`、`authentication`=凯撒+2(短信码)、`loginAuthCipherAsymmertric`=RSA(见 §3)、`androidId`=凯撒+2(16 位 hex)、`systemVersion="13"` |

公共 `headerInfos`：`clientType="#11.0.0#channel35#Xiaomi M2013#"`、`shopId="20002"`、`source="110003"`、
`sourcePassword="Sid98s"`、`timestamp=yyyyMMddHHmmss`、`token=""`。User-Agent：`Xiaomi M2013/11.0.0`。

## 3. 登录密文（短信码路线与服务密码路线不同）

```
明文 = 型号(12,不足补'$') + '$'×15 + 手机号(11) + yyyyMMddHHmmss(14) + 短信码(6) + '$'×6   # 固定 64 字符
密文 = base64( RSA-PKCS1_v1.5( 明文, 固定公钥 ) )                                          # 1024-bit → 172 字符
```

- 型号固定 `Xiaomi M2013`（12 字符），与服务密码路线的 `iPhone 14 13.2.{uuid}...0$$$0.` 不同，两条路线的明文模板**不可混用**。
- 公钥与 `PLAN.md §5.4` 相同（`MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDBkLT1...`）。
- 发送前对手机号 / 短信码 / androidId 做凯撒 +2；`authentication` 是**凯撒+2 后的短信码**。

## 4. 流程

```
① getLoginRandomCode（validationCode=""）
   ├─ 0000 + data.smsId → 短信已下发（短信次数 +1）
   └─ 1016           → ② getValidationCode 取图 → 用户输入 4 位图形码
                        → 重发 ① 带 validationCode + key → 0000 + smsId
③ getSmsIdStatus(smsId) 轮询，smsIdStatue=1 表示短信已送达
④ userLoginNormal(loginType=2, authentication=凯撒+2(短信码), RSA 密文) → responseData.resultCode=0000
   → loginSuccessResult.token / provinceCode / cityCode
```

## 5. 失败码矩阵（实测 / 文档）

| 端点 | resultCode | 含义 | 脚本行为 |
|---|---|---|---|
| getLoginRandomCode | `0000` | 下发成功（`data.smsId`） | 落状态文件，提示输入 6 位码 |
| getLoginRandomCode | `1016` | 需要图形验证码 | 自动取图并落 `~/.cache/telecom-flow/captcha-*.jpg`（用户私有目录 0700，`mkstemp` 即 0600），退出码 7 |
| getLoginRandomCode | `0011` | 图形验证码已失效 | 退出码 4，**不重发**，需重新取图 |
| getLoginRandomCode | `1003` | 请求参数错误（空手机号等） | 退出码 4 |
| getSmsIdStatus | `0000` | `data.smsIdStatue` = `0` 未送达 / `1` 已送达 | 轮询最多 5 次；未就绪仍尝试登录 |
| userLoginNormal | `0000` | 登录成功 | 写 `tools/token_v2.json`(600) + 打印同一份 JSON |
| userLoginNormal | 其他 | 验证码错误/失效、设备信任等 | 退出码 4，状态保留，可用同一条短信码重试（不重发短信） |
| qryImportantData | `X110` | 鉴权字段为空 | `fetch_sample.py` 退出码 5 |
| qryImportantData | `X201` | token 失效 | 退出码 5，重跑登录 |
| （任意路径） | — | 路径不存在 | 服务端返回 HTTP 404，可据此判定端点是否存在 |

## 6. 真实响应关键字段（2026-12-02，政企号，已脱敏）

- `headerInfos.code="0000"`，`responseData.resultCode="0000"`，`resultDesc="操作成功"`。
- `flowInfo.commonFlow`：`total=""`（空串）、`balance="81056859"`、`used="7577570"`、`over="0"`。
- `flowInfo.totalAmount`：`total="88634432"`、`balance="81056856"`、`used="7577570"`、`over="0"`。
- `flowInfo.specialAmount = null`（无专用流量）。
- `flowInfo.flowList` 长度 **1**：`国内通用流量`，`leftTitleHh="7.23GB"`、`rightTitleHh="77.30GB"`、`rightTitleEnd="/84.53GB"`。
- `voiceInfo.voiceDataInfo`：`used="0"`、`balance="8002"`、`total="8002"`（分钟，字符串）。
- `balanceInfo.indexBalanceDataInfo.balance="0.00"`、`arrear="5175.10"`；`thresholdTypes` 首条「您已欠费，为了避免停机尽快充值」。
- 无 `smsInfo` / `msgInfo` / `messageInfo` 节点（V2 结论）。
- **注意**：以上 `used`/`balance`/`total`/`over` 全部是 JSON **字符串**，不是数字；App 侧解析需按字符串取整。
- 完整脱敏样本见 `tools/fixtures/qryImportantData.sample.json`。

## 7. 复现命令（用户自助）

```bash
# 0) 手机号写到 tools/.env（TELECOM_PHONE=，TELECOM_PWD 留空即可），权限 600
# 1) 发码；若提示需要图形验证码，会保存图片路径（默认 ~/.cache/telecom-flow/captcha-*.jpg，0600）
python3 tools/get_token.py --sms
#    → 输出「需要图形验证码，已保存：<路径>」，看图片，再次执行：
python3 tools/get_token.py --sms        # 输入 4 位图形码（可含字母）
#    → 输出「短信已下发（第 N/3 次）」，等手机收到 6 位短信码，再次执行：
python3 tools/get_token.py --sms        # 输入 6 位短信码
#    → 写 tools/token_v2.json（600）并把同一份 JSON 打印到终端
# 2) 拉真实响应并脱敏落 fixture
python3 tools/fetch_sample.py

# 辅助
python3 tools/get_token.py --sms --status   # 当前停在哪一步
python3 tools/get_token.py --sms --reset-sms
python3 tools/get_token.py --sms --dry-run  # 只打印脱敏请求体
```

纪律：短信码 / 图形码只通过 `getpass` 交互读入，**不接受命令行参数、不写日志、不入库**；
短信最多 3 次（状态文件 `~/.cache/telecom-flow/sms-state.json`，目录 0700 / 文件 0600）；失败不自动重发。

## 8. 来源（只读取证，2026-12-02）

- [Cp0204/ChinaTelecomMonitor](https://github.com/Cp0204/ChinaTelecomMonitor)：`telecom_class.py` 的 `userLoginNormal`（服务密码路线）与固定 RSA 公钥；issue #36 记录「设备校验」问题（3006）。
- [qiaoba223/qiaoba-toolbox](https://github.com/qiaoba223/qiaoba-toolbox)：`lib/features/ctlogin/ct_gateway.dart` + `ct_crypto_util.dart`，短信登录四端点与 64 字节定长密文模板。
- [mtguowang/plugin-harbor](https://github.com/mtguowang/plugin-harbor)：`plugins/ct.login/manifest.json`，同一流程的声明式实现（含 1016 → 图形码分支、`getSmsIdStatus` 轮询、`loginType=2`）。

## 9. 未验证 / 风险

- 图形码时效很短，需要用户在几分钟内完成「看图 → 输码」，否则 `0011` 需重新取图。
- 政企号可能出现设备信任/二次校验（issue #36 的 3006 类），本号未触发。
- token 有效期未测（PLAN V3 长期观察）；失效后重跑 `--sms` 即可，代价是一条短信。
- SMS 路线的 `clientType` / `userAgent`（`#11.0.0#channel35#Xiaomi M2013#`）已随 token 写进 `token_v2.json`，
  与查询接口配合正常；若后续服务端收紧设备一致性，需重新评估。
