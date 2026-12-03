#!/bin/bash
# APK 体积门禁（PLAN §16.2 / 附录 B）：阈值 6 × 1024 × 1024 = 6291456 字节。
# 用法：
#   tools/check_size.sh                          # 默认 android/app/build/outputs/apk/release/TelecomFlow-v*.apk
#   tools/check_size.sh path/to/app.apk
# 退出码：0 = 未超限；1 = 超限；2 = 找不到 APK 或用法错误。
# 不依赖 apkanalyzer：有就附一段 summary，没有只提示、不影响判定。
set -euo pipefail

LIMIT=6291456
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEFAULT_APK="$(ls "$REPO_ROOT"/android/app/build/outputs/apk/release/TelecomFlow-v*.apk 2>/dev/null | head -1)"
DEFAULT_APK="${DEFAULT_APK:-$REPO_ROOT/android/app/build/outputs/apk/release/app-release.apk}"
APK="${1:-$DEFAULT_APK}"

if [ ! -f "$APK" ]; then
  echo "找不到 APK：$APK" >&2
  echo "用法：$0 [apk 路径]（缺省 ${DEFAULT_APK}）" >&2
  exit 2
fi

# BSD/macOS 与 GNU 两种 stat 口径
if SIZE="$(stat -f '%z' "$APK" 2>/dev/null)"; then
  :
elif SIZE="$(stat -c '%s' "$APK" 2>/dev/null)"; then
  :
else
  echo "无法读取文件大小：$APK" >&2
  exit 2
fi

to_mib() {
  # 字节 → 保留两位小数的 MiB（整数运算，避免依赖 bc/awk）
  local bytes="$1"
  local whole=$((bytes / 1048576))
  local rest=$(( (bytes % 1048576) * 100 / 1048576 ))
  printf '%d.%02d' "$whole" "$rest"
}

echo "APK    : $APK"
echo "大小   : $SIZE 字节（$(to_mib "$SIZE") MiB）"
echo "阈值   : $LIMIT 字节（6 MiB）"

if [ "$SIZE" -gt "$LIMIT" ]; then
  OVER=$((SIZE - LIMIT))
  echo "余量   : -$OVER 字节（$(to_mib "$OVER") MiB）"
  echo "结果   : FAIL — 超出阈值 $OVER 字节（$(to_mib "$OVER") MiB），不许发版"
  EXIT_CODE=1
else
  REMAIN=$((LIMIT - SIZE))
  echo "余量   : $REMAIN 字节（$(to_mib "$REMAIN") MiB）"
  echo "结果   : OK — 未超阈值，余量 $REMAIN 字节"
  EXIT_CODE=0
fi

if command -v apkanalyzer >/dev/null 2>&1; then
  echo "--- apkanalyzer apk summary（辅助信息）---"
  apkanalyzer apk summary "$APK" 2>/dev/null || echo "apkanalyzer 执行失败（不影响门禁判定）"
else
  echo "提示   : 未找到 apkanalyzer（可选，不影响门禁判定）"
fi

exit "$EXIT_CODE"
