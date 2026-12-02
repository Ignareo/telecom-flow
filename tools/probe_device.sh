#!/bin/bash
# 真机只读取证：一条命令拿到 M2/M3 验收要的 dumpsys 事实（不安装、不启动、不改设备状态）。
#
# 用法：
#   tools/probe_device.sh <alarm|notify|appwidget|netstats|state|crash> [选项]
#   tools/probe_device.sh alarm --serial *********20021M        # 只读采集 alarm 条目
#   tools/probe_device.sh notify --package com.keke.telecomflow --out /tmp/notify.txt
#   tools/probe_device.sh state --out /tmp/state.json           # run-as + pb_state.py 转 JSON
#   tools/probe_device.sh crash --dry-run                       # 只打印将执行的 adb 命令
#
# 选项：
#   --serial <serial>   设备序列号；缺省读 ANDROID_SERIAL，再缺省自动取唯一在线设备
#   --package <pkg>     App 包名；缺省 com.keke.telecomflow
#   --out <file>        把摘要另存到文件（缺省只 stdout）
#   --dry-run           不执行任何 adb，只打印命令行
#   -h, --help          帮助
#
# 退出码：0 成功；2 用法错误；3 adb/设备不可用或采集失败（不静默成功）。
set -euo pipefail

PROG="$(basename "$0")"
ADB="${ADB:-adb}"
PKG="com.keke.telecomflow"
SERIAL="${ANDROID_SERIAL:-}"
OUT=""
DRY_RUN=0
CMD=""

