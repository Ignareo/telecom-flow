#!/usr/bin/env python3
"""解析 DataStore Preferences 的 .preferences_pb，输出 JSON。

纯标准库，Python 3.9 兼容（不使用 match / X | None / tomllib）。
用法：
    python3 tools/pb_state.py <文件或目录>
    python3 tools/pb_state.py /tmp --file schedule
    python3 tools/pb_state.py /tmp --field lastAttemptAt
"""

import base64
import json
import os
import struct
import sys

WIRE_VARINT = 0
WIRE_FIXED64 = 1
WIRE_LEN = 2
WIRE_FIXED32 = 5

VALUE_BOOL = 1
VALUE_FLOAT = 2
VALUE_INT32 = 3
VALUE_INT64 = 4
VALUE_STRING = 5
VALUE_STRING_SET = 6
VALUE_DOUBLE = 7
VALUE_BYTES = 8

SUFFIX = ".preferences_pb"


def read_varint(buf, pos):
    result = 0
    shift = 0
    while True:
        if pos >= len(buf):
            raise ValueError("varint 越界")
        byte = buf[pos]
        pos += 1
        result |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return result, pos
        shift += 7
        if shift > 70:
            raise ValueError("varint 过长")


def as_signed(value, bits):
    if value >= 1 << (bits - 1):
        return value - (1 << bits)
    return value


def read_fields(buf):
    """解析一段 protobuf 字节流，返回 [(field_no, wire_type, raw)]。"""
    fields = []
    pos = 0
    while pos < len(buf):
        key, pos = read_varint(buf, pos)
        field_no = key >> 3
        wire = key & 0x07
        if wire == WIRE_VARINT:
            value, pos = read_varint(buf, pos)
        elif wire == WIRE_FIXED64:
            value = buf[pos:pos + 8]
            pos += 8
        elif wire == WIRE_LEN:
            length, pos = read_varint(buf, pos)
            value = buf[pos:pos + length]
            pos += length
        elif wire == WIRE_FIXED32:
            value = buf[pos:pos + 4]
            pos += 4
        else:
            raise ValueError("不支持的 wire type: %d" % wire)
        fields.append((field_no, wire, value))
    return fields


def decode_value(buf):
    """PreferencesProto.Value 的 oneof 解析。"""
    for field_no, wire, raw in read_fields(buf):
        if field_no == VALUE_BOOL and wire == WIRE_VARINT:
            return bool(raw)
        if field_no == VALUE_FLOAT and wire == WIRE_FIXED32:
            return struct.unpack("<f", raw)[0]
        if field_no == VALUE_INT32 and wire == WIRE_VARINT:
            return as_signed(raw, 32)
        if field_no == VALUE_INT64 and wire == WIRE_VARINT:
            return as_signed(raw, 64)
        if field_no == VALUE_STRING and wire == WIRE_LEN:
            return raw.decode("utf-8", "replace")
        if field_no == VALUE_STRING_SET and wire == WIRE_LEN:
            return [item.decode("utf-8", "replace") for no, w, item in read_fields(raw) if no == 1 and w == WIRE_LEN]
        if field_no == VALUE_DOUBLE and wire == WIRE_FIXED64:
            return struct.unpack("<d", raw)[0]
        if field_no == VALUE_BYTES and wire == WIRE_LEN:
            return base64.b64encode(raw).decode("ascii")
    return None


def is_entry(buf):
    """判断一段字节流是否是 PreferenceMap 的 entry（key + Value）。"""
    try:
        fields = read_fields(buf)
    except ValueError:
        return False
    if len(fields) < 2:
        return False
    has_key = any(no == 1 and w == WIRE_LEN for no, w, _ in fields)
    has_value = any(no == 2 and w == WIRE_LEN for no, w, _ in fields)
    return has_key and has_value


def parse_preference_map(buf):
    result = {}
    for field_no, wire, raw in read_fields(buf):
        if field_no != 1 or wire != WIRE_LEN:
            continue
        if not is_entry(raw):
            continue
        key = None
        value = None
        for no, w, sub in read_fields(raw):
            if no == 1 and w == WIRE_LEN:
                key = sub.decode("utf-8", "replace")
            elif no == 2 and w == WIRE_LEN:
                value = decode_value(sub)
        if key is not None:
            result[key] = value
    return result


def load_file(path):
    with open(path, "rb") as handle:
        data = handle.read()
    if not data:
        return {}
    fields = read_fields(data)
    only_entries = all(no == 1 and w == WIRE_LEN for no, w, _ in fields)
    if only_entries and all(is_entry(raw) for _, _, raw in fields):
        return parse_preference_map(data)
    # 兼容外层多包一层的写出方式：{ 1: PreferenceMap }
    if len(fields) == 1 and fields[0][1] == WIRE_LEN and not is_entry(fields[0][2]):
        return parse_preference_map(fields[0][2])
    return parse_preference_map(data)


def collect_paths(target):
    if os.path.isdir(target):
        names = sorted(os.listdir(target))
        return [os.path.join(target, name) for name in names if name.endswith(SUFFIX)]
    return [target]


def main(argv):
    target = None
    only_file = None
    only_field = None
    index = 1
    while index < len(argv):
        arg = argv[index]
        if arg == "--file":
            index += 1
            if index >= len(argv):
                print("--file 需要一个值", file=sys.stderr)
                return 2
            only_file = argv[index]
        elif arg == "--field":
            index += 1
            if index >= len(argv):
                print("--field 需要一个值", file=sys.stderr)
                return 2
            only_field = argv[index]
        elif arg in ("-h", "--help"):
            print(__doc__.strip())
            return 0
        else:
            target = arg
        index += 1

    if target is None:
        print("用法: python3 tools/pb_state.py <文件或目录> [--file NAME] [--field KEY]", file=sys.stderr)
        return 2

    output = {}
    for path in collect_paths(target):
        name = os.path.basename(path)
        if name.endswith(SUFFIX):
            name = name[: -len(SUFFIX)]
        if only_file is not None and name != only_file:
            continue
        try:
            output[name] = load_file(path)
        except (ValueError, OSError) as error:
            output[name] = {"_error": str(error)}

    if only_field is not None:
        for name in sorted(output):
            values = output[name]
            if isinstance(values, dict) and only_field in values:
                print("%s.%s = %s" % (name, only_field, json.dumps(values[only_field], ensure_ascii=False)))
        return 0

    print(json.dumps(output, ensure_ascii=False, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
