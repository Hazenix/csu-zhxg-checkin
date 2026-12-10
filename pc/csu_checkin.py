"""PC CLI and Windows scheduler for CSU zhxg ("智慧学工") daily check-in."""

from __future__ import annotations

import argparse
import base64
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
import getpass
import json
import logging
import math
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
from typing import Any
from urllib.parse import ParseResult, quote, unquote, urljoin, urlparse

from Crypto.Cipher import AES, DES
from Crypto.Util.Padding import pad
import requests

CAS_URL = "https://ca.csu.edu.cn/authserver/login"
CALLBACK_URL = "https://zhxg.csu.edu.cn/fdcwonsun/caslogin_h5.jsp"
SYS_URL = "https://zhxg.csu.edu.cn/znzhxgpt/basesys"
QXJ_URL = "https://zhxg.csu.edu.cn/znzhxgpt/qxj/qxj-padkglxx"
H5_LOGIN_URL = "https://zhxg.csu.edu.cn/znzhxgpt_h5/#/pages/login/entry"
CHECK_CAPTCHA_URL = "https://ca.csu.edu.cn/authserver/checkNeedCaptcha.htl"
ALLOWED_HOSTS = frozenset({"ca.csu.edu.cn", "zhxg.csu.edu.cn"})

CAS_SALT_CHARS = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678"
RANDOM_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
SCRIPT_REDIRECT_RE = re.compile(r"window\.location\.href\s*=\s*['\"]([^'\"]+)['\"]")
JS_UID_RE = re.compile(r"\bvar\s+uid\s*=\s*['\"]([^'\"]+)['\"]")
JS_LZC_RE = re.compile(r"\bvar\s+lzc\s*=\s*['\"]([^'\"]*)['\"]")
TASK_NAME = "CSU-Zhxg-Checkin"
CHINA_TZ = timezone(timedelta(hours=8))


class NeedLogin(Exception):
    """Raised when cached tokens/cookies are invalid or interactive login is required."""


class HttpFailure(Exception):
    """Raised on HTTP >= 400 responses from allowed school endpoints."""

    def __init__(self, status: int, method: str, path: str) -> None:
        super().__init__(f"HTTP {status} {method} {path}")
        self.status = status


@dataclass
class Session:
    token: str = ""
    casual: str = ""
    cas_cookie: str = ""
    username: str = ""
    password: str = ""

    def to_dict(self) -> dict[str, str]:
        return {
            "token": self.token,
            "casual": self.casual,
            "casCookie": self.cas_cookie,
            "username": self.username,
            "password": self.password,
        }

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "Session":
        return cls(
            token=str(data.get("token", "") or ""),
            casual=str(data.get("casual", "") or ""),
            cas_cookie=str(data.get("casCookie", "") or ""),
            username=str(data.get("username", "") or ""),
            password=str(data.get("password", "") or ""),
        )


@dataclass
class CheckinResult:
    done: bool
    retry: bool
    message: str


@dataclass
class ResponseData:
    status: int
    url: str
    body: str
    location: str | None


def default_data_dir() -> Path:
    base = os.environ.get("LOCALAPPDATA") or str(Path.home() / ".local" / "share")
    return Path(base) / "csu-zhxg-checkin"


def _dpapi_protect(raw: bytes) -> bytes:
    if sys.platform != "win32":
        raise RuntimeError("DPAPI is only available on Windows")
    import ctypes
    from ctypes import wintypes

    class DATA_BLOB(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_ubyte))]

    crypt32 = ctypes.windll.crypt32
    kernel32 = ctypes.windll.kernel32
    buf = (ctypes.c_ubyte * len(raw)).from_buffer_copy(raw)
    in_blob = DATA_BLOB(len(raw), buf)
    out_blob = DATA_BLOB()
    if not crypt32.CryptProtectData(
        ctypes.byref(in_blob), "csu-zhxg-checkin", None, None, None, 0x01, ctypes.byref(out_blob)
    ):
        raise ctypes.WinError()
    try:
        return ctypes.string_at(out_blob.pbData, out_blob.cbData)
    finally:
        kernel32.LocalFree(out_blob.pbData)


def _dpapi_unprotect(encrypted: bytes) -> bytes:
    if sys.platform != "win32":
        raise RuntimeError("DPAPI is only available on Windows")
    import ctypes
    from ctypes import wintypes

    class DATA_BLOB(ctypes.Structure):
        _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_ubyte))]

    crypt32 = ctypes.windll.crypt32
    kernel32 = ctypes.windll.kernel32
    buf = (ctypes.c_ubyte * len(encrypted)).from_buffer_copy(encrypted)
    in_blob = DATA_BLOB(len(encrypted), buf)
    out_blob = DATA_BLOB()
    if not crypt32.CryptUnprotectData(
        ctypes.byref(in_blob), None, None, None, None, 0x01, ctypes.byref(out_blob)
    ):
        raise ctypes.WinError()
    try:
        return ctypes.string_at(out_blob.pbData, out_blob.cbData)
    finally:
        kernel32.LocalFree(out_blob.pbData)


