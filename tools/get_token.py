#!/usr/bin/env python3
"""电脑端登录脚本：POST userLoginNormal → tools/token_v2.json + 终端打印同一份 JSON。

两条登录路线：
1) 服务密码（默认）：export TELECOM_PWD 或写 tools/.env，`python3 tools/get_token.py`
2) 短信验证码（政企号无法取得客户密码时用）：`--sms`，分步执行，每步都读同一条命令

    python3 tools/get_token.py --sms            # ① 发码（必要时先取图形验证码）
    python3 tools/get_token.py --sms            # ② 若要求图形验证码：按提示输入 4 位码
    python3 tools/get_token.py --sms            # ③ 输入 6 位短信码 → 换 token 并落盘
    python3 tools/get_token.py --sms --status   # 查看当前停在哪一步
    python3 tools/get_token.py --sms --reset-sms
    python3 tools/get_token.py --sms --dry-run  # 只打印脱敏后的请求体

纪律（PLAN.md §16.3、附录 C）：
- 服务密码 / 短信验证码 / 图形验证码只从环境变量、tools/.env 或 getpass 读取，
  **不接受命令行参数**，不打印、不写日志、不入库。
- 成功时先写临时文件再 rename，失败不落半成品；token_v2.json 权限 600。
- 短信最多发 3 次（状态文件计数），不自动重试。
- 纯标准库，Python 3.9 兼容（不使用 match / X | None / tomllib）。
"""

import argparse
import base64
import getpass
import json
import os
import random
import re
import ssl
import sys
import tempfile
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone

# ---------------------------------------------------------------- 常量（唯一出处）
CN_ZONE = timezone(timedelta(hours=8))
LOGIN_URL = "https://appgologin.189.cn:9031/login/client/userLoginNormal"
CLIENT_TYPE = "#12.2.0#channel50#iPhone 14 Pro#"
USER_AGENT = "P216010901"
SOURCE = "110003"
SOURCE_PASSWORD = "Sid98s"
SHOP_ID = "20002"
SYSTEM_VERSION = "13.2.3"
DEFAULT_DEVICE_MODEL = "iPhone 14"
PROTOCOL_VERSION = "13.2"
CIPHER_TAIL = "0$$$0."
DEFAULT_TIMEOUT_SEC = 20
DRY_RUN_PASSWORD = "DRY_RUN_PLACEHOLDER"
DRY_RUN_PHONE = "13800000000"

# 短信验证码登录（来源：189.cn APP 网关逆向实现，两份独立实现一致）
# - flow：getLoginRandomCode →（1016 时 getValidationCode 图形码）→ getSmsIdStatus → userLoginNormal
# - 登录密文：64 字符定长模板 RSA(PKCS1_v1_5)，用短信码代替服务密码
SMS_INIT_URL = "https://appgologin.189.cn:9031/login/client/getLoginRandomCode"
SMS_STATUS_URL = "https://appgologin.189.cn:9031/login/client/getSmsIdStatus"
CAPTCHA_URL = "https://appgo.189.cn:9200/query/getValidationCode"
SMS_LOGIN_MODEL = "Xiaomi M2013"
SMS_CLIENT_TYPE = "#11.0.0#channel35#" + SMS_LOGIN_MODEL + "#"
SMS_USER_AGENT = SMS_LOGIN_MODEL + "/11.0.0"
SMS_SYSTEM_VERSION = "13"
SMS_SCENE = "55"
# 状态与验证码图片落用户私有目录（0700），不用 /tmp 固定文件名：
# 固定名 + 先写后 chmod 会留下权限窗口，且 /tmp 可能被符号链接抢占。
SMS_STATE_DIR = os.path.join(os.path.expanduser("~"), ".cache", "telecom-flow")
SMS_STATE_PATH = os.path.join(SMS_STATE_DIR, "sms-state.json")
CAPTCHA_PREFIX = "captcha-"
MAX_SMS_ATTEMPTS = 3
STATE_STAGE_CAPTCHA = "captcha_required"
STATE_STAGE_SENT = "sms_sent"

# 公钥来源：Cp0204/ChinaTelecomMonitor 的 telecom_class.py（PLAN.md §5.4）。
# 加密内容：`{device_model} {protocol_version}.{uuid12}{手机号}{yyyyMMddHHmmss}{服务密码}0$$$0.`
RSA_PUBLIC_KEY_PEM = """-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDBkLT15ThVgz6/NOl6s8GNPofd
WzWbCkWnkaAm7O2LjkM1H7dMvzkiqdxU02jamGRHLX/ZNMCXHnPcW/sDhiFCBN18
qFvy8g6VYb9QtroI09e176s+ZCtiv7hbin2cCTj99iUpnEloZm19lwHyo69u5UMi
PMpq0/XKBO8lYhN/gwIDAQAB
-----END PUBLIC KEY-----"""

