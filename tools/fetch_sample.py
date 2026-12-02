#!/usr/bin/env python3
"""查询接口取真实响应 → 脱敏落 fixtures/qryImportantData.sample.json → 派生 missing.json。

用法：
    python3 tools/fetch_sample.py                 # 读 token_v2.json，联网取真实响应
    python3 tools/fetch_sample.py --dry-run       # 不联网，只打印脱敏后的请求体
    python3 tools/fetch_sample.py --from-raw raw.json          # 离线：把已有原始响应脱敏落盘
    python3 tools/fetch_sample.py --derive-missing-only        # 只从 sample.json 重新派生 missing.json

脱敏规则（PLAN.md §16.3、附录 C）：手机号、token、姓名、任何账号标识替换为占位符，
落盘前再断言一次「fixtures 里不含 11 位手机号」，命中则拒绝写文件。
纯标准库，Python 3.9 兼容。
"""

import argparse
import gzip
import json
import os
import re
import sys
import tempfile
import urllib.error
import urllib.request
import ssl
from datetime import datetime, timedelta, timezone

# ---------------------------------------------------------------- 常量（唯一出处）
CN_ZONE = timezone(timedelta(hours=8))
QUERY_URL = "https://appfuwu.189.cn:9021/query/qryImportantData"
QUERY_CODE = "userFluxPackage"
DEFAULT_CLIENT_TYPE = "#12.2.0#channel50#iPhone 14 Pro#"
DEFAULT_USER_AGENT = "P216010901"
DEFAULT_SOURCE = "110003"
DEFAULT_SOURCE_PASSWORD = "Sid98s"
DEFAULT_SHOP_ID = "20002"
DEFAULT_TIMEOUT_SEC = 20

TOOLS_DIR = os.path.dirname(os.path.abspath(__file__))
TOKEN_PATH = os.path.join(TOOLS_DIR, "token_v2.json")
FIXTURES_DIR = os.path.join(TOOLS_DIR, "fixtures")
SAMPLE_PATH = os.path.join(FIXTURES_DIR, "qryImportantData.sample.json")
MISSING_PATH = os.path.join(FIXTURES_DIR, "qryImportantData.missing.json")

# PHONE_RE：有边界，识别真正的独立号码（不会被 CDN 图片名里的长数字串误伤）
# LEGACY_PHONE_RE：与验收用的 grep 同一口径（无边界），用于最后一道「抓不到就算失败」的兜底
PHONE_RE = re.compile(r"(?<![0-9])1[3-9][0-9]{9}(?![0-9])")
LEGACY_PHONE_RE = re.compile(r"1[3-9][0-9]{9}")
# 半掩码号码（前 3 后 4 可见）：与真号同口径替换，避免「部分掩码」被当成已脱敏放过
HALF_MASK_PHONE_RE = re.compile(r"(?<![0-9])1[3-9][0-9]\*{4}[0-9]{4}(?![0-9])")
# 运营商中文播报尾号（如「尊敬的尾号…用户」）：保留句式，只把尾号换占位符
TAIL_SPOKEN_RE = re.compile(r"尾号[零一二三四五六七八九十]{2,6}用户")
HEX_LIKE_RE = re.compile(r"^[0-9a-fA-F]{24,}$")
B64_LIKE_RE = re.compile(r"^[A-Za-z0-9+/]{32,}={0,2}$")

# 缺节点 fixture 要删掉的「必填数据节点」（N10：缺节点 → null，不得写 0）
REQUIRED_NODES = (
    ("flowInfo", "commonFlow"),
    ("flowInfo", "totalAmount"),
    ("voiceInfo", "voiceDataInfo"),
    ("balanceInfo", "indexBalanceDataInfo"),
    ("smsInfo",),
)

