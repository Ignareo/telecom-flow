#!/usr/bin/env bash
# render_preview.sh —— 把 tools/banner/home-preview.html（首页视觉稿）渲染成 README 用的竖屏预览图。
#
# 用法：
#   bash tools/banner/render_preview.sh            # 出浅色 + 深色两版
#   bash tools/banner/render_preview.sh dark       # 只写深色（两版仍会渲染，便于共用同一裁剪矩形）
#
# 产物：docs/media/preview-light.png、docs/media/preview-dark.png（1260 宽，约 2790 px 高）
#
# 为什么不用 --window-size=1260,2750 直接截：macOS 上 headless Chrome 的最小窗口宽度是 500 CSS px，
# 窗口更窄时视口会被撑到 500，截图被裁掉右侧。这里改成「3 倍像素密度渲染 + 抠出手机卡片区域」：
#   --force-device-scale-factor=3 + --window-size=500,1400  → 1500×4200 原始图
#   视觉稿在 500 px 视口下把 .app 居中（max-width 430 px），卡片横向恒为 x∈[105,1395)
#   纵向取「与舞台底色差异 > 12」的首末行；在深色图上判定，卡片投影在深色底上不可见，不会误扩
#   两版共用同一个裁剪矩形，再统一缩到 1260 宽，保证两张图尺寸一致。
set -eu

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$SCRIPT_DIR/../.." && pwd)"
SRC="$SCRIPT_DIR/home-preview.html"
OUT_DIR="$REPO/docs/media"
ONLY="${1:-}"

[ -f "$SRC" ] || { echo "缺少视觉稿：$SRC" >&2; exit 1; }

CHROME=""
for c in \
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" \
  "/Applications/Chromium.app/Contents/MacOS/Chromium" \
  "$(command -v google-chrome || true)" \
  "$(command -v chromium || true)"; do
  if [ -n "$c" ] && [ -x "$c" ]; then CHROME="$c"; break; fi
done
[ -n "$CHROME" ] || { echo "未找到 Chrome / Chromium" >&2; exit 1; }

mkdir -p "$OUT_DIR"
TMPDIR_RUN="$(mktemp -d -t preview-render)"
trap 'rm -rf "$TMPDIR_RUN"' EXIT

shot() {
  theme="$1"
  "$CHROME" --headless=new --disable-gpu --hide-scrollbars \
    --force-device-scale-factor=3 \
    --window-size=500,1400 \
    --virtual-time-budget=1500 \
    --screenshot="$TMPDIR_RUN/$theme.png" \
    "file://$SRC?theme=$theme" >/dev/null 2>&1
}

shot dark
shot light

python3 - "$TMPDIR_RUN" "$OUT_DIR" "$ONLY" <<'PY'
import os
import sys
from PIL import Image

tmpdir, out_dir, only = sys.argv[1], sys.argv[2], sys.argv[3]


def detect(im):
    w, h = im.size
    bg = im.getpixel((2, 2))
    px = im.load()
    col = w // 2
    rows = [
        y for y in range(h)
        if max(abs(px[col, y][i] - bg[i]) for i in range(3)) > 12
    ]
    if not rows:
        sys.exit("错误：没有在渲染结果里找到卡片区域")
    # 卡片在 500 px 视口里居中：max-width 430 → x 从 35 到 465 CSS px，3 倍密度即 105..1395
    return (105, rows[0], 1395, rows[-1] + 1)


dark = Image.open(os.path.join(tmpdir, "dark.png")).convert("RGB")
light = Image.open(os.path.join(tmpdir, "light.png")).convert("RGB")
if dark.size != light.size:
    sys.exit(f"错误：两版原始图尺寸不一致 {dark.size} vs {light.size}")
box = detect(dark)

for theme, im in (("light", light), ("dark", dark)):
    if only and only != theme:
        continue
    crop = im.crop(box)
    target_w = 1260
    target_h = round(crop.height * target_w / crop.width)
    out = os.path.join(out_dir, f"preview-{theme}.png")
    crop.resize((target_w, target_h), Image.LANCZOS).save(out, optimize=True)
    print(f"OK  {out}  {target_w}x{target_h}")
PY