usage() {
  cat <<'USAGE'
用法: probe_device.sh <子命令> [--serial S] [--package PKG] [--out FILE] [--dry-run]

子命令（全部只读）：
  alarm       dumpsys alarm 中本包条目：数量 / when / 最近一条距现在秒数 / 间隔
  notify      dumpsys notification --noredact 的「活动通知」段：本包条目数 + 标题/通道
  appwidget   dumpsys appwidget 中本包 provider：id / 尺寸 / updatePeriodMillis
  netstats    dumpsys netstats detail 中本应用 UID 的 rx/tx 字节（两次运行取差值）
  state       run-as 取 files/datastore/*.preferences_pb，经 pb_state.py 转 JSON 到 stdout
  crash       logcat -b crash -d 中本包 FATAL 计数

示例：
  probe_device.sh alarm --serial *********20021M
  probe_device.sh state --out /tmp/state.json
  probe_device.sh appwidget --dry-run
USAGE
}

while [ $# -gt 0 ]; do
  case "$1" in
    alarm|notify|appwidget|netstats|state|crash)
      CMD="$1" ;;
    --serial)
      [ $# -ge 2 ] || { echo "--serial 需要一个值" >&2; exit 2; }
      SERIAL="$2"; shift ;;
    --package)
      [ $# -ge 2 ] || { echo "--package 需要一个值" >&2; exit 2; }
      PKG="$2"; shift ;;
    --out)
      [ $# -ge 2 ] || { echo "--out 需要一个值" >&2; exit 2; }
      OUT="$2"; shift ;;
    --dry-run) DRY_RUN=1 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "未知参数：$1" >&2; usage >&2; exit 2 ;;
  esac
  shift
done

if [ -z "$CMD" ]; then
  echo "缺少子命令" >&2
  usage >&2
  exit 2
fi

# ---------------------------------------------------------------- 公共
show_cmd() {
  # 把 adb 调用原样打印（便于人工复制）；--dry-run 只走到这里。
  # 不用 printf %q：它会把 UTF-8 转义成 $'...'，人工复制时不可读。
  local first=1
  printf '  '
  for arg in "$@"; do
    if [ "$first" -eq 1 ]; then
      printf '%s' "$arg"
      first=0
    elif [ -z "$arg" ] || [[ "$arg" == *" "* ]] || [[ "$arg" == *"\""* ]]; then
      printf " '%s'" "$arg"
    else
      printf ' %s' "$arg"
    fi
  done
  printf '\n'
}

adb_cmd() {
  # 统一入口：dry-run 打印，否则真的执行（stdout 由调用方接走）
  if [ "$DRY_RUN" -eq 1 ]; then
    show_cmd "$ADB" -s "${SERIAL:-<serial>}" "$@"
    return 0
  fi
  "$ADB" -s "$SERIAL" "$@"
}

resolve_device() {
  [ "$DRY_RUN" -eq 1 ] && return 0
  if ! command -v "$ADB" >/dev/null 2>&1; then
    echo "adb 不可用：${ADB}（可用 ADB=/path/to/adb 指定）" >&2
    exit 3
  fi
  if [ -z "$SERIAL" ]; then
    local list count
    # adb 自身失败时不要让 set -e 直接退出，走下面统一的「0 台设备」提示
    list="$( { "$ADB" devices 2>/dev/null || true; } | awk 'NR>1 && $2=="device" {print $1}' )"
    count="$(printf '%s\n' "$list" | sed '/^$/d' | wc -l | tr -d ' ')"
    if [ "$count" -eq 0 ]; then
      echo "未检测到在线设备（adb devices 无 device 状态），无法采集" >&2
      exit 3
    fi
    if [ "$count" -gt 1 ]; then
      echo "检测到 $count 台设备，请用 --serial 指定：" >&2
      printf '%s\n' "$list" >&2
      exit 3
    fi
    SERIAL="$list"
  fi
  local state
  if ! state="$("$ADB" -s "$SERIAL" get-state 2>/dev/null)"; then
    echo "设备 $SERIAL 不可用（get-state 失败）" >&2
    exit 3
  fi
  if [ "$state" != "device" ]; then
    echo "设备 $SERIAL 状态为 $state（需 device）" >&2
    exit 3
  fi
}

# ---------------------------------------------------------------- 各子命令
run_alarm() {
  local dump
  dump="$(mktemp)"
  trap 'rm -f "${dump:-}"' RETURN
  if [ "$DRY_RUN" -eq 1 ]; then
    adb_cmd shell dumpsys alarm
    show_cmd python3 -c "解析 alarm：本包条目数 / when(本地时间) / 最近一条余秒 / 间隔"
    return 0
  fi
  adb_cmd shell dumpsys alarm > "$dump"
  PROBE_PKG="$PKG" python3 - "$dump" <<'PY_ALARM'
import os
import re
import sys
import time

pkg = os.environ["PROBE_PKG"]
lines = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()
TYPE_BY_CODE = {0: "RTC_WAKEUP", 1: "RTC", 2: "ELAPSED_REALTIME_WAKEUP", 3: "ELAPSED_REALTIME"}
entries = []


def parse_when(text):
    """Android 17 用 `origWhen <epoch_ms>`；旧版用 `when=<epoch_ms>`；兜底 `when <n>`。"""
    for pattern in (r"origWhen[= ](\d{9,})", r"when[= ](\d{9,})", r"whenElapsed[= ](\d{9,})"):
        match = re.search(pattern, text)
        if match:
            value = int(match.group(1))
            if value > 10 ** 12:      # 毫秒 → 秒
                value //= 1000
            return value
    return None


def flush(block):
    if not block:
        return
    text = "\n".join(block)
    if pkg not in text:
        return
    when = parse_when(text)
    alarm_type = None
    match = re.search(r"\btype[= ](\d)\b", text)
    if match:
        alarm_type = TYPE_BY_CODE.get(int(match.group(1)))
    if alarm_type is None:
        match = re.search(r"(RTC_WAKEUP|ELAPSED_REALTIME_WAKEUP|RTC|ELAPSED_REALTIME)", text)
        if match:
            alarm_type = match.group(1)
    tag = ""
    for item in block:
        if item.strip().startswith("tag="):
            tag = item.strip()
            break
    if not tag:
        match = re.search(r"tag=(\S+)", text)
        if match:
            tag = match.group(1).rstrip("}")
    entries.append((when, alarm_type, tag))


block = []
for line in lines:
    if re.search(r"Alarm\{", line):
        flush(block)
        block = [line]
    elif block:
        block.append(line)
flush(block)

now = int(time.time())
whens = sorted(when for when, _, _ in entries if when)
print("package:", pkg)
print("alarm_count:", len(entries))
if whens:
    earliest = whens[0]
    print("earliest_when:", earliest)
    print("earliest_when_local:", time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(earliest)))
    print("earliest_in_seconds:", earliest - now)
    print("when_values:", ",".join(str(value) for value in whens))
    if len(whens) > 1:
        gaps = [whens[index + 1] - whens[index] for index in range(len(whens) - 1)]
        print("gap_seconds:", ",".join(str(gap) for gap in gaps))
else:
    print("earliest_when: -")
    print("earliest_when_local: -")
    print("earliest_in_seconds: -")
print("--- entries (when_local / epoch / seconds_left / type / tag) ---")
for when, alarm_type, tag in entries:
    if when:
        local = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(when))
        print("%s\t%d\t%d\t%s\t%s" % (local, when, when - now, alarm_type or "-", tag or "-"))
    else:
        print("-\t-\t-\t%s\t%s" % (alarm_type or "-", tag or "-"))
PY_ALARM
}

run_notify() {
  local dump
  dump="$(mktemp)"
  trap 'rm -f "${dump:-}"' RETURN
  if [ "$DRY_RUN" -eq 1 ]; then
    adb_cmd shell dumpsys notification --noredact
    show_cmd python3 -c "解析通知：仅活动通知段，且只统计本包 NotificationRecord"
    return 0
  fi
  adb_cmd shell dumpsys notification --noredact > "$dump"
  PROBE_PKG="$PKG" python3 - "$dump" <<'PY_NOTIFY'
import os
import re
import sys

pkg = os.environ["PROBE_PKG"]
lines = open(sys.argv[1], encoding="utf-8", errors="replace").read().splitlines()

start = None
for index, line in enumerate(lines):
    if re.match(r"\s*(Current )?Notification List:\s*$", line):
        start = index
        break

print("package:", pkg)
if start is None:
    print("active_count: 0")
    print("note: 未找到「Notification List:」段（无活动通知或 ROM 段名不同）")
    sys.exit(0)

section = []
for line in lines[start + 1:]:
    # 顶层段落标题（无缩进、以冒号结尾）即视为活动通知段结束
    if re.match(r"^[A-Za-z][^:]*:\s*$", line):
        break
    section.append(line)

# 按 NotificationRecord 分块，只保留本包的块（避免把别的 App 的标题算进来）
blocks = []
current = []
for line in section:
    if "NotificationRecord(" in line and current:
        blocks.append(current)
        current = [line]
    elif current:
        current.append(line)
    elif "NotificationRecord(" in line:
        current = [line]
if current:
    blocks.append(current)

# 只认块首行的 pkg=<包名>；别的 App 的标题/正文里出现我们的包名不算
mine = [block for block in blocks if ("pkg=" + pkg) in block[0]]
print("active_count:", len(mine))
print("--- 活动通知条目（本包）---")
for block in mine:
    head = re.sub(r"\s+", " ", block[0]).strip()
    print(head[:200])
    for line in block[1:]:
        if "android.title=" in line:
            title = re.sub(r"\s+", " ", line).strip()
            print("    " + title)
print("--- 段内总块数（含其它 App）:", len(blocks), "---")
PY_NOTIFY
}

run_appwidget() {
  local dump
  dump="$(mktemp)"
  trap 'rm -f "${dump:-}"' RETURN
  if [ "$DRY_RUN" -eq 1 ]; then
    adb_cmd shell dumpsys appwidget
    show_cmd python3 -c "解析 appwidget：本包 provider 的 id / 尺寸 / updatePeriodMillis"
    return 0
  fi
  adb_cmd shell dumpsys appwidget > "$dump"
  python3 -c '
import re
import sys

pkg = sys.argv[1]
lines = open(sys.argv[2], encoding="utf-8", errors="replace").read().splitlines()
hits = []
for index, line in enumerate(lines):
    if pkg in line:
        hits.extend(lines[max(0, index - 3):index + 4])
hits = [line.rstrip() for line in hits]
seen = set()
ordered = []
for line in hits:
    if line in seen:
        continue
    seen.add(line)
    ordered.append(line)
print("package:", pkg)
print("line_count:", len(ordered))
print("updatePeriodMillis:", ",".join(sorted(set(re.findall(r"updatePeriodMillis=(\d+)", "\n".join(ordered))))))
print("appWidgetIds:", ",".join(sorted(set(re.findall(r"(?:appWidgetId|AppWidgetId)[= :]?(\d+)", "\n".join(ordered))))))
print("sizes:", ",".join(sorted(set(re.findall(r"min=(\d+x\d+)", "\n".join(ordered))))))
print("--- 匹配行 ---")
for line in ordered[:40]:
    print(line)
' "$PKG" "$dump"
}

run_netstats() {
  local dump uid
  dump="$(mktemp)"
  trap 'rm -f "${dump:-}"' RETURN
  if [ "$DRY_RUN" -eq 1 ]; then
    show_cmd "$ADB" -s "${SERIAL:-<serial>}" shell dumpsys package "$PKG" "\|" grep -m1 userId
    adb_cmd shell dumpsys netstats detail
    show_cmd python3 -c "按 UID 汇总 rx/tx 字节（两次运行取差值）"
    return 0
  fi
  uid="$( { adb_cmd shell dumpsys package "$PKG" || true; } | sed -n "s/.*userId=\([0-9][0-9]*\).*/\1/p" | head -1 )"
  if [ -z "$uid" ]; then
    echo "取不到 $PKG 的 UID（应用未安装？）" >&2
    exit 3
  fi
  adb_cmd shell dumpsys netstats detail > "$dump"
  python3 -c '
import re
import sys

uid = sys.argv[1]
text = open(sys.argv[2], encoding="utf-8", errors="replace").read()
rx = 0
tx = 0
matched = 0
for line in text.splitlines():
    if ("uid=%s " % uid) not in line and ("uid=%s," % uid) not in line:
        continue
    matched += 1
    match = re.search(r"rxBytes=(\d+)", line)
    if match:
        rx += int(match.group(1))
    match = re.search(r"txBytes=(\d+)", line)
    if match:
        tx += int(match.group(1))
print("uid:", uid)
print("netstats_lines:", matched)
print("rx_bytes_total:", rx)
print("tx_bytes_total:", tx)
print("用法: 连续跑两次取 rx/tx 差值 = 该时段本应用出网字节；仅辅助证据")
' "$uid" "$dump"
}