# 一律占位符化的键名（小写比较）
SENSITIVE_KEYS = {
    "token": "<TOKEN>",
    "phonenum": "<PHONE>",
    "phone": "<PHONE>",
    "account": "<ACCOUNT>",
    "userloginname": "<ACCOUNT>",
    "username": "<NAME>",
    "custname": "<NAME>",
    "customername": "<NAME>",
    "name": "<NAME>",
    "ownername": "<NAME>",
    "sharephonenum": "<PHONE>",
    "broadaccount": "<ACCOUNT>",
    "broadtoken": "<TOKEN>",
    "idcard": "<ID>",
    "idno": "<ID>",
    "servicenumber": "<ACCOUNT>",
    "loginname": "<ACCOUNT>",
    "deviceuid": "<DEVICE_ID>",
    "androidid": "<DEVICE_ID>",
    "openid": "<OPEN_ID>",
    "userid": "<USER_ID>",
    "tokenid": "<TOKEN>",
}

EXIT_OK = 0
EXIT_UNEXPECTED = 1
EXIT_USAGE = 2
EXIT_NETWORK = 3
EXIT_TOKEN_INVALID = 4
EXIT_SERVER_ERROR = 5
EXIT_BAD_RESPONSE = 6


# ---------------------------------------------------------------- 小工具
def shift(text, delta=2):
    return "".join(chr((ord(char) + delta) & 0xFFFF) for char in text)


def now_cn():
    return datetime.now(CN_ZONE)


def mask_phone(phone):
    if len(phone) != 11:
        return phone[:3] + "****"
    return phone[:3] + "****" + phone[7:]


# ---------------------------------------------------------------- token 读取
def load_token(path):
    with open(path, "r", encoding="utf-8") as handle:
        payload = json.load(handle)
    if not isinstance(payload, dict):
        raise ValueError("token_v2.json 顶层不是对象")
    if payload.get("v") != 2:
        raise ValueError("payload 版本不支持（v=%r，期望 2）" % payload.get("v"))
    for key in ("phone", "token", "provinceCode", "cityCode", "at"):
        if not payload.get(key):
            raise ValueError("token_v2.json 缺少必填字段 %s" % key)
    return payload


def build_query_body(payload):
    consts = payload.get("consts") or {}
    phone = payload["phone"]
    timestamp = now_cn().strftime("%Y%m%d%H%M00")
    shop_id = consts.get("shopId") or DEFAULT_SHOP_ID
    body = {
        "content": {
            "fieldData": {
                "provinceCode": payload["provinceCode"],
                "cityCode": payload["cityCode"],
                "shopId": shop_id,
                "isChinatelecom": "0",
                "account": shift(phone),
            },
            "attach": "test",
        },
        "headerInfos": {
            "code": QUERY_CODE,
            "clientType": payload.get("clientType") or DEFAULT_CLIENT_TYPE,
            "timestamp": timestamp,
            "shopId": shop_id,
            "source": consts.get("source") or DEFAULT_SOURCE,
            "sourcePassword": consts.get("sourcePassword") or DEFAULT_SOURCE_PASSWORD,
            "userLoginName": shift(phone),
            "token": payload["token"],
        },
    }
    return body


def redact_request(body, phone):
    body["content"]["fieldData"]["account"] = mask_phone(phone) + "（凯撒+2 前值已打码）"
    body["headerInfos"]["userLoginName"] = mask_phone(phone) + "（凯撒+2 前值已打码）"
    body["headerInfos"]["token"] = "<hidden: token>"
    return body


# ---------------------------------------------------------------- 网络
def build_ssl_context():
    context = ssl.create_default_context()
    try:
        context.set_ciphers("DEFAULT:@SECLEVEL=1")
    except ssl.SSLError:
        pass
    return context


