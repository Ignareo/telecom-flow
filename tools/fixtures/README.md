# tools/fixtures

接口响应样本，供 App 侧解析/渲染与单测使用。**入库前必须脱敏**（PLAN.md §16.3、附录 C）。

| 文件 | 内容 | 来源 |
|---|---|---|
| `qryImportantData.sample.json` | 真实成功响应（已脱敏）：含 `flowInfo` / `voiceInfo` / `balanceInfo` / `storageInfo` / `integralInfo` / `thresholdTypes` | `real-query-sanitized`，抓取于 2026-12-02T20:45:22+08:00 |
| `qryImportantData.missing.json` | 由 sample 派生：删掉 5 个必需数据节点，用于 N10「缺节点落 null」 | `derive-missing-only`，节点清单见 `_fixture.removed_nodes` |
| `device-baseline.txt` | M0 真机基线（getprop / wm 输出） | 真机实测原样留存 |

`_fixture` 节点是样本元数据（来源、脱敏时间、替换计数、V2 检查结论），不属于接口响应；解析器只读 `responseData`。

## 本次真实样本的关键结论

- V2「短信节点」**不存在**：整棵响应树里没有 `smsInfo` / `msgInfo` / `messageInfo`，App 侧 `smsLeft` 恒为 null（`_fixture.v2_checks.sms_node_present = 未返回`）。
- `flowInfo.flowList` 长度 **1**（已用+剩余分支：`已用 7.23GB / 剩余 77.30GB / 总 84.53GB`）。
- `flowInfo.specialAmount` 为 **null**（该号无专用流量）——N10「缺节点」的真实来源。
- `flowInfo.commonFlow.total` 是 **空串 `""`**（不是 0）；`totalAmount.total = "88634432"`、`balance = "81056856"`、`used = "7577570"`。
- **所有 `used` / `balance` / `total` / `over` 数值都是 JSON 字符串**（如 `"81056859"`），不是数字。
  M1 已修复：`FlowParser.long()` / `int()` 直接取 `JsonPrimitive.content` 再 `toLongOrNull()` / `toIntOrNull()`，
  同时接受数字字符串与数字字面量；空串 / 非数字 / null 一律落 null（N10：禁止 0 兜底）。
- `balanceInfo.indexBalanceDataInfo.balance = "0.00"`，`arrear = "5175.10"`，`thresholdTypes` 首条为「您已欠费，为了避免停机尽快充值」——业务状态，不是接口异常。
- 脱敏替换计数：`{"<NUM>": 15}`，15 处全部来自 CDN 图片名里的长数字串（如 `https://w.189.cn/bigdata/2023/1/10/11<NUM>39535.png`），不是手机号；本响应不含任何真实号码。

## 生成新的真实样本（需要用户凭据）

```bash
# 服务密码路线（有客户密码时）
python3 tools/get_token.py            # 写 tools/token_v2.json（600）并打印同一份 JSON
python3 tools/fetch_sample.py         # 取真实响应 → 脱敏 → sample.json + missing.json

# 短信验证码路线（政企号，客户密码由单位持有）
python3 tools/get_token.py --sms      # 步进：发码 / 图形码 / 换 token，见 tools/research-sms-login.md
```

`fetch_sample.py` 拿到真实响应后把 `_fixture.source` 写为 `real-query-sanitized`，
并在 `_fixture.v2_checks` 写入 V2 的两个结论（短信节点是否存在、`flowList` 分支条数）。

## 脱敏规则

1. 键名命中敏感表（`token` / `phoneNum` / `account` / `userName` / `custName` / `sharePhoneNum` / `broadAccount` / `idCard` / `deviceUid` …）→ 占位符：`<PHONE>` / `<TOKEN>` / `<NAME>` / `<ACCOUNT>` / `<ID>` / `<DEVICE_ID>`。
2. 独立的 11 位手机号（带数字边界，避免误伤 CDN 长数字串）→ `<PHONE>`；自由文本/URL 里夹带的号码只替换号码本身。
3. 兜底：与验收 grep 同口径（无边界 `1[3-9]\d{9}`）再扫一遍，把长数字串里的「号码形态子串」→ `<NUM>`，保证 fixtures 命中数恒为 0。
4. 长十六进制串 / 长 base64 串 → `<TOKEN>`。
5. 落盘前再断言一次手机号正则命中数必须为 0，命中则拒绝写文件、退出码 1。
6. 原始响应只在本地 `--keep-raw` 路径以 600 权限另存，**禁止入库**。

## 自检

```bash
python3 -m json.tool tools/fixtures/qryImportantData.sample.json >/dev/null
grep -c "1[3-9][0-9]\{9\}" tools/fixtures/*.json     # 期望全部 0（exit 1）
python3 tools/fetch_sample.py --derive-missing-only  # 重新派生 missing.json
```
