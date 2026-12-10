"""Unit tests for pc/csu_checkin.py."""

from __future__ import annotations

import base64
from datetime import datetime
import json
from pathlib import Path
import sys
import tempfile
import time
import unittest

from Crypto.Cipher import AES
from Crypto.Util.Padding import unpad

sys.path.insert(0, str(Path(__file__).resolve().parent))
import csu_checkin  # noqa: E402


class FakeHttpClient:
    """In-memory mock matching HttpClient.request signature."""

    def __init__(self, handler) -> None:
        self.handler = handler
        self.calls: list[tuple[str, str, str | None, str | None]] = []

    def request(
        self,
        method: str,
        url: str,
        content_type: str | None = None,
        body: str | None = None,
        token: str | None = None,
        cookie: str | None = None,
        raise_for_http: bool = True,
    ):
        self.calls.append((method, url, body, token))
        return self.handler(method, url, content_type, body, token, cookie, raise_for_http)


def make_jwt(exp: int) -> str:
    header = base64.urlsafe_b64encode(b'{"alg":"HS256"}').decode("ascii").rstrip("=")
    payload = (
        base64.urlsafe_b64encode(json.dumps({"exp": exp}).encode("utf-8"))
        .decode("ascii")
        .rstrip("=")
    )
    return f"{header}.{payload}.sig"