def post_json(url, body, user_agent, timeout):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {
        "Accept": "application/json",
        "Content-Type": "application/json; charset=UTF-8",
        "user-agent": user_agent,
    }
    request = urllib.request.Request(url, data=data, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(request, timeout=timeout, context=build_ssl_context()) as response:
            return response.getcode(), _decode(response.read(), response.headers.get("Content-Encoding"))
    except urllib.error.HTTPError as error:
        return error.code, _decode(error.read(), error.headers.get("Content-Encoding"))


def _decode(raw, encoding):
    if encoding == "gzip":
        raw = gzip.decompress(raw)
    return raw.decode("utf-8", "replace")


# ---------------------------------------------------------------- 脱敏
def sanitize(node, counters):
    """递归脱敏：先按键名替换，再按值形态兜底。"""
    if isinstance(node, dict):
        result = {}
        for key, value in node.items():
            placeholder = SENSITIVE_KEYS.get(key.lower())
            if placeholder is not None and value not in (None, "", [], {}):
                result[key] = placeholder
                counters[placeholder] = counters.get(placeholder, 0) + 1
                continue
            result[key] = sanitize(value, counters)
        return result
    if isinstance(node, list):
        return [sanitize(item, counters) for item in node]
    if isinstance(node, str):
        if PHONE_RE.fullmatch(node.strip()):
            counters["<PHONE>"] = counters.get("<PHONE>", 0) + 1
            return "<PHONE>"
        if PHONE_RE.search(node):
            # 自由文本/URL 里夹带真实号码：只换掉号码本身，保留其余结构
            matched = len(PHONE_RE.findall(node))
            counters["<PHONE>"] = counters.get("<PHONE>", 0) + matched
            node = PHONE_RE.sub("<PHONE>", node)
        if HALF_MASK_PHONE_RE.search(node):
            # 半掩码仍泄露前 3 后 4 位，按真实号码整段替换
            matched = len(HALF_MASK_PHONE_RE.findall(node))
            counters["<PHONE>"] = counters.get("<PHONE>", 0) + matched
            node = HALF_MASK_PHONE_RE.sub("<PHONE>", node)
        if TAIL_SPOKEN_RE.search(node):
            # 中文尾号播报整体占位，保留可读句式
            matched = len(TAIL_SPOKEN_RE.findall(node))
            counters["<TAIL>"] = counters.get("<TAIL>", 0) + matched
            node = TAIL_SPOKEN_RE.sub("尾号<TAIL>用户", node)
        # 兜底：与验收 grep 同口径再扫一遍，把长数字串里的「号码形态子串」也打掉，
        # 保证 fixtures 手机号正则命中数恒为 0（<NUM> 保留原串位置信息）
        while LEGACY_PHONE_RE.search(node):
            counters["<NUM>"] = counters.get("<NUM>", 0) + 1
            node = LEGACY_PHONE_RE.sub("<NUM>", node, count=1)
        if HEX_LIKE_RE.match(node) or (B64_LIKE_RE.match(node) and len(node) >= 32):
            counters["<TOKEN>"] = counters.get("<TOKEN>", 0) + 1
            return "<TOKEN>"
        return node
    return node


def find_phone_leaks(node, path="", leaks=None):
    """返回命中 11 位手机号正则的路径列表（负向断言用）。"""
    if leaks is None:
        leaks = []
    if isinstance(node, dict):
        for key, value in node.items():
            find_phone_leaks(value, path + "." + str(key), leaks)
    elif isinstance(node, list):
        for index, item in enumerate(node):
            find_phone_leaks(item, path + "[%d]" % index, leaks)
    elif isinstance(node, str) and (LEGACY_PHONE_RE.search(node) or HALF_MASK_PHONE_RE.search(node)):
        leaks.append(path + " = " + node)
    return leaks


# ---------------------------------------------------------------- 结构检查与派生
def check_response(parsed):
    """返回 (ok, message)。"""
    if not isinstance(parsed, dict):
        return False, "响应顶层不是对象"
    header = parsed.get("headerInfos") or {}
    response_data = parsed.get("responseData")
    if response_data is None:
        return False, "headerInfos.code=%s reason=%s" % (
            header.get("code"),
            header.get("reason"),
        )
    result_code = response_data.get("resultCode")
    header_code = header.get("code")
    data = response_data.get("data")
    # 成功码规范在 responseData.resultCode；个别响应只在 headerInfos.code 上给成功码。
    success = result_code == "0000" or (result_code is None and header_code == "0000")
    if not success:
        return False, "resultCode=%s headerInfos.code=%s" % (result_code, header_code)
    if not isinstance(data, dict):
        return False, "responseData.data 缺失或不是对象"
    return True, "ok"


def derive_missing(sample):
    """从脱敏样本派生「缺必填节点」fixture。"""
    missing = json.loads(json.dumps(sample, ensure_ascii=False))
    data = missing.get("responseData", {}).get("data")
    removed = []
    if isinstance(data, dict):
        for path in REQUIRED_NODES:
            node = data
            for key in path[:-1]:
                node = node.get(key) if isinstance(node, dict) else None
            if isinstance(node, dict) and path[-1] in node:
                del node[path[-1]]
                removed.append("responseData.data." + ".".join(path))
    meta = missing.setdefault("_fixture", {})
    meta["derived_from"] = os.path.basename(SAMPLE_PATH)
    meta["derived_kind"] = "missing-required-nodes"
    meta["removed_nodes"] = removed
    return missing, removed


def with_fixture_meta(payload, source, extra):
    meta = {
        "source": source,
        "sanitized": True,
        "placeholders": "<PHONE> / <TAIL> / <TOKEN> / <NAME> / <ACCOUNT> / <ID> / <DEVICE_ID>",
        "note": "占位符不是真实数据；真实响应只能由 tools/fetch_sample.py 生成后入库。",
    }
    meta.update(extra)
    payload = dict(payload)
    payload["_fixture"] = meta
    return payload


# ---------------------------------------------------------------- 落盘
def write_json(path, payload):
    directory = os.path.dirname(os.path.abspath(path))
    if not os.path.isdir(directory):
        os.makedirs(directory)
    handle_fd, temp_path = tempfile.mkstemp(prefix=".fixture.", suffix=".tmp", dir=directory)
    try:
        with os.fdopen(handle_fd, "w", encoding="utf-8") as handle:
            json.dump(payload, handle, ensure_ascii=False, indent=2)
            handle.write("\n")
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temp_path, path)
    except BaseException:
        try:
            os.unlink(temp_path)
        except OSError:
            pass
        raise
    return path


