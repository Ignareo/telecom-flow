# tools/fixtures

接口响应样本，供 App 侧解析/渲染与单测使用。**入库前必须脱敏**（PLAN.md §16.3、附录 C）。

| 文件 | 内容 | 当前来源 |
|---|---|---|
| `qryImportantData.sample.json` | 成功响应样本，含 `flowInfo` / `voiceInfo` / `balanceInfo` / `smsInfo` 与 `flowList` 四分支 | `synthetic-from-spec`：按 PLAN.md §5.3 构造的占位结构，**不是真实响应** |
| `qryImportantData.missing.json` | 由 sample 派生：删掉 5 个必需数据节点，用于 N10「缺节点落 null」 | `derive-missing-only`，节点清单写在 `_fixture.removed_nodes` |

`_fixture` 节点是样本元数据（来源、脱敏时间、替换计数、V2 检查结论），不属于接口响应；解析器只读 `responseData`。

## 生成真实样本（需要用户凭据）

```bash
# 1) 填 tools/.env（TELECOM_PHONE / TELECOM_PWD），然后：
python3 tools/get_token.py          # 写 tools/token_v2.json（600）并打印同一份 JSON
python3 tools/fetch_sample.py       # 取真实响应 → 脱敏 → sample.json + missing.json
```

`fetch_sample.py` 拿到真实响应后会把 `_fixture.source` 改为 `real-query-sanitized`，
并在 `_fixture.v2_checks` 写入 V2 的两个结论（短信节点是否存在、`flowList` 分支条数）。

## 脱敏规则

1. 键名命中敏感表（`token` / `phoneNum` / `account` / `userName` / `custName` / `sharePhoneNum` / `broadAccount` / `idCard` / `deviceUid` …）→ 替换为占位符：`<PHONE>` / `<TOKEN>` / `<NAME>` / `<ACCOUNT>` / `<ID>` / `<DEVICE_ID>`。
2. 字符串值命中 11 位手机号正则 `1[3-9]\d{9}` → `<PHONE>`（兜底自由文本里的号码）。
3. 长十六进制串 / 长 base64 串 → `<TOKEN>`。
4. 落盘前再断言一次：样本里手机号正则命中数必须为 0，命中则拒绝写文件、退出码 1。
5. 原始响应只在本地 `--keep-raw` 路径以 600 权限另存，**禁止入库**。

## 自检

```bash
python3 -m json.tool tools/fixtures/qryImportantData.sample.json >/dev/null
grep -c "1[3-9][0-9]\{9\}" tools/fixtures/*.json     # 期望全部 0（exit 1）
python3 tools/fetch_sample.py --derive-missing-only  # 重新派生 missing.json
```