run_crash() {
  local dump
  dump="$(mktemp)"
  trap 'rm -f "${dump:-}"' RETURN
  if [ "$DRY_RUN" -eq 1 ]; then
    adb_cmd logcat -b crash -d
    show_cmd python3 -c "统计本包 FATAL 行数"
    return 0
  fi
  adb_cmd logcat -b crash -d > "$dump"
  python3 -c '
import sys

pkg = sys.argv[1]
lines = open(sys.argv[2], encoding="utf-8", errors="replace").read().splitlines()
fatal = [line for line in lines if "FATAL EXCEPTION" in line]
mine = [line for line in lines if pkg in line]
print("package:", pkg)
print("crash_buffer_lines:", len(lines))
print("fatal_count:", len(fatal))
print("package_hit_count:", len(mine))
print("--- 本包崩溃行（最多 20 条）---")
for line in mine[-20:]:
    print(line.rstrip())
' "$PKG" "$dump"
}

run_state() {
  local tmpdir listing path name
  tmpdir="$(mktemp -d)"
  trap 'rm -rf "${tmpdir:-}"' RETURN
  if [ "$DRY_RUN" -eq 1 ]; then
    show_cmd "$ADB" -s "${SERIAL:-<serial>}" exec-out run-as "$PKG" ls files/datastore
    show_cmd "$ADB" -s "${SERIAL:-<serial>}" exec-out run-as "$PKG" cat "files/datastore/<name>.preferences_pb"
    show_cmd python3 tools/pb_state.py "<临时目录>"
    echo "  # 注：release 包不可 run-as；需 debug 或 releaseLike 变体"
    return 0
  fi
  # exec-out 不经过 pty，二进制不会被 CRLF 破坏；逐个文件 cat，避免 sh -c 引号被 adb 吞掉
  # ls -1 输出「一行一个文件名」；默认 ls 会多列，名字之间是空格，不能直接当路径
  listing="$( { "$ADB" -s "$SERIAL" exec-out run-as "$PKG" ls -1 files/datastore 2>/dev/null || true; } )"
  if [ -z "$listing" ]; then
    echo "run-as 取不到 files/datastore（应用未装 debug/releaseLike，或该包无 DataStore）" >&2
    exit 3
  fi
  local found=0
  while IFS= read -r name; do
    case "$name" in
      *.preferences_pb) ;;
      *) continue ;;
    esac
    path="files/datastore/$name"
    if ! "$ADB" -s "$SERIAL" exec-out run-as "$PKG" cat "$path" > "$tmpdir/$name" 2>/dev/null; then
      echo "读取失败：$path" >&2
      rm -f "$tmpdir/$name"
      continue
    fi
    # 防御：run-as/cat 的报错文本会走 stdout，不能当 pb 内容
    if [ ! -s "$tmpdir/$name" ] || [ "$(head -c 4 "$tmpdir/$name")" = "cat:" ]; then
      echo "跳过（不存在或读取报错）：$path" >&2
      rm -f "$tmpdir/$name"
      continue
    fi
    found=$((found + 1))
  done <<< "$listing"
  if [ "$found" -eq 0 ]; then
    echo "没有取到任何 preferences_pb 文件" >&2
    exit 3
  fi
  echo "files: $found"
  PY="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/pb_state.py"
  python3 "$PY" "$tmpdir"
}

# ---------------------------------------------------------------- 入口
main() {
  resolve_device
  if [ "$DRY_RUN" -eq 1 ]; then
    echo "# dry-run：不执行任何 adb；serial=${SERIAL:-<serial>} package=$PKG"
  fi
  case "$CMD" in
    alarm) run_alarm ;;
    notify) run_notify ;;
    appwidget) run_appwidget ;;
    netstats) run_netstats ;;
    state) run_state ;;
    crash) run_crash ;;
    *) echo "未知子命令：$CMD" >&2; exit 2 ;;
  esac
}

if [ -n "$OUT" ] && [ "$DRY_RUN" -eq 0 ]; then
  main | tee "$OUT"
else
  main
fi