class LocalStore:
    """Stores encrypted credentials/tokens (DPAPI on Windows) and location config locally."""

    def __init__(self, data_dir: Path | None = None) -> None:
        self.data_dir = data_dir or default_data_dir()
        self.session_path = self.data_dir / "session.dpapi"
        self.config_path = self.data_dir / "config.json"

    def save_session(self, session: Session) -> None:
        self.data_dir.mkdir(parents=True, exist_ok=True)
        payload = json.dumps(session.to_dict(), ensure_ascii=False).encode("utf-8")
        protected = _dpapi_protect(payload) if sys.platform == "win32" else payload
        self.session_path.write_bytes(protected)

    def load_session(self) -> Session | None:
        if not self.session_path.exists():
            return None
        try:
            raw = self.session_path.read_bytes()
            plain = _dpapi_unprotect(raw) if sys.platform == "win32" else raw
            return Session.from_dict(json.loads(plain.decode("utf-8")))
        except Exception:
            return None

    def clear_session(self) -> None:
        if self.session_path.exists():
            self.session_path.unlink()

    def save_location(self, longitude: float, latitude: float) -> None:
        config = self.load_config()
        config["longitude"] = float(longitude)
        config["latitude"] = float(latitude)
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.config_path.write_text(
            json.dumps(config, ensure_ascii=False, indent=2), encoding="utf-8"
        )

    def load_location(self) -> tuple[float, float] | None:
        config = self.load_config()
        if "longitude" not in config or "latitude" not in config:
            return None
        return float(config["longitude"]), float(config["latitude"])

    def load_config(self) -> dict[str, Any]:
        if not self.config_path.exists():
            return {}
        try:
            return json.loads(self.config_path.read_text(encoding="utf-8"))
        except Exception:
            return {}


def java_url_encode(value: str) -> str:
    """Match Java URLEncoder.encode(value, 'UTF-8').replace('+', '%20')."""
    return quote(value, safe="-._*")


def query_param(url: str, key: str) -> str:
    match = re.search(rf"(?:[?&#]){re.escape(key)}=([^&#]*)", url)
    return unquote(match.group(1)) if match else ""


def random_chars(count: int, alphabet: str = RANDOM_CHARS) -> str:
    return "".join(secrets.choice(alphabet) for _ in range(count))


def input_value(html: str, element_id: str) -> str:
    tag_match = re.search(
        rf"<input\b[^>]*\bid=[\"']{re.escape(element_id)}[\"'][^>]*>",
        html,
        flags=re.IGNORECASE,
    )
    if not tag_match:
        return ""
    value_match = re.search(
        r"\bvalue=[\"']([^\"']*)[\"']", tag_match.group(0), flags=re.IGNORECASE
    )
    return value_match.group(1).replace("&amp;", "&") if value_match else ""


def has_callback_data(url: str) -> bool:
    return "uid=" in url or "token=" in url


def encrypt_des(plain: str, casual: str) -> str:
    """Encrypt JSON payload with DES/ECB/PKCS5Padding using the first 8 bytes of casual."""
    if len(casual) < 8:
        raise NeedLogin("登录密钥缺失，请重新登录")
    key = casual[:8].encode("utf-8")
    cipher = DES.new(key, DES.MODE_ECB)
    encrypted = cipher.encrypt(pad(plain.encode("utf-8"), DES.block_size))
    return encrypted.hex()


def encrypt_cas_password(password: str, salt: str) -> str:
    """Match CSU CAS authserver AES/CBC/PKCS5Padding password encryption."""
    prefix = random_chars(64, CAS_SALT_CHARS)
    iv = random_chars(16, CAS_SALT_CHARS).encode("utf-8")
    key = salt.strip().encode("utf-8")
    cipher = AES.new(key, AES.MODE_CBC, iv=iv)
    encrypted = cipher.encrypt(pad((prefix + password).encode("utf-8"), AES.block_size))
    return base64.b64encode(encrypted).decode("ascii")


def has_usable_token(token: str, now_ts: float | None = None) -> bool:
    try:
        parts = token.split(".")
        if len(parts) < 2:
            return False
        payload = parts[1] + "=" * ((4 - len(parts[1]) % 4) % 4)
        claims = json.loads(base64.urlsafe_b64decode(payload).decode("utf-8"))
        now = time.time() if now_ts is None else now_ts
        return int(claims.get("exp", 0)) > now + 60
    except Exception:
        return False


