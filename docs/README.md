# docs 索引：从零理解「电信流量助手」

本目录服务两类读者：**第一次接触这个仓库的 AI / 人**，以及**要改某条链路但不确定契约在哪的人**。
阅读顺序不是线性的——先按你的目标选一条路线，再点进对应文档。

| 文档 | 一句话定位 |
|---|---|
| [onboarding.md](onboarding.md) | 项目是什么、不是什么、目录速览、5 分钟跑起来、常用命令、已知坑 |
| [architecture.md](architecture.md) | 分层与依赖、四条数据流、关键类职责表、存储布局、线程模型 |
| [refresh-policy.md](refresh-policy.md) | 刷新链唯一契约：触发源、闸门顺序、防抖/静默/退避、alarm 闭环、Worker 结果 |
| [ui-spec.md](ui-spec.md) | 显示口径 v1.6、首页四类横幅与状态色、本机已用卡片、每日用量折线图、设置页、通知、小组件、导入页 |
| [protocol.md](protocol.md) | 查询接口、凯撒 +2、响应结构、错误码、token_v2 payload v2、电脑端登录接口 |
| [tools.md](tools.md) | 电脑端脚本：`get_token.py` 两路线与退出码、`fetch_sample.py`、`pb_state.py`、fixtures 与脱敏 |
| [testing.md](testing.md) | 测试矩阵、命令、离线注意、负向断言清单（S/N 摘要 + 指针）、证据规范 |
| [operations.md](operations.md) | 真机安装与取证、N6 releaseLike 取证、体积门禁、设备基线、故障排查 |
| [release-checklist.md](release-checklist.md) | 把当前工作区发成 Release 的逐项清单（命令 + 证据路径 + 实测基线） |

仓库根另有两份必读：[`../README.md`](../README.md)（GitHub 落地页：功能与快速开始）、
[`../AGENTS.md`](../AGENTS.md)（AI 上手手册：写域、不变量、提交检查清单）。

契约真源：**代码 + [`../PLAN.md`](../PLAN.md)**。`../IMPLEMENTATION.md` 是施工细节记录（4800+ 行），
可用于查"某段为什么这么写"，但它不定义契约，与代码冲突时以代码 / PLAN 为准。

---

## 路线 A：新人 15 分钟建立全貌

目标：知道这个 App 干什么、数据从哪来到哪去、改坏哪里会出事。

1. [onboarding.md](onboarding.md) 全文（约 8 分钟）：项目定位 → 一页架构图 → 目录速览 → 5 分钟跑起来。
2. [architecture.md](architecture.md) 的「四条数据流」与「关键类职责表」（约 5 分钟）：
   记住两个唯一——**唯一出网点 `worker/RefreshCoordinator`**、**唯一格式化出口 `ui/Format.kt`**。
3. [refresh-policy.md](refresh-policy.md) 的「触发源矩阵」与「闸门顺序」（约 2 分钟）：
   知道 5 个触发源最终都收敛到一个 `shouldRun`。

读完能回答：token 从哪来？谁发请求？通知/组件为什么不会自己发请求？为什么没有前台服务？

## 路线 B：改刷新链（调度 / 闸门 / 退避 / alarm）

目标：改触发节奏、加触发源、修 X201 处理，且不破坏 30 秒防抖与写序。

1. [refresh-policy.md](refresh-policy.md) 全文——这是刷新链的唯一契约文档。
2. 对照代码：`android/app/src/main/java/com/keke/telecomflow/worker/RefreshGate.kt`（唯一判定点）、
   `worker/RefreshCoordinator.kt`（唯一出网点 + 写序）、`alarm/AlarmScheduler.kt`（唯一 alarm 出口）。
3. [testing.md](testing.md) 的「负向断言清单」：改刷新链必须同时跑
   `gate.RefreshGateTest`、`worker.CoordinatorFlowTest`、`worker.BackoffTest`、`alarm.AlarmCandidateTest`。
4. 收尾看 [`../AGENTS.md`](../AGENTS.md) 的「关键不变量」与「提交检查清单」。

