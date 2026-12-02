# 政企账户可读字段调研（只读探测，2026-12-02）

- 前提：使用 `tools/token_v2.json` 里的**现有 token**，未重新登录、未发短信、未触发图形码。
- 红线遵守：只发 `query/` 下的只读查询；未发送任何含 `pay/charge/order/subscribe/modify/update/set` 的路径；
  同一端点最多 2 次、实测间隔 2.5 s；**0 次重试**；未出现 401/风控/短信二次校验。
- 请求统计：**6 个不同端点、共 8 次请求**（userFluxPackage ×2、qryShareUsage ×2、4 个猜测端点各 ×1 全部 404）。
- 脱敏：手机号、token 一律占位符；原始响应仅本地 `/tmp` 600 留存，不入库。

## 1. 端点探测结果

| # | 端点（POST `https://appfuwu.189.cn:9021/query/`） | 请求体关键字段 | HTTP / headerInfos.code | 结论 |
|---|---|---|---|---|
| 1 | `userFluxPackage` | `queryFlag=0, accessAuth=1, account=凯撒+2(号码)` | 200 / `0000` | **可用**：返回套餐名称、产品级余量、结转、失效时间（见 §2） |
| 2 | `qryShareUsage` | `billingCycle=yyyyMM, account=…` | 200 / `0000` | **可用但为空**：`sharePhoneBeans=[]`、`shareTypeBeans=[]`、`shareTip=null` |
| 3 | `qryBillInfo` | `account=…` | **404** | 该路径不存在（APP 网关无此端点） |
| 4 | `qryArrearInfo` | `account=…` | **404** | 不存在 |
| 5 | `qryUserInfo` | `account=…` | **404** | 不存在 |
| 6 | `qryAccountInfo` | `account=…` | **404** | 不存在 |

> 404 说明：同一网关下不存在的路径返回 HTTP 404（与 `qryImportantData` 正常 JSON 形成对照），不是风控。
> 账单/欠费明细类端点在本 token 可访问的 APP 网关（`appfuwu:9021/query/*`）里**没有找到公开路径**。

## 2. userFluxPackage 新读到的字段（脱敏）

- `mainProductOFFInfo.productOFFName` = **「202412政企行业大流量套餐，299元/月」**
- `mainProductOFFInfo.shareTipDesc` = 「当前号码 181****6236」（说明套餐归属本号码）
- `productOFFRatable.ratableResourcePackages[0].title` = 「国内通用流量」，已用 7.23GB / 剩余 77.30GB（91%）
- 产品级明细 `productInfos`：
  - 「…国内上网含80GB(**群组共享**)（上月结转）」：已用 4.53GB，剩余 0KB，共 4.53GB，**失效 2026-12-31 23:59:59**
  - 「…国内上网含80GB(**群组共享**)」：已用 2.70GB，剩余 77.30GB，共 80.00GB，同一失效时间
- `buttonInfo.buttonTitle` = 「充流量」（只是入口文案，未点击）
- `tips`：超出流量累计口径、跨月流量包计入当月、每月 1–3 日出账期数据可能有偏差等

由此可解释套餐构成：**299 元/月政企套餐 + 80GB 群组共享流量（另有 4.53GB 上月结转，年底到期）+ 云盘 30GB + 语音 8002 分钟（通用 6002 + 专用 2000）**。

## 3. 「5175.10 元欠费」归属判定

| 结论 | 内容 | 级别 |
|---|---|---|
| 欠费字段确实存在 | `balanceInfo.indexBalanceDataInfo.title="当前欠费"`，`arrear="5175.10"`，同时 `balance="0.00"`、`isShowRed="1"`；`thresholdTypes` 下发「您已欠费，为了避免停机尽快充值」+「充话费」按钮 | **事实**（`tools/fixtures/qryImportantData.sample.json`） |
| 本号码套餐为「群组共享」 | 套餐名与产品明细均含「群组共享」，说明流量在群组内共享，计费通常挂在客户账户下 | **事实**（§2） |
| 5175.10 是**客户/账户级**合并欠费 | 依据「群组共享套餐 + 政企客户」推断该欠费为账户级；但**没有任何字段或明细接口能直接证明**归属，不能作为结论 | **推断（未证实）** |
| 5175.10 是**本号码**单独欠费 | 同样无法排除 | **未知** |
| 能否用现有 token 查账单明细来区分 | **不能**：4 个账单/欠费/账户类路径均 404，`qryShareUsage` 空，`qryImportantData` 只有汇总 `arrear` 无明细 | **事实**（§1） |

为什么不能下结论：`indexBalanceDataInfo` 只有 `title/balance/arrear/showFlag/isShowRed`，没有账户标识、客户编码、账期或"客户级/号码级"标记；
`phoneBillBars` 为空且 `loopTips=["月初出账期，暂不支持查询"]`，实时费用本来就是 `--元`。

## 4. 想最终确认欠费归属，可行路径（都不需要重新登录 APP）

1. **用户自己的「中国电信」APP / 网厅**：我的 → 费用/账单 → 欠费明细，页面会显示账期与账户；这是唯一权威口径。
2. **10000 客服**：报号码问「这笔欠费是账户级还是本号码级」；政企客户由客户经理/集团客户系统给出。
3. **单位（客户）侧**：网厅登记客户为政企集团客户（客户名占位 `<CUSTOMER_NAME>`），统一付费一般在单位账户出账，向经办人确认即可。

以上均属用户侧操作，本次任务未执行（不碰登录态、不碰办理/缴费接口）。

## 5. 不可探测项与原因

| 想查 | 为什么查不到 |
|---|---|
| 账单明细 / 历史账单 | APP 网关无公开账单端点；4 个候选路径 404；网厅账单在 `www.189.cn` 另一套登录态（ticket），现有 token 不通用 |
| 欠费所属账户 / 客户编码 / 付费方式 / 信用额度 / 托收 | 无对应可访问端点；`qryImportantData` 与 `userFluxPackage` 都不返回这类字段 |
| 群组成员号码 | `qryShareUsage` 返回空数组（政企群组可能不走该接口，或需集团权限） |
| 办理 / 充值 / 退订 | **红线禁止**，未探测 |

## 6. 复现方式

```bash
# 只读：用现有 token 重放 userFluxPackage（每日 1 次足够，避免风控）
python3 - <<'PY'
# 参见本文 §1 请求体；token 从 tools/token_v2.json 读取，不打印
PY
```

本次探测脚本为一次性内联执行（未落库）；原始响应仅存 `/tmp/acct/*.raw.json`（600，事后已清理）。
如需长期复核，建议在 `tools/` 下新增只读脚本时沿用 `fetch_sample.py` 的 `post_json` 与脱敏逻辑。

> 后续实施计划：三字段（套餐名称 / 套餐流量总量 / 上月结转）的落地方式见 `PLAN-2.md`。