def is_success(body: dict[str, Any]) -> bool:
    return str(body.get("code")) == "200"


def is_unauthorized(body: dict[str, Any]) -> bool:
    return str(body.get("code")) in {"203", "2031", "401"}


def is_true(value: Any) -> bool:
    return value is True or str(value).lower() == "true" or str(value) == "1"


def wgs84_to_gcj02(longitude: float, latitude: float) -> tuple[float, float]:
    """Convert WGS84 coordinates to GCJ-02 coordinates used by the school H5 page."""
    if longitude < 72.004 or longitude > 137.8347 or latitude < 0.8293 or latitude > 55.8271:
        return longitude, latitude

    def transform_lat(x: float, y: float) -> float:
        value = (
            -100.0
            + 2.0 * x
            + 3.0 * y
            + 0.2 * y * y
            + 0.1 * x * y
            + 0.2 * math.sqrt(abs(x))
        )
        value += (20.0 * math.sin(6.0 * x * math.pi) + 20.0 * math.sin(2.0 * x * math.pi)) * 2.0 / 3.0
        value += (20.0 * math.sin(y * math.pi) + 40.0 * math.sin(y / 3.0 * math.pi)) * 2.0 / 3.0
        value += (160.0 * math.sin(y / 12.0 * math.pi) + 320.0 * math.sin(y * math.pi / 30.0)) * 2.0 / 3.0
        return value

    def transform_lon(x: float, y: float) -> float:
        value = (
            300.0
            + x
            + 2.0 * y
            + 0.1 * x * x
            + 0.1 * x * y
            + 0.1 * math.sqrt(abs(x))
        )
        value += (20.0 * math.sin(6.0 * x * math.pi) + 20.0 * math.sin(2.0 * x * math.pi)) * 2.0 / 3.0
        value += (20.0 * math.sin(x * math.pi) + 40.0 * math.sin(x / 3.0 * math.pi)) * 2.0 / 3.0
        value += (150.0 * math.sin(x / 12.0 * math.pi) + 300.0 * math.sin(x / 30.0 * math.pi)) * 2.0 / 3.0
        return value

    dlat = transform_lat(longitude - 105.0, latitude - 35.0)
    dlon = transform_lon(longitude - 105.0, latitude - 35.0)
    rad = latitude / 180.0 * math.pi
    sin_rad = math.sin(rad)
    magic = 1.0 - 0.00669342162296594323 * sin_rad * sin_rad
    sqrt_magic = math.sqrt(magic)
    dlat = (dlat * 180.0) / ((6335552.717000426 / (magic * sqrt_magic)) * math.pi)
    dlon = (dlon * 180.0) / ((6378245.0 / sqrt_magic) * math.cos(rad) * math.pi)
    return longitude + dlon, latitude + dlat


def _validate_url(url: str) -> ParseResult:
    parsed = urlparse(url)
    if parsed.scheme != "https" or parsed.hostname not in ALLOWED_HOSTS:
        raise SecurityError(f"Unexpected host or scheme: {url}")
    return parsed


class SecurityError(Exception):
    """Raised if a redirect points outside CSU allowed hosts."""


class HttpClient:
    """Thin HTTPS client enforcing CSU host allowlist and explicit timeouts."""

    def __init__(self, session: requests.Session | None = None) -> None:
        self.http = session or requests.Session()

    def request(
        self,
        method: str,
        url: str,
        content_type: str | None = None,
        body: str | None = None,
        token: str | None = None,
        cookie: str | None = None,
        raise_for_http: bool = True,
    ) -> tuple[ResponseData, list[str]]:
        parsed = _validate_url(url)
        headers: dict[str, str] = {}
        if content_type:
            headers["Content-Type"] = content_type
        if token is not None:
            headers["token"] = token
        if cookie:
            headers["Cookie"] = cookie

        resp = self.http.request(
            method=method,
            url=url,
            headers=headers,
            data=body.encode("utf-8") if body is not None else None,
            allow_redirects=False,
            timeout=(12, 15),
        )
        set_cookies: list[str] = []
        if hasattr(resp.raw, "headers") and hasattr(resp.raw.headers, "getlist"):
            set_cookies = resp.raw.headers.getlist("Set-Cookie")
        elif "Set-Cookie" in resp.headers:
            set_cookies = [resp.headers["Set-Cookie"]]

        location = resp.headers.get("Location")
        if raise_for_http and resp.status_code >= 400:
            raise HttpFailure(resp.status_code, method, parsed.path)
        return (
            ResponseData(
                status=resp.status_code,
                url=url,
                body=resp.text[: 128 * 1024],
                location=location,
            ),
            set_cookies,
        )


