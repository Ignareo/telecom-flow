#!/bin/bash
# 独立验收复跑脚本（M0-A / commit d238df7）
#
# 用法：bash docs/review/stage-a-20261202/verify.sh [commit]
# 说明：全程在 git archive 快照上跑，绝不就地处当前工作树构建——
#       并发实施期间工作树里有未跟踪文件，就地构建会把它们编进产物（本次验收踩过）。
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
COMMIT="${1:-d238df7}"
TC=$ANDROID_TOOLCHAIN_HOME
SNAP="$REPO/docs/review/stage-a-20261202/verify/$COMMIT"
OUT="$REPO/docs/review/stage-a-20261202/evidence"

# shellcheck source=/dev/null
source "$TC/env.sh"

mkdir -p "$SNAP" "$OUT"
git -C "$REPO" archive "$COMMIT" | tar -x -C "$SNAP"

echo "== 1) 冷构建 =="
"$TC/gw" "$SNAP/android" :app:assembleDebug --rerun-tasks

echo "== 2) 两个单测 =="
"$TC/gw" "$SNAP/android" :app:testDebugUnitTest --rerun \
    --tests "com.keke.telecomflow.core.ShiftTest" \
    --tests "com.keke.telecomflow.core.TimestampTest"

echo "== 3) 产物事实 =="
APK="$SNAP/android/app/build/outputs/apk/debug/app-debug.apk"
echo "APK=$APK BYTES=$(stat -f '%z' "$APK")"
shasum -a 256 "$APK"
grep -h -o '<testsuite [^>]*' "$SNAP"/android/app/build/test-results/testDebugUnitTest/*.xml

echo "== 4) 文档 vs 代码逐字节比对 =="
python3 "$REPO/docs/review/stage-a-20261202/verify/extract_compare.py" "$SNAP"

echo "== 5) 反向断言 =="
git -C "$REPO" diff --quiet 6a2749b "$COMMIT" -- PLAN.md && echo "PLAN.md 未改"
git -C "$REPO" ls-files | grep -Ei 'local\.properties|\.env$|token_v2|\.DS_Store|\.jks' && echo "!! 敏感文件入库" || echo "无敏感文件入库"
for p in AGP_VERSION KOTLIN_VERSION SERIALIZATION_VERSION COMPOSE_BOM_VERSION \
         ANDROIDX_VERSION GLANCE_VERSION WORKMANAGER_VERSION DATASTORE_VERSION; do
    echo "[$p] hits=$(git -C "$REPO" grep -c "\[$p\]" -- . || true)"
done

echo "== 完：快照保留在 $SNAP（不需要时 rm -rf 该目录，别提交 build 产物）=="