def refuse_if_phone_leaks(label, payload):
    leaks = find_phone_leaks(payload)
    if leaks:
        for leak in leaks[:5]:
            print("脱敏失败：%s 仍含手机号：%s" % (label, leak), file=sys.stderr)
        return False
    return True


# ---------------------------------------------------------------- 入口
def parse_args(argv):
    parser = argparse.ArgumentParser(
        prog="fetch_sample.py",
        description="查询 qryImportantData → 脱敏落 fixtures/sample.json 并派生 missing.json。",
    )
    parser.add_argument("--token", default=TOKEN_PATH, help="token_v2.json 路径")
    parser.add_argument(
        "--from-raw",
        help="离线模式：读取已保存的原始响应 JSON（不得入库），脱敏后落 sample.json",
    )
    parser.add_argument("--dry-run", action="store_true", help="不联网，打印脱敏后的请求体")
    parser.add_argument(
        "--derive-missing-only",
        action="store_true",
        help="只从现有 sample.json 重新派生 missing.json",
    )
    parser.add_argument("--out", default=SAMPLE_PATH, help="样本输出路径")
    parser.add_argument("--missing-out", default=MISSING_PATH, help="缺节点 fixture 输出路径")
    parser.add_argument(
        "--keep-raw",
        help="把原始响应另存到该路径（600 权限，仅本地排查用，禁止入库）",
    )
    parser.add_argument("--timeout", type=int, default=DEFAULT_TIMEOUT_SEC, help="网络超时秒数")
    return parser.parse_args(argv)


def load_sample(path):
    with open(path, "r", encoding="utf-8") as handle:
        return json.load(handle)