class CasClient:
    """Handles CSU CAS session renewal and username/password form authentication."""

    def __init__(self, saved_cookie: str = "", client: HttpClient | None = None) -> None:
        self.cookies: dict[str, str] = {}
        self.client = client or HttpClient()
        self._add_cookie_header(saved_cookie)

    def cookie_header(self) -> str:
        return "; ".join(f"{k}={v}" for k, v in self.cookies.items())

    def _add_cookie_header(self, header: str) -> None:
        if not header:
            return
        for part in header.split(";"):
            if "=" in part:
                name, value = part.split("=", 1)
                name = name.strip()
                if name:
                    self.cookies[name] = value.strip()

    def _request(
        self, method: str, url: str, content_type: str | None = None, body: str | None = None
    ) -> ResponseData:
        host = urlparse(url).hostname
        if host != "ca.csu.edu.cn":
            resp, _ = self.client.request(method, url, content_type=content_type, body=body)
            return resp
        resp, set_cookies = self.client.request(
            method,
            url,
            content_type=content_type,
            body=body,
            cookie=self.cookie_header() or None,
            raise_for_http=False,
        )
        for item in set_cookies:
            self._add_cookie_header(item.split(";", 1)[0])
        return resp

    def _follow(self, start_url: str) -> ResponseData:
        url = start_url
        for _ in range(10):
            if has_callback_data(url):
                return ResponseData(200, url, "", None)
            resp = self._request("GET", url)
            if resp.location:
                url = urljoin(url, resp.location)
                continue
            uid_match = JS_UID_RE.search(resp.body)
            if uid_match:
                lzc_match = JS_LZC_RE.search(resp.body)
                lzc_val = lzc_match.group(1) if lzc_match else ""
                callback_with_uid = (
                    "https://zhxg.csu.edu.cn/znzhxgpt_h5/"
                    f"?uid={java_url_encode(uid_match.group(1))}"
                    f"&lzc={java_url_encode(lzc_val)}"
                )
                return ResponseData(200, callback_with_uid, "", None)
            script = SCRIPT_REDIRECT_RE.search(resp.body)
            if script:
                url = script.group(1).replace("&amp;", "&")
                continue
            return resp
        raise NeedLogin("校园登录跳转次数过多，请手动重新登录")

    def authorize(self, username: str, password: str) -> str:
        start_url = f"{CAS_URL}?service={java_url_encode(CALLBACK_URL)}"
        resp = self._follow(start_url)
        if has_callback_data(resp.url):
            return resp.url
        if not username or not password:
            raise NeedLogin("校园登录会话已失效，请先登录或保存学号和密码")

        execution = input_value(resp.body, "execution")
        salt = input_value(resp.body, "pwdEncryptSalt")
        if not execution or not salt:
            raise NeedLogin("学校登录页已变更，请使用浏览器登录")

        captcha_resp = self._request(
            "GET", f"{CHECK_CAPTCHA_URL}?username={java_url_encode(username)}"
        )
        try:
            captcha_json = json.loads(captcha_resp.body)
            if captcha_json.get("isNeed"):
                raise NeedLogin("学校要求验证码，请运行 browser-login 在浏览器中手动登录")
        except json.JSONDecodeError as exc:
            raise NeedLogin("无法确认学校验证码状态，请使用 browser-login 手动登录") from exc

        form = (
            f"username={java_url_encode(username)}"
            f"&password={java_url_encode(encrypt_cas_password(password, salt))}"
            "&captcha=&_eventId=submit&cllt=userNameLogin&dllt=generalLogin"
            f"&lt=&execution={java_url_encode(execution)}&rememberMe=true"
        )
        submitted = self._request(
            "POST", start_url, content_type="application/x-www-form-urlencoded", body=form
        )
        if submitted.location:
            return self._follow(urljoin(start_url, submitted.location)).url
        raise NeedLogin("账号密码登录未通过，可能需要验证码、二次验证或密码有误；可尝试 browser-login")