TOOLS_DIR = os.path.dirname(os.path.abspath(__file__))
TOKEN_PATH = os.path.join(TOOLS_DIR, "token_v2.json")
ENV_FILE = os.path.join(TOOLS_DIR, ".env")

PHONE_RE = re.compile(r"^1[3-9][0-9]{9}$")

EXIT_OK = 0
EXIT_UNEXPECTED = 1
EXIT_USAGE = 2
EXIT_NETWORK = 3
EXIT_AUTH_REJECTED = 4
EXIT_SMS_REQUIRED = 5
EXIT_BAD_RESPONSE = 6
EXIT_CAPTCHA_REQUIRED = 7


# ---------------------------------------------------------------- 小工具
def shift(text, delta=2):
    """凯撒 +2 混淆（与 App 侧 ShiftTest 同式）。"""
    return "".join(chr((ord(char) + delta) & 0xFFFF) for char in text)


def mask_phone(phone):
    """中间 4 位打码：13800000000 → 138****0000。"""
    if len(phone) != 11:
        return phone[:3] + "****" + phone[-4:]
    return phone[:3] + "****" + phone[7:]


def read_env_file(path):
    """极简 .env 解析：KEY=VALUE，跳过空行与 # 注释，去掉成对引号。"""
    values = {}
    if not os.path.isfile(path):
        return values
    with open(path, "r", encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, _, value = line.partition("=")
            key = key.strip()
            value = value.strip()
            if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
                value = value[1:-1]
            if key:
                values[key] = value
    return values


def resolve_setting(name, env_file_values):
    """读取顺序：环境变量 > tools/.env。"""
    value = os.environ.get(name)
    if value:
        return value
    return env_file_values.get(name) or None


def now_cn():
    return datetime.now(CN_ZONE)


# ---------------------------------------------------------------- RSA(PKCS1_v1_5)
def _pem_to_der(pem):
    body = [line.strip() for line in pem.splitlines() if line.strip() and not line.startswith("-----")]
    return base64.b64decode("".join(body))


def _der_next(buf, pos):
    """读取一个 DER TLV，返回 (tag, value, next_pos)。"""
    tag = buf[pos]
    pos += 1
    first = buf[pos]
    pos += 1
    if first & 0x80:
        count = first & 0x7F
        length = int.from_bytes(buf[pos:pos + count], "big")
        pos += count
    else:
        length = first
    return tag, buf[pos:pos + length], pos + length


def load_public_key_numbers(pem):
    """从 SubjectPublicKeyInfo PEM 取出 (n, e)，不依赖任何第三方库。"""
    der = _pem_to_der(pem)
    tag, spki, _ = _der_next(der, 0)
    _tag, _algorithm, pos = _der_next(spki, 0)
    _tag, bit_string, _ = _der_next(spki, pos)
    rsa_key = bit_string[1:]  # BIT STRING 首字节是 unused bits
    _tag, seq, _ = _der_next(rsa_key, 0)
    _tag, n_bytes, pos = _der_next(seq, 0)
    _tag, e_bytes, _ = _der_next(seq, pos)
    return int.from_bytes(n_bytes, "big"), int.from_bytes(e_bytes, "big")


def rsa_pkcs1_v1_5_encrypt_b64(message):
    """RSAES-PKCS1-v1_5 加密后 base64；与 Crypto.Cipher.PKCS1_v1_5 输出同构。"""
    modulus, exponent = load_public_key_numbers(RSA_PUBLIC_KEY_PEM)
    block_size = (modulus.bit_length() + 7) // 8
    payload = message.encode("utf-8")
    if len(payload) > block_size - 11:
        raise ValueError("明文过长（%d > %d）" % (len(payload), block_size - 11))
    pad_len = block_size - 3 - len(payload)
    padding = bytes(bytearray(random.SystemRandom().randrange(1, 256) for _ in range(pad_len)))
    block = b"\x00\x02" + padding + b"\x00" + payload
    cipher = pow(int.from_bytes(block, "big"), exponent, modulus)
    return base64.b64encode(cipher.to_bytes(block_size, "big")).decode("ascii")


def build_cipher_text(phone, password, device_model):
    timestamp = now_cn().strftime("%Y%m%d%H%M%S")
    uuid12 = "%012d" % random.SystemRandom().randrange(0, 10 ** 12)
    plain = "%s %s.%s%s%s%s%s" % (
        device_model,
        PROTOCOL_VERSION,
        uuid12,
        phone,
        timestamp,
        password,
        CIPHER_TAIL,
    )
    return timestamp, rsa_pkcs1_v1_5_encrypt_b64(plain)


# ---------------------------------------------------------------- 请求体
def build_login_body(phone, password, device_model):
    timestamp, cipher = build_cipher_text(phone, password, device_model)
    body = {
        "content": {
            "fieldData": {
                "accountType": "",
                "androidId": "",
                "authentication": shift(password),
                "deviceUid": "",
                "isChinatelecom": "",
                "loginAuthCipher": "",
                "loginAuthCipherAsymmertric": cipher,
                "loginType": "4",
                "phoneNum": shift(phone),
                "signSignatureString": "",
                "systemVersion": SYSTEM_VERSION,
            },
            "attach": "test",
        },
        "headerInfos": {
            "broadAccount": "",
            "broadToken": "",
            "code": "userLoginNormal",
            "clientType": CLIENT_TYPE,
            "fixedLineAccount": "",
            "fixedLineToken": "",
            "provinceCode": "",
            "timestamp": timestamp,
            "shopId": SHOP_ID,
            "source": SOURCE,
            "sourcePassword": SOURCE_PASSWORD,
            "token": "",
            "userLoginName": shift(phone),
        },
    }
    return body


def redact_body(body, phone):
    """dry-run 展示用：手机号打码、密码派生值全部隐藏。"""
    field = body["content"]["fieldData"]
    header = body["headerInfos"]
    field["phoneNum"] = mask_phone(phone) + "（凯撒+2 前值已打码）"
    field["authentication"] = "<hidden: 凯撒+2(服务密码)>"
    field["loginAuthCipherAsymmertric"] = "<hidden: RSA-PKCS1v1.5 base64 %d 字符>" % len(
        body["content"]["fieldData"]["loginAuthCipherAsymmertric"]
    )
    header["userLoginName"] = mask_phone(phone) + "（凯撒+2 前值已打码）"
    return body


# ---------------------------------------------------------------- 网络
def build_ssl_context():
    context = ssl.create_default_context()
    try:
        context.set_ciphers("DEFAULT:@SECLEVEL=1")
    except ssl.SSLError:
        pass
    return context


def post_json(url, body, timeout=DEFAULT_TIMEOUT_SEC, user_agent=USER_AGENT):
    """返回 (status, text)。HTTP 非 2xx 也读回响应体交给上层分类；UA 由调用方决定。"""
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {
        "Accept": "application/json",
        "Accept-Encoding": "gzip",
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
        import gzip

        raw = gzip.decompress(raw)
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError:
        return raw.decode("utf-8", "replace")


# ---------------------------------------------------------------- 响应分类
SMS_HINTS = ("短信", "验证码", "动态码", "校验码", "设备验证", "二次验证")
AUTH_HINTS = ("密码", "账号", "用户不存在", "错误", "失败", "冻结", "锁定")


def find_key(node, key):
    """深度优先找第一个同名键，返回其值。"""
    if isinstance(node, dict):
        if key in node:
            return node[key]
        for value in node.values():
            found = find_key(value, key)
            if found is not None:
                return found
    elif isinstance(node, list):
        for item in node:
            found = find_key(item, key)
            if found is not None:
                return found
    return None


def collect_text(node):
    if isinstance(node, dict):
        return " ".join(collect_text(value) for value in node.values())
    if isinstance(node, list):
        return " ".join(collect_text(item) for item in node)
    if isinstance(node, str):
        return node
    return ""


def has_sms_hint(text):
    return any(hint in text for hint in SMS_HINTS)


def has_auth_hint(text):
    return any(hint in text for hint in AUTH_HINTS)


def classify_login(text):
    """返回 (kind, payload_or_message)。kind ∈ ok / sms / auth / fail / bad。"""
    try:
        parsed = json.loads(text)
    except ValueError:
        return "bad", "响应不是 JSON：%s" % text[:200]
    if not isinstance(parsed, dict):
        return "bad", "响应顶层不是对象"

    # 成功码可能在 responseData.resultCode，也可能在 headerInfos.code（查询接口即后者）。
    result_code = find_key(parsed, "resultCode")
    header = parsed.get("headerInfos")
    if isinstance(header, dict):
        header_code = header.get("code")
    else:
        header_code = None
    if result_code is None:
        result_code = header_code

    reason = find_key(parsed, "reason") or find_key(parsed, "resultDesc") or ""
    text_all = collect_text(parsed)
    if result_code is not None and str(result_code) != "0000":
        if has_sms_hint(text_all):
            return "sms", "code=%s，服务端要求短信/设备验证：%s" % (result_code, reason)
        if has_auth_hint(text_all):
            return "auth", "code=%s，凭据被拒：%s" % (result_code, reason)
        return "fail", "code=%s，登录失败：%s" % (result_code, reason)

    success = find_key(parsed, "loginSuccessResult")
    token = None
    if isinstance(success, dict):
        token = success.get("token")
        if not token:
            token = find_key(success, "token")
    if not token:
        token = find_key(parsed, "token") or None
    if not token:
        if has_sms_hint(text_all):
            return "sms", "响应未含 token，且出现短信/验证提示：%s" % text_all[:200]
        if result_code is None:
            return "bad", "响应既无 resultCode 也无 token"
        return "bad", "code=%s 但未找到 token" % result_code

    province = None
    city = None
    if isinstance(success, dict):
        province = success.get("provinceCode")
        city = success.get("cityCode")
    if not province:
        province = find_key(parsed, "provinceCode")
    if not city:
        city = find_key(parsed, "cityCode")
    return "ok", {"token": token, "provinceCode": province, "cityCode": city}


def build_import_payload(phone, login, client_type=None, user_agent=None):
    """PLAN.md §5.5 v2 payload（字段顺序与 §17 样例一致）。"""
    return {
        "v": 2,
        "phone": phone,
        "token": login["token"],
        "provinceCode": login["provinceCode"],
        "cityCode": login["cityCode"],
        "clientType": client_type or CLIENT_TYPE,
        "userAgent": user_agent or USER_AGENT,
        "consts": {"source": SOURCE, "sourcePassword": SOURCE_PASSWORD, "shopId": SHOP_ID},
        "at": now_cn().isoformat(timespec="seconds"),
    }


# ---------------------------------------------------------------- 短信验证码登录
def header_infos(code, timestamp, user_login_name=""):
    return {
        "code": code,
        "timestamp": timestamp,
        "clientType": SMS_CLIENT_TYPE,
        "shopId": SHOP_ID,
        "source": SOURCE,
        "sourcePassword": SOURCE_PASSWORD,
        "token": "",
        "userLoginName": user_login_name,
    }


def build_sms_init_body(phone, android_id, validation_code="", captcha_key=""):
    """getLoginRandomCode：发起短信下发；payType/imsi/salesProdId 留空。"""
    return {
        "headerInfos": header_infos("getLoginRandomCode", now_cn().strftime("%Y%m%d%H%M%S")),
        "content": {
            "attach": "test",
            "fieldData": {
                "payType": "",
                "phoneNum": shift(phone),
                "validationCode": validation_code,
                "imsi": "",
                "salesProdId": "",
                "key": captcha_key,
                "androidId": shift(android_id),
                "scene": SMS_SCENE,
            },
        },
    }


def build_sms_status_body(sms_id):
    return {
        "headerInfos": header_infos("getSmsIdStatus", now_cn().strftime("%Y%m%d%H%M%S")),
        "content": {"attach": "test", "fieldData": {"smsId": sms_id}},
    }


def sms_login_plain(phone, timestamp, sms_code):
    """64 字符定长模板：型号 12 + '$'×15 + 手机号 11 + ts 14 + 短信码 6 + '$'×6。"""
    model = SMS_LOGIN_MODEL[:12]
    plain = model.ljust(12, "$")
    plain += "$" * 15
    plain += phone[:11].ljust(11, "$")
    plain += timestamp[:14]
    plain += sms_code[:6].ljust(6, "$")
    plain += "$" * 6
    return plain[:64]


def build_sms_login_body(phone, android_id, sms_code):
    timestamp = now_cn().strftime("%Y%m%d%H%M%S")
    cipher = rsa_pkcs1_v1_5_encrypt_b64(sms_login_plain(phone, timestamp, sms_code))
    return {
        "headerInfos": header_infos(
            "userLoginNormal", timestamp, shift(phone)
        ),
        "content": {
            "attach": "test",
            "fieldData": {
                "loginType": "2",
                "accountType": "",
                "loginAuthCipherAsymmertric": cipher,
                "deviceUid": "",
                "phoneNum": shift(phone),
                "isChinatelecom": "0",
                "systemVersion": SMS_SYSTEM_VERSION,
                "androidId": shift(android_id),
                "loginAuthCipher": "",
                "authentication": shift(sms_code),
            },
        },
    }


def redact_sms_body(body, phone):
    """--sms --dry-run 展示用：手机号打码、验证码与密文隐藏。"""
    field = body["content"]["fieldData"]
    for key in ("phoneNum", "userLoginName"):
        holder = field if key in field else body["headerInfos"]
        if key in holder:
            holder[key] = mask_phone(phone) + "（凯撒+2 前值已打码）"
    for key in ("authentication", "loginAuthCipherAsymmertric"):
        if key in field:
            field[key] = "<hidden: 由短信验证码派生>"
    return body


def random_android_id():
    return "%016x" % random.SystemRandom().randrange(0, 1 << 64)


def ensure_state_dir(path=None):
    """用户私有状态目录（0700）：不存在则创建；存在但不是本用户的普通目录则抛 OSError。"""
    if path is None:
        path = SMS_STATE_DIR
    if os.path.islink(path):
        raise OSError("状态目录不能是符号链接：%s" % path)
    try:
        os.makedirs(path, mode=0o700, exist_ok=True)
    except OSError as error:
        raise OSError("无法创建状态目录 %s：%s" % (path, error))
    if not os.path.isdir(path):
        raise OSError("状态目录不是目录：%s" % path)
    if os.stat(path).st_uid != os.getuid():
        raise OSError("状态目录属主不是当前用户：%s" % path)
    os.chmod(path, 0o700)
    return path


def load_sms_state():
    if not os.path.isfile(SMS_STATE_PATH):
        return {}
    try:
        with open(SMS_STATE_PATH, "r", encoding="utf-8") as handle:
            return json.load(handle)
    except (OSError, ValueError):
        return {}


def save_sms_state(state):
    ensure_state_dir()
    write_private_json(SMS_STATE_PATH, state)


def clear_sms_state():
    try:
        os.unlink(SMS_STATE_PATH)
    except OSError:
        pass


def request_json(url, body, timeout, user_agent=SMS_USER_AGENT):
    """POST 并把响应体解析成 dict；HTTP 非 2xx 也尝试解析。UA 透传给 post_json。"""
    status, text = post_json(url, body, timeout, user_agent)
    try:
        return status, json.loads(text)
    except ValueError:
        return status, None


def sms_result(parsed):
    """取 responseData.resultCode / resultDesc；data 可能是字符串或对象。"""
    if not isinstance(parsed, dict):
        return "", "", None
    response_data = parsed.get("responseData") or {}
    if not isinstance(response_data, dict):
        return "", "", None
    code = response_data.get("resultCode") or ""
    desc = response_data.get("resultDesc") or ""
    data = response_data.get("data")
    if isinstance(data, str):
        try:
            data = json.loads(data)
        except ValueError:
            data = None
    return str(code), str(desc), data if isinstance(data, dict) else None


def fetch_captcha(timeout):
    """取图形验证码，落用户私有目录下的临时图片（mkstemp 即 0600），返回 (key, path)。"""
    body = {
        "headerInfos": header_infos("getValidationCode", now_cn().strftime("%Y%m%d%H%M%S")),
        "content": {"attach": "test", "fieldData": {}},
    }
    status, parsed = request_json(CAPTCHA_URL, body, timeout)
    code, desc, data = sms_result(parsed)
    if code != "0000" or not data or not data.get("image"):
        raise ValueError("图形验证码获取失败：%s %s" % (code, desc))
    image = data.get("image") or ""
    if "," in image and image.startswith("data:"):
        image = image.split(",", 1)[1]
    raw = base64.b64decode(image)
    # 服务端返回的是 JPEG（即使旧代码按 .png 命名），按实际字节判断扩展名，避免后缀不符
    suffix = ".png" if raw[:4] == b"\x89PNG" else ".jpg"
    directory = ensure_state_dir()
    handle_fd, path = tempfile.mkstemp(dir=directory, prefix=CAPTCHA_PREFIX, suffix=suffix)
    try:
        with os.fdopen(handle_fd, "wb") as handle:
            handle.write(raw)
            handle.flush()
            os.fsync(handle.fileno())
    except BaseException:
        try:
            os.unlink(path)
        except OSError:
            pass
        raise
    return data.get("key") or "", path


def fetch_captcha_safe(timeout):
    """包装 fetch_captcha：返回 (exit_code, key, path)；网络类 EXIT_NETWORK，解析类 EXIT_BAD_RESPONSE。"""
    try:
        key, path = fetch_captcha(timeout)
        return EXIT_OK, key, path
    except ValueError as error:
        print("图形验证码解析失败：%s" % error, file=sys.stderr)
        return EXIT_BAD_RESPONSE, "", ""
    except (urllib.error.URLError, ssl.SSLError, OSError) as error:
        print("网络不可用（%s）：%s" % (CAPTCHA_URL, error), file=sys.stderr)
        return EXIT_NETWORK, "", ""


def prompt_chars(label, length, digits_only=False):
    """从 getpass 读定长串；图形码可含字母，短信码只取数字。不接受 argv、不回显。"""
    try:
        value = getpass.getpass("%s（%d 位，不回显）: " % (label, length))
    except (EOFError, KeyboardInterrupt):
        print("", file=sys.stderr)
        return ""
    value = value.strip()
    if digits_only:
        return "".join(ch for ch in value if ch.isdigit())
    return "".join(ch for ch in value if ch.isalnum())


def prompt_digits(label, length):
    return prompt_chars(label, length, digits_only=True)


def sms_send(phone, android_id, timeout, validation_code="", captcha_key=""):
    """发码。返回 (exit_code, state_patch)。"""
    body = build_sms_init_body(phone, android_id, validation_code, captcha_key)
    try:
        status, parsed = request_json(SMS_INIT_URL, body, timeout)
    except (urllib.error.URLError, ssl.SSLError, OSError, ValueError) as error:
        print("网络不可用（%s）：%s" % (SMS_INIT_URL, error), file=sys.stderr)
        return EXIT_NETWORK, None
    code, desc, data = sms_result(parsed)
    if code == "1016":
        print("服务端要求图形验证码（resultCode=1016）。", file=sys.stderr)
        return EXIT_CAPTCHA_REQUIRED, None
    sms_id = (data or {}).get("smsId") or ""
    if code != "0000" or not sms_id:
        print("短信下发失败（resultCode=%s）：%s" % (code, desc), file=sys.stderr)
        return EXIT_AUTH_REJECTED, None
    return EXIT_OK, {"sms_id": sms_id}


def sms_wait_delivered(sms_id, timeout, attempts=5):
    """轮询 getSmsIdStatus 直到 smsIdStatue=1；不因其失败阻塞登录。"""
    for index in range(attempts):
        try:
            status, parsed = request_json(SMS_STATUS_URL, build_sms_status_body(sms_id), timeout)
        except (urllib.error.URLError, ssl.SSLError, OSError, ValueError):
            return None
        code, _desc, data = sms_result(parsed)
        if code == "0000" and data and str(data.get("smsIdStatue")) == "1":
            return True
        if index < attempts - 1:
            import time

            time.sleep(1)
    return False


def run_sms(args, phone):
    state = load_sms_state()
    if state.get("phone_masked") not in (None, mask_phone(phone)):
        print("状态文件属于另一个号码（%s），先 --reset-sms。" % state.get("phone_masked"), file=sys.stderr)
        return EXIT_USAGE
    android_id = state.get("android_id") or random_android_id()
    attempts = int(state.get("sms_attempts") or 0)

    if args.dry_run:
        print("dry-run：不联网、不写 token、不发短信。")
        print("① POST %s" % SMS_INIT_URL)
        print(json.dumps(redact_sms_body(build_sms_init_body(phone, android_id), phone),
                         ensure_ascii=False, indent=2))
        print("② POST %s" % SMS_STATUS_URL)
        print(json.dumps(build_sms_status_body("<smsId>"), ensure_ascii=False, indent=2))
        print("③ POST %s" % LOGIN_URL)
        print(json.dumps(redact_sms_body(build_sms_login_body(phone, android_id, "123456"), phone),
                         ensure_ascii=False, indent=2))
        return EXIT_OK

    stage = state.get("stage")

    if stage == STATE_STAGE_CAPTCHA:
        captcha = prompt_chars("图形验证码", 4)
        if len(captcha) != 4:
            print("图形验证码需 4 位，未发送短信。", file=sys.stderr)
            return EXIT_USAGE
        if attempts >= MAX_SMS_ATTEMPTS:
            print("已达到短信次数上限 %d 次，停止。" % MAX_SMS_ATTEMPTS, file=sys.stderr)
            return EXIT_AUTH_REJECTED
        code, patch = sms_send(phone, android_id, args.timeout, captcha, state.get("captcha_key") or "")
        if code == EXIT_CAPTCHA_REQUIRED:
            captcha_code, key, path = fetch_captcha_safe(args.timeout)
            if captcha_code != EXIT_OK:
                return captcha_code
            save_sms_state({
                "phone_masked": mask_phone(phone),
                "android_id": android_id,
                "stage": STATE_STAGE_CAPTCHA,
                "captcha_key": key,
                "captcha_path": path,
                "sms_attempts": attempts,
            })
            print("图形验证码仍被要求，已刷新：%s" % path, file=sys.stderr)
            return EXIT_CAPTCHA_REQUIRED
        if code != EXIT_OK:
            return code
        save_sms_state({
            "phone_masked": mask_phone(phone),
            "android_id": android_id,
            "stage": STATE_STAGE_SENT,
            "sms_id": patch["sms_id"],
            "sms_attempts": attempts + 1,
        })
        print("短信已下发（第 %d/%d 次）。收到 6 位验证码后再次执行本命令。" % (attempts + 1, MAX_SMS_ATTEMPTS))
        return EXIT_OK

    if stage == STATE_STAGE_SENT:
        sms_code = prompt_digits("短信验证码", 6)
        if len(sms_code) != 6:
            print("验证码需 6 位数字，未提交登录。", file=sys.stderr)
            return EXIT_USAGE
        delivered = sms_wait_delivered(state.get("sms_id") or "", args.timeout)
        if delivered is False:
            print("提示：短信状态未变为已送达，仍尝试登录。", file=sys.stderr)
        body = build_sms_login_body(phone, android_id, sms_code)
        try:
            status, text = post_json(LOGIN_URL, body, args.timeout, SMS_USER_AGENT)
        except (urllib.error.URLError, ssl.SSLError, OSError, ValueError) as error:
            print("网络不可用（%s）：%s" % (LOGIN_URL, error), file=sys.stderr)
            return EXIT_NETWORK
        kind, result = classify_login(text)
        if kind == "ok":
            payload = build_import_payload(phone, result, SMS_CLIENT_TYPE, SMS_USER_AGENT)
            path = write_private_json(args.token_path, payload)
            clear_sms_state()
            print("已写入 %s（权限 600），以下为同一份 JSON，可直接粘贴导入：" % path)
            print(json.dumps(payload, ensure_ascii=False, indent=2))
            return EXIT_OK
        if kind == "sms":
            print("仍需要短信/设备验证：%s" % result, file=sys.stderr)
            return EXIT_SMS_REQUIRED
        if kind in ("auth", "fail"):
            print("登录失败（验证码可能已失效或错误）：%s" % result, file=sys.stderr)
            return EXIT_AUTH_REJECTED
        print("响应无法识别（HTTP %s）：%s" % (status, result), file=sys.stderr)
        return EXIT_BAD_RESPONSE

    # 首次进入：先尝试直接发码，服务端要求图形码时再取图
    if attempts >= MAX_SMS_ATTEMPTS:
        print("已达到短信次数上限 %d 次，停止。" % MAX_SMS_ATTEMPTS, file=sys.stderr)
        return EXIT_AUTH_REJECTED
    code, patch = sms_send(phone, android_id, args.timeout)
    if code == EXIT_CAPTCHA_REQUIRED:
        captcha_code, key, path = fetch_captcha_safe(args.timeout)
        if captcha_code != EXIT_OK:
            return captcha_code
        save_sms_state({
            "phone_masked": mask_phone(phone),
            "android_id": android_id,
            "stage": STATE_STAGE_CAPTCHA,
            "captcha_key": key,
            "captcha_path": path,
            "sms_attempts": attempts,
        })
        print("需要图形验证码，已保存：%s" % path)
        print("请查看该图片，再次执行本命令并输入 4 位图形验证码。")
        return EXIT_CAPTCHA_REQUIRED
    if code != EXIT_OK:
        return code
    save_sms_state({
        "phone_masked": mask_phone(phone),
        "android_id": android_id,
        "stage": STATE_STAGE_SENT,
        "sms_id": patch["sms_id"],
        "sms_attempts": attempts + 1,
    })
    print("短信已下发（第 %d/%d 次）。收到 6 位验证码后再次执行本命令。" % (attempts + 1, MAX_SMS_ATTEMPTS))
    return EXIT_OK


# ---------------------------------------------------------------- 落盘
def write_private_json(path, payload):
    """原子写 + 600：先写同目录临时文件，fsync 后 rename；失败删除临时文件。"""
    directory = os.path.dirname(os.path.abspath(path))
    if not os.path.isdir(directory):
        os.makedirs(directory)
    handle_fd, temp_path = tempfile.mkstemp(prefix=".token_v2.", suffix=".tmp", dir=directory)
    try:
        with os.fdopen(handle_fd, "w", encoding="utf-8") as handle:
            json.dump(payload, handle, ensure_ascii=False, indent=2)
            handle.write("\n")
            handle.flush()
            os.fsync(handle.fileno())
        os.chmod(temp_path, 0o600)
        os.replace(temp_path, path)
    except BaseException:
        try:
            os.unlink(temp_path)
        except OSError:
            pass
        raise
    return path


# ---------------------------------------------------------------- 入口
def parse_args(argv):
    parser = argparse.ArgumentParser(
        prog="get_token.py",
        description="电信登录（userLoginNormal）→ tools/token_v2.json 并打印同一份 JSON。",
        epilog="服务密码只从环境变量 TELECOM_PWD / tools/.env / getpass 读取，禁用命令行参数。",
    )
    parser.add_argument("--phone", help="手机号；缺省读 TELECOM_PHONE 环境变量或 tools/.env")
    parser.add_argument("--device-model", help="覆盖加密串里的设备型号（缺省 iPhone 14）")
    parser.add_argument("--env-file", default=ENV_FILE, help=".env 路径（缺省 tools/.env）")
    parser.add_argument("--token-path", default=TOKEN_PATH, help="输出路径（缺省 tools/token_v2.json）")
    parser.add_argument("--timeout", type=int, default=DEFAULT_TIMEOUT_SEC, help="网络超时秒数")
    parser.add_argument(
        "--sms",
        action="store_true",
        help="短信验证码登录（政企号无客户密码时用）：发码/图形码/换 token 分步执行",
    )
    parser.add_argument(
        "--status", "--sms-status", dest="sms_status", action="store_true",
        help="只查看 --sms 当前停在哪个阶段",
    )
    parser.add_argument("--reset-sms", action="store_true", help="清除 --sms 的本地状态文件")
    parser.add_argument("--dry-run", action="store_true", help="不联网、不写文件，打印脱敏后的请求体")
    return parser.parse_args(argv)


def resolve_phone(args, env_values):
    phone = args.phone or resolve_setting("TELECOM_PHONE", env_values)
    if not phone:
        if args.dry_run:
            return DRY_RUN_PHONE, True
        print("缺少手机号：请设 TELECOM_PHONE 或写 tools/.env，或用 --phone 传入。", file=sys.stderr)
        return None, False
    return phone.strip(), False


def resolve_password(args, env_values):
    password = resolve_setting("TELECOM_PWD", env_values)
    if password:
        return password
    if args.dry_run:
        return DRY_RUN_PASSWORD
    try:
        return getpass.getpass("服务密码（不回显）: ")
    except (EOFError, KeyboardInterrupt):
        print("", file=sys.stderr)
        return ""


def show_sms_status(phone):
    state = load_sms_state()
    if not state:
        print("短信流程未开始（无状态文件）。执行 python3 tools/get_token.py --sms 发码。")
        return EXIT_OK
    if state.get("phone_masked") not in (None, mask_phone(phone)):
        print("状态文件属于另一个号码（%s）。" % state.get("phone_masked"), file=sys.stderr)
        return EXIT_USAGE
    stage = state.get("stage") or "未知"
    if stage == STATE_STAGE_CAPTCHA:
        print("阶段：等待图形验证码（图片 %s）" % (state.get("captcha_path") or "（未记录，需重新发码）"))
    elif stage == STATE_STAGE_SENT:
        print("阶段：短信已下发，等待 6 位验证码")
    else:
        print("阶段：%s" % stage)
    print("已发短信次数：%s/%d；androidId 已固定。" % (state.get("sms_attempts") or 0, MAX_SMS_ATTEMPTS))
    return EXIT_OK


def main(argv):
    args = parse_args(argv)
    env_values = read_env_file(args.env_file)

    phone, phone_is_placeholder = resolve_phone(args, env_values)
    if phone is None:
        return EXIT_USAGE
    if not PHONE_RE.match(phone):
        print("手机号格式不合法（需 1[3-9] 开头 11 位）：%s" % mask_phone(phone), file=sys.stderr)
        return EXIT_USAGE

    if args.reset_sms:
        clear_sms_state()
        print("已清除短信登录状态文件。")
        return EXIT_OK
    if args.sms_status:
        return show_sms_status(phone)
    if args.sms:
        return run_sms(args, phone)

    password = resolve_password(args, env_values)
    if not password:
        print("服务密码为空：请设 TELECOM_PWD 或写 tools/.env。", file=sys.stderr)
        return EXIT_USAGE

    device_model = (
        args.device_model
        or resolve_setting("TELECOM_DEVICE_MODEL", env_values)
        or DEFAULT_DEVICE_MODEL
    )
    body = build_login_body(phone, password, device_model)

    if args.dry_run:
        print("dry-run：不联网、不写 %s。" % os.path.basename(args.token_path))
        if phone_is_placeholder:
            print("注意：未提供手机号，展示用占位号 %s。" % mask_phone(phone))
        print("POST %s" % LOGIN_URL)
        print("请求体（脱敏）：")
        print(json.dumps(redact_body(body, phone), ensure_ascii=False, indent=2))
        return EXIT_OK

    try:
        status, text = post_json(LOGIN_URL, body, args.timeout)
    except (urllib.error.URLError, ssl.SSLError, OSError, ValueError) as error:
        print("网络不可用（%s）：%s" % (LOGIN_URL, error), file=sys.stderr)
        return EXIT_NETWORK

    kind, result = classify_login(text)
    if kind == "sms":
        print("登录未完成（需人工完成短信/设备验证）：%s" % result, file=sys.stderr)
        return EXIT_SMS_REQUIRED
    if kind == "auth":
        print("登录失败（凭据被拒）：%s" % result, file=sys.stderr)
        return EXIT_AUTH_REJECTED
    if kind == "fail":
        print("登录失败（服务端返回错误）：%s" % result, file=sys.stderr)
        return EXIT_AUTH_REJECTED
    if kind == "bad":
        print("响应无法识别（HTTP %s）：%s" % (status, result), file=sys.stderr)
        return EXIT_BAD_RESPONSE

    payload = build_import_payload(phone, result)
    path = write_private_json(args.token_path, payload)
    print("已写入 %s（权限 600），以下为同一份 JSON，可直接粘贴导入：" % path)
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return EXIT_OK


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
