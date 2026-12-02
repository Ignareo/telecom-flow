#!/usr/bin/env python3
"""把 IMPLEMENTATION.md 里以 **`文件路径`** 标注的代码块抽出来，与仓库实际文件逐字节比对。

只用标准库，Python 3.9 兼容（本机 3.9.6）。
"""
import difflib
import os
import re
import sys

ROOT = sys.argv[1] if len(sys.argv) > 1 else "."
DOC = os.path.join(ROOT, "IMPLEMENTATION.md")

TARGETS = [
    "android/gradle/libs.versions.toml",
    "android/settings.gradle.kts",
    "android/build.gradle.kts",
    "android/app/build.gradle.kts",
    "android/gradle.properties",
    "android/app/proguard-rules.pro",
    ".gitignore",
    "android/app/src/main/AndroidManifest.xml",
    "android/app/src/main/java/com/keke/telecomflow/core/Consts.kt",
    "android/app/src/main/java/com/keke/telecomflow/core/TimeUtil.kt",
    "android/app/src/main/java/com/keke/telecomflow/core/AppClock.kt",
    "android/app/src/main/java/com/keke/telecomflow/core/NetworkState.kt",
    "android/app/src/main/java/com/keke/telecomflow/net/RequestBuilder.kt",
]

MARKER = re.compile(r"^\*\*`([^`]+)`\*\*\s*$")


def doc_blocks(text):
    """返回 {标注路径: 紧随其后的第一个 ``` 块内容}。同名取第一次出现。"""
    lines = text.splitlines()
    out = {}
    for i, line in enumerate(lines):
        m = MARKER.match(line.strip())
        if not m:
            continue
        path = m.group(1)
        j = i + 1
        while j < len(lines) and not lines[j].startswith("```"):
            if lines[j].strip():
                break
            j += 1
        if j >= len(lines) or not lines[j].startswith("```"):
            continue
        body = []
        k = j + 1
        while k < len(lines) and not lines[k].startswith("```"):
            body.append(lines[k])
            k += 1
        if path not in out:
            out[path] = "\n".join(body)
    return out


def main():
    with open(DOC, "r", encoding="utf-8") as fh:
        blocks = doc_blocks(fh.read())
    fails = 0
    for rel in TARGETS:
        block = blocks.get(rel)
        disk_path = os.path.join(ROOT, rel)
        if block is None:
            print("DOC_MISSING %s" % rel)
            fails += 1
            continue
        if not os.path.exists(disk_path):
            print("FILE_MISSING %s" % rel)
            fails += 1
            continue
        with open(disk_path, "r", encoding="utf-8") as fh:
            disk = fh.read()
        doc_norm = "\n".join(l.rstrip() for l in block.strip("\n").splitlines())
        disk_norm = "\n".join(l.rstrip() for l in disk.strip("\n").splitlines())
        if doc_norm == disk_norm:
            print("IDENTICAL %s" % rel)
            continue
        fails += 1
        print("DIFF %s" % rel)
        for line in difflib.unified_diff(
            doc_norm.splitlines(), disk_norm.splitlines(),
            fromfile="IMPLEMENTATION.md:" + rel, tofile=rel, lineterm="", n=1,
        ):
            print("  " + line)
    print("SUMMARY diff_or_missing=%d targets=%d" % (fails, len(TARGETS)))
    return 0 if fails == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