class CheckinClient:
    """High-level CSU zhxg API client matching the Android app behavior."""

    def __init__(self, store: LocalStore, http_client: HttpClient | None = None) -> None:
        self.store = store
        self.http = http_client or HttpClient()

    def verify_credentials(self) -> Session:
        saved = self.store.load_session()
        if saved is None or not saved.username or not saved.password:
            raise NeedLogin("请先保存学号和密码")
        return self.renew(Session(username=saved.username, password=saved.password))

    def renew(self, previous: Session) -> Session:
        cas = CasClient(previous.cas_cookie, client=self.http)
        callback_url = cas.authorize(previous.username, previous.password)
        token = query_param(callback_url, "token")
        casual = query_param(callback_url, "casual")
        if not token:
            uid = query_param(callback_url, "uid")
            lzc = query_param(callback_url, "lzc")
            if not uid:
                raise NeedLogin("校园登录会话已失效，请重新登录")
            casual = random_chars(16)
            request_body = {
                "tyrzpt": "1",
                "channeld": "1",
                "yhzh": java_url_encode(java_url_encode(uid)),
                "lzc": java_url_encode(java_url_encode(lzc)),
                "caasual": casual,
            }
            try:
                resp, _ = self.http.request(
                    "POST",
                    f"{SYS_URL}/rbac-yh/login-other",
                    content_type="application/json;charset=UTF-8",
                    body=json.dumps(request_body),
                    token="",
                )
            except HttpFailure as error:
                if error.status in {400, 401, 403}:
                    raise NeedLogin("学校业务登录未通过，请重新登录") from error
                raise
            body = json.loads(resp.body)
            user = body.get("data") or {}
            token = str(user.get("token", "") or "")
        if not token or len(casual) < 8:
            raise NeedLogin("校园登录成功，但业务登录态获取失败，请重新登录")
        updated = Session(
            token=token,
            casual=casual,
            cas_cookie=cas.cookie_header(),
            username=previous.username,
            password=previous.password,
        )
        self.store.save_session(updated)
        return updated

    def _encrypted_post(self, url: str, data: dict[str, Any], session: Session) -> dict[str, Any]:
        encrypted = encrypt_des(json.dumps(data, separators=(",", ":")), session.casual)
        resp, _ = self.http.request(
            "POST",
            url,
            content_type="application/json;charset=UTF-8",
            body=json.dumps(encrypted),
            token=session.token,
        )
        return json.loads(resp.body)

    def _post_with_auth(
        self, url: str, data: dict[str, Any], session: Session
    ) -> tuple[dict[str, Any], Session]:
        try:
            body = self._encrypted_post(url, data, session)
        except HttpFailure as error:
            if error.status not in {400, 401, 403}:
                raise
            session = self.renew(session)
            body = self._encrypted_post(url, data, session)

        if is_unauthorized(body):
            session = self.renew(session)
            body = self._encrypted_post(url, data, session)
        if is_unauthorized(body):
            raise NeedLogin("学校业务登录态无效，请重新登录")
        return body, session

    def _ensure_session(self) -> Session:
        stored = self.store.load_session()
        if stored is None:
            raise NeedLogin("请先登录智慧学工")
        if has_usable_token(stored.token):
            return stored
        return self.renew(stored)

    def query_today(self) -> tuple[dict[str, Any], Session]:
        session = self._ensure_session()
        return self._post_with_auth(
            f"{QXJ_URL}/queryKqDkbc", {"paramsData": {"dklb": "PA"}}, session
        )

    def check_in(self, longitude: float, latitude: float) -> CheckinResult:
        state, session = self.query_today()
        if not is_success(state):
            return CheckinResult(
                False, True, f"读取打卡状态失败：{state.get('message', '业务接口未返回成功')}"
            )
        details = state.get("data")
        if not isinstance(details, dict):
            return CheckinResult(False, False, "学校未返回今天的打卡事项")
        if is_true(details.get("sfydk")):
            return CheckinResult(True, False, "学校显示今日已打卡")
        if is_true(details.get("sfmdk")):
            return CheckinResult(True, False, "学校显示今日无需打卡")
        if "kdk" in details and not is_true(details.get("kdk")):
            return CheckinResult(False, False, str(details.get("bkyy") or "当前不在可打卡时间"))
        batch = str(details.get("dkbc", "") or "")
        if not batch:
            return CheckinResult(False, False, "学校未返回打卡批次")

        payload = {
            "jd": longitude,
            "wd": latitude,
            "dkbc": batch,
            "dkdz": "",
        }
        submitted, session = self._post_with_auth(f"{QXJ_URL}/xspadk", payload, session)
        if not is_success(submitted):
            return CheckinResult(
                False, True, f"提交失败：{submitted.get('message', '业务接口未返回成功')}"
            )

        verified, _ = self._post_with_auth(
            f"{QXJ_URL}/queryKqDkbc", {"paramsData": {"dklb": "PA"}}, session
        )
        after = verified.get("data") if isinstance(verified, dict) else None
        if is_success(verified) and isinstance(after, dict) and is_true(after.get("sfydk")):
            return CheckinResult(True, False, f"学校显示打卡成功（批次：{batch}）")
        return CheckinResult(False, True, "提交已返回成功，待学校记录确认")