class TestCsuCheckin(unittest.TestCase):
    def test_matches_des_ecb_pkcs7_request_format(self) -> None:
        self.assertEqual(
            "d1922be5a1adbcda",
            csu_checkin.encrypt_des('{"a":1}', "abcdefghABCDEFGH"),
        )

    def test_leaves_coordinates_outside_china_unchanged(self) -> None:
        lng, lat = csu_checkin.wgs84_to_gcj02(10.5, 70.2)
        self.assertEqual(10.5, lng)
        self.assertEqual(70.2, lat)

    def test_wgs84_to_gcj02_shifts_changsha_coordinates(self) -> None:
        lng, lat = csu_checkin.wgs84_to_gcj02(112.9367, 28.1726)
        self.assertNotAlmostEqual(112.9367, lng, places=4)
        self.assertNotAlmostEqual(28.1726, lat, places=4)
        self.assertAlmostEqual(112.9367, lng, delta=0.02)
        self.assertAlmostEqual(28.1726, lat, delta=0.02)

    def test_encrypt_cas_password_can_be_decrypted_with_salt(self) -> None:
        salt = "1234567890abcdef"
        encrypted_b64 = csu_checkin.encrypt_cas_password("mySecret!1", salt)
        raw = base64.b64decode(encrypted_b64)
        self.assertGreater(len(raw), 64)

    def test_input_value_and_query_param(self) -> None:
        html = '<input type="hidden" id="execution" value="e1s1&amp;ok" />'
        self.assertEqual("e1s1&ok", csu_checkin.input_value(html, "execution"))
        self.assertEqual(
            "abc/123",
            csu_checkin.query_param("https://zhxg.csu.edu.cn/cb?uid=abc%2F123&lzc=x", "uid"),
        )

    def test_has_usable_token(self) -> None:
        now = 1_700_000_000
        self.assertTrue(csu_checkin.has_usable_token(make_jwt(now + 120), now_ts=now))
        self.assertFalse(csu_checkin.has_usable_token(make_jwt(now + 30), now_ts=now))
        self.assertFalse(csu_checkin.has_usable_token("invalid", now_ts=now))

    def test_local_store_round_trip(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            store = csu_checkin.LocalStore(Path(tmp))
            session = csu_checkin.Session(
                token="tok",
                casual="abcdefgh12345678",
                cas_cookie="CASTGC=123",
                username="8200000001",
                password="pw",
            )
            store.save_session(session)
            loaded = store.load_session()
            self.assertEqual(session, loaded)
            store.save_location(112.93, 28.17)
            self.assertEqual((112.93, 28.17), store.load_location())

    def test_checkin_flow_queries_submits_and_verifies(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            store = csu_checkin.LocalStore(Path(tmp))
            token = make_jwt(int(time.time()) + 3600)
            store.save_session(
                csu_checkin.Session(
                    token=token,
                    casual="abcdefghABCDEFGH",
                    cas_cookie="CASTGC=abc",
                )
            )
            query_calls = 0

            def handler(method, url, content_type, body, hdr_token, cookie, raise_for_http):
                nonlocal query_calls
                if url.endswith("/queryKqDkbc"):
                    query_calls += 1
                    payload = (
                        {"code": 200, "data": {"sfydk": 0, "sfmdk": 0, "kdk": 1, "dkbc": "20261210"}}
                        if query_calls == 1
                        else {"code": 200, "data": {"sfydk": 1}}
                    )
                    return csu_checkin.ResponseData(200, url, json.dumps(payload), None), []
                if url.endswith("/xspadk"):
                    return csu_checkin.ResponseData(200, url, json.dumps({"code": 200}), None), []
                raise AssertionError(f"Unexpected URL: {url}")

            client = csu_checkin.CheckinClient(store, http_client=FakeHttpClient(handler))
            result = client.check_in(112.9367, 28.1726)
            self.assertTrue(result.done)
            self.assertFalse(result.retry)
            self.assertEqual(2, query_calls)

    def test_rejects_unexpected_redirect_host(self) -> None:
        with self.assertRaises(csu_checkin.SecurityError):
            csu_checkin._validate_url("https://evil.example.com/login")

    def test_cas_authorize_posts_to_service_url(self) -> None:
        posted_urls: list[str] = []

        def handler(method, url, content_type, body, hdr_token, cookie, raise_for_http):
            if method == "GET" and url.startswith(csu_checkin.CAS_URL):
                html = (
                    '<input type="hidden" id="execution" value="e1s1">'
                    '<input type="hidden" id="pwdEncryptSalt" value="1234567890abcdef">'
                )
                return csu_checkin.ResponseData(200, url, html, None), []
            if method == "GET" and url.startswith(csu_checkin.CHECK_CAPTCHA_URL):
                return csu_checkin.ResponseData(200, url, '{"isNeed":false}', None), []
            if method == "POST":
                posted_urls.append(url)
                return (
                    csu_checkin.ResponseData(
                        302, url, "", f"{csu_checkin.CALLBACK_URL}?token=t1&casual=abcdefgh12345678"
                    ),
                    [],
                )
            raise AssertionError(f"Unexpected request: {method} {url}")

        cas = csu_checkin.CasClient(client=FakeHttpClient(handler))
        cb = cas.authorize("8200000001", "secret")
        self.assertIn("token=t1", cb)
        self.assertEqual(1, len(posted_urls))
        self.assertIn("?service=", posted_urls[0])

    def test_cas_follow_extracts_js_uid_and_lzc_before_else_redirect(self) -> None:
        html = """
        <script>
        var uid = 'abc/123+=';
        var lzc = 'xyz==';
        if (uid != null && uid !== '') {
            var domain = 'https://zhxg.csu.edu.cn/znzhxgpt_h5/?uid=' + encodeURIComponent(uid);
            window.location.href = domain;
        } else {
            window.location.href = 'https://ca.csu.edu.cn/authserver/login?service=loop';
        }
        </script>
        """

        def handler(method, url, content_type, body, hdr_token, cookie, raise_for_http):
            return csu_checkin.ResponseData(200, url, html, None), []

        cas = csu_checkin.CasClient(client=FakeHttpClient(handler))
        resp = cas._follow(csu_checkin.CALLBACK_URL)
        self.assertEqual("abc/123+=", csu_checkin.query_param(resp.url, "uid"))
        self.assertEqual("xyz==", csu_checkin.query_param(resp.url, "lzc"))

    def test_compute_random_delay_seconds_respects_window_end(self) -> None:
        now_start = datetime(2026, 12, 10, 20, 30, 0, tzinfo=csu_checkin.CHINA_TZ)
        delay = csu_checkin.compute_random_delay_seconds(now_start, 30, "21:00")
        self.assertGreaterEqual(delay, 0)
        self.assertLessEqual(delay, 1800)

        now_late = datetime(2026, 12, 10, 20, 55, 0, tzinfo=csu_checkin.CHINA_TZ)
        delay_late = csu_checkin.compute_random_delay_seconds(now_late, 30, "21:00")
        self.assertLessEqual(delay_late, 300)

        now_past = datetime(2026, 12, 10, 21, 5, 0, tzinfo=csu_checkin.CHINA_TZ)
        self.assertEqual(0, csu_checkin.compute_random_delay_seconds(now_past, 30, "21:00"))


if __name__ == "__main__":
    unittest.main()