def run_derive_missing_only(args):
    sample = load_sample(args.out)
    missing, removed = derive_missing(sample)
    if not refuse_if_phone_leaks("missing.json", missing):
        return EXIT_UNEXPECTED
    write_json(args.missing_out, missing)
    print("已重新派生 %s（删除 %d 个节点）" % (args.missing_out, len(removed)))
    return EXIT_OK


def main(argv):
    args = parse_args(argv)

    if args.derive_missing_only:
        return run_derive_missing_only(args)

    if args.from_raw:
        try:
            with open(args.from_raw, "r", encoding="utf-8") as handle:
                raw = json.load(handle)
        except (OSError, ValueError) as error:
            print("读取原始响应失败：%s" % error, file=sys.stderr)
            return EXIT_BAD_RESPONSE
        ok, message = check_response(raw)
        if not ok:
            print("原始响应不是成功响应：%s" % message, file=sys.stderr)
            return EXIT_SERVER_ERROR
        return finish(args, raw, "offline-raw-sanitized")

    try:
        payload = load_token(args.token)
    except (OSError, ValueError) as error:
        print("读取 token 失败：%s（先跑 tools/get_token.py）" % error, file=sys.stderr)
        return EXIT_TOKEN_INVALID

    body = build_query_body(payload)

    if args.dry_run:
        print("dry-run：不联网、不写 fixture。")
        print("POST %s" % QUERY_URL)
        print(json.dumps(redact_request(body, payload["phone"]), ensure_ascii=False, indent=2))
        return EXIT_OK

    user_agent = payload.get("userAgent") or DEFAULT_USER_AGENT
    try:
        status, text = post_json(QUERY_URL, body, user_agent, args.timeout)
    except (urllib.error.URLError, ssl.SSLError, OSError, ValueError) as error:
        print("网络不可用（%s）：%s" % (QUERY_URL, error), file=sys.stderr)
        return EXIT_NETWORK

    try:
        raw = json.loads(text)
    except ValueError:
        print("响应不是 JSON（HTTP %s）：%s" % (status, text[:200]), file=sys.stderr)
        return EXIT_BAD_RESPONSE

    ok, message = check_response(raw)
    if not ok:
        print("查询失败：%s（token 可能失效，重跑 tools/get_token.py）" % message, file=sys.stderr)
        return EXIT_SERVER_ERROR

    if args.keep_raw:
        write_json(args.keep_raw, raw)
        os.chmod(args.keep_raw, 0o600)
        print("原始响应已另存 %s（600，禁止入库）" % args.keep_raw)

    return finish(args, raw, "real-query-sanitized")


def describe_v2_checks(sanitized):
    """M0 V2 的机器可读结论：短信节点是否存在、flowList 分支条数。"""
    data = (sanitized.get("responseData") or {}).get("data")
    if not isinstance(data, dict):
        return {"sms_node_present": "无 data", "flow_list_branches": 0}
    flow_info = data.get("flowInfo")
    flow_list = flow_info.get("flowList") if isinstance(flow_info, dict) else None
    return {
        "sms_node_present": "responseData.data.smsInfo" if "smsInfo" in data else "未返回",
        "flow_list_branches": len(flow_list) if isinstance(flow_list, list) else 0,
    }


def finish(args, raw, source):
    counters = {}
    sanitized = sanitize(raw, counters)
    extra = {
        "fetched_at": now_cn().isoformat(timespec="seconds"),
        "replaced_counts": counters,
        "v2_checks": describe_v2_checks(sanitized),
    }
    sample = with_fixture_meta(sanitized, source, extra)
    if not refuse_if_phone_leaks("sample.json", sample):
        return EXIT_UNEXPECTED
    write_json(args.out, sample)
    print("已写入 %s（脱敏替换 %s）" % (args.out, json.dumps(counters, ensure_ascii=False)))

    missing, removed = derive_missing(sample)
    if not refuse_if_phone_leaks("missing.json", missing):
        return EXIT_UNEXPECTED
    write_json(args.missing_out, missing)
    print("已派生 %s（删除 %d 个必需节点）" % (args.missing_out, len(removed)))
    return EXIT_OK


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