def browser_login(store: LocalStore, timeout_sec: int = 180) -> Session:
    """Open CSU H5 login page via Playwright and capture token, casual, and CAS cookies."""
    try:
        from playwright.sync_api import sync_playwright
    except ImportError as exc:
        raise RuntimeError("请先安装 playwright：pip install playwright") from exc

    previous = store.load_session() or Session()
    with sync_playwright() as pw:
        browser = None
        for channel in ("msedge", "chrome", None):
            try:
                kwargs: dict[str, Any] = {"headless": False}
                if channel:
                    kwargs["channel"] = channel
                browser = pw.chromium.launch(**kwargs)
                break
            except Exception:
                continue
        if browser is None:
            raise RuntimeError("无法启动 Edge/Chrome/Chromium 浏览器，请确认本机已安装浏览器")

        context = browser.new_context()
        page = context.new_page()
        page.goto(H5_LOGIN_URL, wait_until="domcontentloaded")
        deadline = time.time() + timeout_sec
        while time.time() < deadline:
            if page.url.startswith("https://zhxg.csu.edu.cn/znzhxgpt_h5/"):
                try:
                    raw = page.evaluate(
                        "() => { try { return JSON.stringify({token: uni.getStorageSync('token') || '', casual: uni.getStorageSync('casual') || ''}); } catch (e) { return ''; } }"
                    )
                    if raw:
                        parsed = json.loads(raw)
                        token = str(parsed.get("token", "") or "")
                        casual = str(parsed.get("casual", "") or "")
                        if token and len(casual) >= 8:
                            cookies = context.cookies(["https://ca.csu.edu.cn/"])
                            cookie_str = "; ".join(f"{c['name']}={c['value']}" for c in cookies)
                            session = Session(
                                token=token,
                                casual=casual,
                                cas_cookie=cookie_str,
                                username=previous.username,
                                password=previous.password,
                            )
                            store.save_session(session)
                            browser.close()
                            return session
                except Exception:
                    pass
            page.wait_for_timeout(1000)
        browser.close()
        raise TimeoutError("浏览器登录超时，未获取到智慧学工登录态")


def compute_random_delay_seconds(
    now: datetime,
    jitter_minutes: int,
    window_end_hhmm: str | None = None,
) -> int:
    """Compute a random delay in seconds, capped by window_end_hhmm on the same day."""
    if jitter_minutes <= 0:
        return 0
    max_seconds = jitter_minutes * 60
    if window_end_hhmm:
        hour, minute = map(int, window_end_hhmm.split(":"))
        end_dt = now.replace(hour=hour, minute=minute, second=0, microsecond=0)
        remaining = int((end_dt - now).total_seconds())
        if remaining <= 0:
            return 0
        max_seconds = min(max_seconds, remaining)
    return secrets.randbelow(max_seconds + 1)


def _validate_hhmm(time_hhmm: str) -> tuple[int, int]:
    if not re.fullmatch(r"(?:[01]\d|2[0-3]):[0-5]\d", time_hhmm):
        raise ValueError("时间格式必须为 HH:MM，例如 20:30")
    hour, minute = map(int, time_hhmm.split(":"))
    return hour, minute


