# tools/probe_device.sh 使用说明

真机**只读**取证脚本：一条命令拿到 M2/M3 验收要的 dumpsys 事实，输出可直接贴进验收回执。
不安装、不启动、不改设备状态；`--dry-run` 只打印将执行的 adb 命令行。

```bash
tools/probe_device.sh <alarm|notify|appwidget|netstats|state|crash> \
    [--serial S] [--package com.keke.telecomflow] [--out FILE] [--dry-run]
```

| 选项 | 说明 |
|---|---|
| `--serial` | 设备序列号；缺省读 `ANDROID_SERIAL`，再缺省自动取唯一在线设备（多台时报错要求指定） |
| `--package` | 包名，缺省 `com.keke.telecomflow` |
| `--out` | 把摘要另存到文件；缺省只 stdout |
| `--dry-run` | 不执行任何 adb，只打印命令行（无设备/CI 可用） |

退出码：`0` 成功；`2` 用法错误；`3` adb/设备不可用或采集失败（**不会静默成功**）。

## 子命令与判据用途

| 子命令 | 采集内容 | 对应判据 |
|---|---|---|
| `alarm` | `dumpsys alarm` 中本包的 alarm 条目：条数、`when`（Android 17 的 `origWhen <ms>` 自动折算）、本地时间 `YYYY-MM-DD HH:MM:SS`、最近一条剩余秒数、`when_values`、相邻间隔 `gap_seconds`、每条的类型与 tag | **N9**（alarm 链不断、无重复）、**N11**（`nextAlarmAt - now >= 30 s`、无重复条目）、M2「触发链无重复无断链」 |
| `notify` | `dumpsys notification --noredact` 的**活动通知段**（到下一个顶层段落为止，不读 `Notification records` / 历史 / `Package preferences`）：按 `NotificationRecord` 分块后**只统计块首 `pkg=<包名>` 为本包的块**，输出条数与 `android.title`（其它 App 的块只在末尾给出段内总块数） | **N2**（通知开关关闭时无活动通知；开启时单条）、M2「通知与调度并行」 |
| `appwidget` | `dumpsys appwidget` 中本包 provider：`AppWidgetId`、`min=WxH`、`updatePeriodMillis` | M3「卡片与缓存同步」、`updatePeriodMillis="0"` 决策复核、PLAN §7.2 |
| `netstats` | `dumpsys netstats detail` 中本应用 UID 的 `rxBytes` / `txBytes` 合计 | **N1**（静默期零出网，UID 流量前后差作辅助证据）、N3、M2/M6 出网旁证 |
| `state` | `adb exec-out run-as <pkg> ls -1 files/datastore` 列文件名，再**逐个** `exec-out run-as <pkg> cat <file>` 取 `*.preferences_pb` → 落临时目录 → 调 `tools/pb_state.py` 输出 JSON 到 stdout（不落库） | **N3/N8/N9**（字段前后比对）、M2 持久化状态取证 |
| `crash` | `logcat -b crash -d` 中本包 `FATAL EXCEPTION` 计数与本包崩溃行 | M2/M3 稳定性、N5「不只依赖 grep FATAL」的辅助证据 |

## 使用约定

1. **netstats 需要两次运行取差**：先跑一次记录 `rx_bytes_total` / `tx_bytes_total`，执行被测动作（如开关飞行模式、等待一个周期）后再跑一次，两次相减即该时段本应用出网字节；单次绝对值只作参考。
2. **state 需要 debug / releaseLike 包**：release 包不可 `run-as`，脚本会明确报「run-as 未返回 preferences_pb」并 exit 3，不静默给空结果。
3. **alarm 的 `when` 口径**：Android 17 的 `Alarm{... origWhen <epoch_ms> ...}`（毫秒，脚本 ÷1000），旧版 `when=<epoch_ms>` 也兼容；
   `when` 列输出 `YYYY-MM-DD HH:MM:SS`（**本机本地时区**，与设备时区一致时可直接对照）与 epoch 秒、剩余秒数。
   `ELAPSED_REALTIME*` 类在部分版本打印相对时间（如 `+1h2m`），此时只统计可解析的条目；判据仍是「非空 + 与 `dumpsys alarm` 条目对应」，不追求准点（PLAN N9/N11）。
4. **state 的实现**：不用 `run-as sh -c 'for …'`（引号会被 adb 吃掉）；改成 `ls -1` 列名 + 逐文件 `exec-out cat`，
   二进制经 `exec-out` 不经 pty，不会被 CRLF 破坏；`cat` 的报错文本会走 stdout，脚本按 `cat:` 前缀/空文件跳过并提示。
5. 设备同一时刻只归一个 owner：脚本只读，但仍建议在 android-dev 完成构建/安装后再跑，避免与 `adb install` / `connectedAndroidTest` 抢 adb。

## 无设备自测（本文档附带验证方式）

```bash
bash -n tools/probe_device.sh
tools/probe_device.sh alarm --dry-run          # 打印 adb 命令行，不执行
ADB=/nonexistent/adb tools/probe_device.sh alarm   # exit 3：adb 不可用
```

> 本脚本开发者（builder-2）只做 dry-run 与参数/解析验证：用假 adb（输出固定 dumpsys 文本）跑通六个子命令的解析分支；
> 真机输出摘要由 android-dev 在设备上执行后贴回执。