一句话红线：**不要在 receiver / 组件 / 通知 / UI 里直接发请求**，所有网络活动只能来自
`RefreshCoordinator.runOnce`。

## 路线 C：改 UI 与显示口径（文案 / 颜色 / 卡片 / 横幅）

目标：改首页、通知、小组件文案或布局，不改计算口径。

1. [ui-spec.md](ui-spec.md) 全文——显示口径 v1.6 的示例表在这里。
2. 对照代码：`ui/Format.kt`（唯一格式化出口）、`ui/HomeScreen.kt`（首页与四类横幅）、
   `plan/PlanCalculator.kt`（等级判定与文案，**不要在 UI 里重算偏差**）。
3. 单测：`ui.FormatTest`（含 0/null 区分与 GB/MB 边界）、`plan.PlanCalculatorTest`。
4. 若只是改文案：先确认该文案是否属于显示口径；属于口径就要同时改 `Format.kt` 与 `FormatTest`，
   通知与小组件会自动跟随。

一句话红线：**数值格式化只允许 `ui/Format.kt` 一处实现**，UI、通知、小组件都调它，禁止各算一套。

---

## 文档与代码的对应关系

| 主题 | 文档 | 主要代码位置（相对 `<repo>`） |
|---|---|---|
| 装配与生命周期 | architecture.md | `android/app/src/main/java/com/keke/telecomflow/AppGraph.kt`、`TelecomFlowApp.kt` |
| 协议与请求构造 | protocol.md | `android/.../net/RequestBuilder.kt`、`net/TelecomApi.kt`、`net/ApiOutcome.kt` |
| 解析与模型 | protocol.md、architecture.md | `android/.../data/FlowParser.kt`、`data/PayloadParser.kt`、`data/model/Models.kt` |
| 刷新与调度 | refresh-policy.md | `android/.../worker/*`、`alarm/*` |
| 计算口径 | ui-spec.md | `android/.../plan/PlanCalculator.kt`、`data/SnapshotStore.kt` |
| 展示 | ui-spec.md | `android/.../ui/*`、`notify/*`、`widget/*` |
| 电脑端脚本 | tools.md | `tools/get_token.py`、`tools/fetch_sample.py`、`tools/pb_state.py` |
| 测试与取证 | testing.md、operations.md | `android/app/src/test/**`、`android/app/src/androidTest/**` |

## 延伸阅读与规划（非本目录文档，但别漏）

| 文件 | 内容 |
|---|---|
| [`../PLAN-2.md`](../PLAN-2.md) | 增量实施计划：新增「套餐名称 / 套餐流量总量 / 上月结转流量」三字段的显示（政企套餐），契约以 `PLAN.md` 为准，本文只描述怎么改 |
| [`../tools/research-account-fields.md`](../tools/research-account-fields.md) | 政企账户可读字段的只读探测记录（6 端点 / 8 次请求，未触发风控），PLAN-2 的事实来源 |
| [`../tools/research-sms-login.md`](../tools/research-sms-login.md) | 短信验证码登录路线调研（已跑通，落地为 `get_token.py --sms`） |
| [`../tools/research-m5.md`](../tools/research-m5.md) | M5（OriginOS 原子组件 / 负一屏）调研，含「事实 / 推断 / 未知」分级与待真机验证清单 |
| [`../tools/probe_README.md`](../tools/probe_README.md) | 真机只读取证脚本 `probe_device.sh` 的用法 |
| [`../CHANGELOG.md`](../CHANGELOG.md) | 逐版本变更（用户可感知） |
| [`../SECURITY.md`](../SECURITY.md) | 安全模型、支持版本、漏洞报告方式 |

## 维护约定

- 本目录任何文档都不写绝对路径：命令一律用 `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android <task>` 或仓库相对路径。
- 不写真实手机号 / token / 序列号；示例用 `<PHONE>` / `<TOKEN>` 占位。
- 不把 `evidence/`（本地复核报告）写进正文引用；需要时可写「本地 `evidence/`，不入库」。
- 契约变更顺序：先改 `PLAN.md`（契约）→ 再改本目录对应文档 → 最后改代码与测试。
  只改代码不改 PLAN，等于让下一任读者拿不到真源。