def install_windows_schedule(time_hhmm: str = "21:00", jitter_minutes: int = 0) -> str:
    if sys.platform != "win32":
        raise RuntimeError("仅支持在 Windows 上注册计划任务")
    hour, minute = _validate_hhmm(time_hhmm)
    if jitter_minutes < 0 or jitter_minutes > 180:
        raise ValueError("随机延迟范围必须在 0 到 180 分钟之间")

    script_path = Path(__file__).resolve()
    python_exe = Path(sys.executable)
    pythonw_exe = python_exe.with_name("pythonw.exe")
    runner = pythonw_exe if pythonw_exe.exists() else python_exe

    args = [f'"{script_path}"', "checkin"]
    end_hhmm = ""
    if jitter_minutes > 0:
        end_dt = datetime(2000, 1, 1, hour, minute) + timedelta(minutes=jitter_minutes)
        if end_dt.day != 1:
            raise ValueError("随机窗口不能跨午夜")
        end_hhmm = end_dt.strftime("%H:%M")
        args.extend(["--jitter-minutes", str(jitter_minutes), "--random-window-end", end_hhmm])
    args.append("--retry-until-midnight")
    arg_str = " ".join(args)

    ps_script = (
        f"$action = New-ScheduledTaskAction -Execute '{runner}' -Argument '{arg_str}'; "
        f"$trigger = New-ScheduledTaskTrigger -Daily -At '{time_hhmm}'; "
        "$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable "
        "-AllowStartIfOnBatteries -DontStopIfGoingOnBatteries "
        "-ExecutionTimeLimit (New-TimeSpan -Hours 4); "
        f"Register-ScheduledTask -TaskName '{TASK_NAME}' -Action $action "
        "-Trigger $trigger -Settings $settings -Force | Out-Null"
    )
    proc = subprocess.run(
        ["powershell", "-NoProfile", "-Command", ps_script],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError((proc.stderr or proc.stdout).strip() or "注册 Windows 计划任务失败")
    if jitter_minutes > 0:
        return f"已创建每天 {time_hhmm}-{end_hhmm} 随机时间打卡的 Windows 计划任务 {TASK_NAME}"
    return f"已创建每天 {time_hhmm} 的 Windows 计划任务 {TASK_NAME}"


def remove_windows_schedule() -> str:
    if sys.platform != "win32":
        raise RuntimeError("仅支持在 Windows 上删除计划任务")
    proc = subprocess.run(
        ["schtasks", "/Delete", "/TN", TASK_NAME, "/F"],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError((proc.stderr or proc.stdout).strip() or "删除 Windows 计划任务失败")
    return proc.stdout.strip() or f"已删除 Windows 计划任务 {TASK_NAME}"


def setup_logging(data_dir: Path) -> None:
    data_dir.mkdir(parents=True, exist_ok=True)
    log_file = data_dir / "checkin.log"
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(message)s",
        handlers=[
            logging.FileHandler(log_file, encoding="utf-8"),
            logging.StreamHandler(sys.stdout),
        ],
    )


def _read_secret_from_file_or_prompt(file_path: str | None, prompt_text: str) -> str:
    if file_path:
        if file_path == "-":
            return sys.stdin.readline().rstrip("\r\n")
        return Path(file_path).read_text(encoding="utf-8").rstrip("\r\n")
    return getpass.getpass(prompt_text)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="CSU 智慧学工平安打卡 PC 端工具")
    parser.add_argument("--data-dir", type=Path, default=None, help="本地状态与加密凭据目录")
    sub = parser.add_subparsers(dest="command", required=True)

    p_login = sub.add_parser("login", help="使用学号和统一身份认证密码登录并加密保存")
    p_login.add_argument("--username", "-u", required=True, help="学号 / 工号")
    p_login.add_argument("--password-file", help="从文件读取密码（传 - 表示从标准输入读取）")
    p_login.add_argument("--no-verify", action="store_true", help="仅保存，不立即向学校验证")

    p_browser = sub.add_parser("browser-login", help="在浏览器中打开学校登录页并保存登录态")
    p_browser.add_argument("--timeout", type=int, default=180, help="等待登录超时秒数")

    p_loc = sub.add_parser("set-location", help="设置默认打卡经纬度")
    p_loc.add_argument("--lng", type=float, required=True, help="经度")
    p_loc.add_argument("--lat", type=float, required=True, help="纬度")
    p_loc.add_argument("--wgs84", action="store_true", help="将输入的 WGS84 坐标转换为 GCJ-02")

    sub.add_parser("status", help="查看本地配置和今天学校的打卡状态")

    p_checkin = sub.add_parser("checkin", help="立即执行一次平安打卡")
    p_checkin.add_argument("--lng", type=float, help="本次覆盖经度（GCJ-02）")
    p_checkin.add_argument("--lat", type=float, help="本次覆盖纬度（GCJ-02）")
    p_checkin.add_argument("--wgs84", action="store_true", help="将命令行传入坐标由 WGS84 转为 GCJ-02")
    p_checkin.add_argument(
        "--jitter-minutes",
        type=int,
        default=0,
        help="打卡前随机延迟 0..N 分钟",
    )
    p_checkin.add_argument(
        "--random-window-end",
        help="随机延迟截止时刻 HH:MM（北京时间），若已过则不延迟",
    )
    p_checkin.add_argument(
        "--retry-until-midnight",
        action="store_true",
        help="遇到临时网络/接口失败时每 5 分钟重试一次直至当日 23:59（北京时间）",
    )

    p_sched = sub.add_parser("schedule", help="注册 Windows 每天定时打卡任务")
    p_sched.add_argument("--time", default="21:00", help="每天启动时间 HH:MM（默认 21:00）")
    p_sched.add_argument(
        "--jitter-minutes",
        type=int,
        default=0,
        help="从启动时间起随机延迟的最大分钟数（如 --time 20:30 --jitter-minutes 30）",
    )

    sub.add_parser("unschedule", help="移除 Windows 每天定时打卡任务")
    sub.add_parser("clear", help="清除本机保存的登录态和账号密码")

    args = parser.parse_args(argv)
    store = LocalStore(args.data_dir)
    setup_logging(store.data_dir)
    client = CheckinClient(store)

    try:
        if args.command == "login":
            password = _read_secret_from_file_or_prompt(args.password_file, "统一身份认证密码: ")
            prev = store.load_session() or Session()
            store.save_session(
                Session(
                    token=prev.token,
                    casual=prev.casual,
                    cas_cookie=prev.cas_cookie,
                    username=args.username.strip(),
                    password=password,
                )
            )
            if not args.no_verify:
                client.verify_credentials()
                logging.info("后台账号密码验证并保存成功")
            else:
                logging.info("账号密码已加密保存到本机")
            return 0

        if args.command == "browser-login":
            browser_login(store, timeout_sec=args.timeout)
            logging.info("浏览器登录成功，已保存加密登录态")
            return 0

        if args.command == "set-location":
            lng, lat = args.lng, args.lat
            if args.wgs84:
                lng, lat = wgs84_to_gcj02(lng, lat)
            store.save_location(lng, lat)
            logging.info("已保存打卡坐标 (GCJ-02): lng=%.6f, lat=%.6f", lng, lat)
            return 0

        if args.command == "status":
            session = store.load_session()
            loc = store.load_location()
            print(f"数据目录: {store.data_dir}")
            print(f"已保存账号: {session.username if session and session.username else '无'}")
            print(f"业务 Token: {'有效' if session and has_usable_token(session.token) else '待续期/未登录'}")
            print(f"默认坐标 (GCJ-02): {f'{loc[0]:.6f}, {loc[1]:.6f}' if loc else '未设置'}")
            if session is not None:
                state, _ = client.query_today()
                data = state.get("data") if isinstance(state, dict) else None
                if isinstance(data, dict):
                    print(
                        "今日学校状态: "
                        f"sfydk={data.get('sfydk')}, sfmdk={data.get('sfmdk')}, "
                        f"kdk={data.get('kdk')}, dkbc={data.get('dkbc')}, "
                        f"bkyy={data.get('bkyy', '')}"
                    )
                else:
                    print(f"今日学校返回: {json.dumps(state, ensure_ascii=False)}")
            return 0

        if args.command == "checkin":
            if (args.lng is None) != (args.lat is None):
                raise ValueError("--lng 和 --lat 必须同时提供")
            if args.lng is not None and args.lat is not None:
                lng, lat = (
                    wgs84_to_gcj02(args.lng, args.lat) if args.wgs84 else (args.lng, args.lat)
                )
            else:
                loc = store.load_location()
                if loc is None:
                    raise ValueError("尚未设置默认打卡坐标，请先运行 set-location 或传入 --lng / --lat")
                lng, lat = loc

            if args.random_window_end:
                _validate_hhmm(args.random_window_end)
            delay_sec = compute_random_delay_seconds(
                datetime.now(CHINA_TZ), args.jitter_minutes, args.random_window_end
            )
            if delay_sec > 0:
                target_dt = datetime.now(CHINA_TZ) + timedelta(seconds=delay_sec)
                logging.info(
                    "将在 %d 秒后（约 %s）执行打卡",
                    delay_sec,
                    target_dt.strftime("%H:%M:%S"),
                )
                time.sleep(delay_sec)

            today = datetime.now(CHINA_TZ).date()
            while True:
                try:
                    result = client.check_in(lng, lat)
                    logging.info("打卡结果: done=%s retry=%s msg=%s", result.done, result.retry, result.message)
                    if result.done:
                        return 0
                    if not args.retry_until_midnight or not result.retry:
                        return 1
                except NeedLogin as err:
                    logging.error("需要重新登录: %s", err)
                    return 2
                except Exception as err:
                    logging.warning("打卡异常: %s", err)
                    if not args.retry_until_midnight:
                        return 1

                if datetime.now(CHINA_TZ).date() != today:
                    logging.error("已过当日午夜，停止重试")
                    return 1
                time.sleep(300)

        if args.command == "schedule":
            msg = install_windows_schedule(args.time, args.jitter_minutes)
            logging.info(msg)
            return 0

        if args.command == "unschedule":
            msg = remove_windows_schedule()
            logging.info(msg)
            return 0

        if args.command == "clear":
            store.clear_session()
            logging.info("已清除本机保存的账号密码和登录态")
            return 0
    except Exception as err:
        logging.error("%s", err)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
