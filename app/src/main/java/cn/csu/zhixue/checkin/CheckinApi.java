package cn.csu.zhixue.checkin;

import android.content.Context;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** Implements the school's observed H5 CAS -> business token -> encrypted check-in flow. */
final class CheckinApi {
    private static final String CAS = "https://ca.csu.edu.cn/authserver/login";
    private static final String CALLBACK = "https://zhxg.csu.edu.cn/fdcwonsun/caslogin_h5.jsp";
    // The deployed CSU reverse proxy serves these APIs under /znzhxgpt.
    // /gw in the public H5 bundle currently responds HTTP 405 on this host.
    private static final String SYS = "https://zhxg.csu.edu.cn/znzhxgpt/basesys";
    private static final String QXJ = "https://zhxg.csu.edu.cn/znzhxgpt/qxj/qxj-padkglxx";
    private static final String SERVICE = CAS + "?service=";
    private static final Pattern SCRIPT_REDIRECT = Pattern.compile(
            "window\\.location\\.href\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern JS_UID = Pattern.compile("\\bvar\\s+uid\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern JS_LZC = Pattern.compile("\\bvar\\s+lzc\\s*=\\s*['\"]([^'\"]*)['\"]");
    private static final String RANDOM_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    static final class NeedLogin extends Exception {
        NeedLogin(String message) { super(message); }
    }

    static final class Result {
        final boolean done;
        final boolean retry;
        final String message;

        Result(boolean done, boolean retry, String message) {
            this.done = done;
            this.retry = retry;
            this.message = message;
        }
    }

    private CheckinApi() {}

    static void verifyCredentials(Context context) throws Exception {
        AuthStore.Session saved = AuthStore.load(context);
        if (saved == null || saved.username.isEmpty() || saved.password.isEmpty()) {
            throw new NeedLogin("请先保存学号和密码");
        }
        // Ignore existing CAS cookies so this actually verifies password based renewal.
        renew(context, new AuthStore.Session("", "", "", saved.username, saved.password));
    }

    static Result checkIn(Context context, double longitude, double latitude) throws Exception {
        AuthStore.Session stored = AuthStore.load(context);
        if (stored == null) throw new NeedLogin("请先在应用内登录智慧学工");
        if (!hasUsableToken(stored.token)) {
            CheckinSchedule.setStatus(context, "登录态已过期，正在向学校重新登录");
        }
        AuthStore.Session session = hasUsableToken(stored.token)
                ? stored : renew(context, stored);
        CheckinSchedule.setStatus(context, "正在查询今天的打卡状态");
        JSONObject state;
        try {
            state = encryptedPost(QXJ + "/queryKqDkbc", new JSONObject()
                    .put("paramsData", new JSONObject().put("dklb", "PA")), session);
        } catch (HttpFailure error) {
            if (error.status != 400 && error.status != 401 && error.status != 403) throw error;
            CheckinSchedule.setStatus(context, "学校要求重新登录，正在更新登录态");
            session = renew(context, session);
            state = encryptedPost(QXJ + "/queryKqDkbc", new JSONObject()
                    .put("paramsData", new JSONObject().put("dklb", "PA")), session);
        }
        if (isUnauthorized(state)) {
            CheckinSchedule.setStatus(context, "学校要求重新登录，正在更新登录态");
            session = renew(context, session);
            state = encryptedPost(QXJ + "/queryKqDkbc", new JSONObject()
                    .put("paramsData", new JSONObject().put("dklb", "PA")), session);
        }
        if (isUnauthorized(state)) throw new NeedLogin("学校业务登录态无效，请在应用内重新登录");
        if (!isSuccess(state)) return new Result(false, true,
                "读取打卡状态失败：" + state.optString("message", "业务接口未返回成功"));
        JSONObject details = state.optJSONObject("data");
        if (details == null) return new Result(false, false, "学校未返回今天的打卡事项");
        if (isTrue(details.opt("sfydk"))) return new Result(true, false, "学校显示今日已打卡");
        if (isTrue(details.opt("sfmdk"))) return new Result(true, false, "学校显示今日无需打卡");
        if (details.has("kdk") && !isTrue(details.opt("kdk"))) return new Result(false, false,
                details.optString("bkyy", "当前不在可打卡时间"));
        String batch = details.optString("dkbc", "");
        if (batch.isEmpty()) return new Result(false, false, "学校未返回打卡批次");

        JSONObject payload = new JSONObject().put("jd", longitude).put("wd", latitude)
                .put("dkbc", batch).put("dkdz", "");
        CheckinSchedule.setStatus(context, "正在提交平安打卡");
        JSONObject submitted;
        try {
            submitted = encryptedPost(QXJ + "/xspadk", payload, session);
        } catch (HttpFailure error) {
            if (error.status != 400 && error.status != 401 && error.status != 403) throw error;
            session = renew(context, session);
            submitted = encryptedPost(QXJ + "/xspadk", payload, session);
        }
        if (isUnauthorized(submitted)) {
            session = renew(context, session);
            submitted = encryptedPost(QXJ + "/xspadk", payload, session);
        }
        if (isUnauthorized(submitted)) throw new NeedLogin("学校业务登录态无效，请在应用内重新登录");
        if (!isSuccess(submitted)) return new Result(false, true,
                "提交失败：" + submitted.optString("message", "业务接口未返回成功"));
        // The response can precede persistence; verify today's record before marking done.
        CheckinSchedule.setStatus(context, "提交已返回成功，正在确认学校记录");
        JSONObject verified = encryptedPost(QXJ + "/queryKqDkbc", new JSONObject()
                .put("paramsData", new JSONObject().put("dklb", "PA")), session);
        JSONObject after = verified.optJSONObject("data");
        return isSuccess(verified) && after != null && isTrue(after.opt("sfydk"))
                ? new Result(true, false, "学校显示打卡成功")
                : new Result(false, true, "提交已返回成功，待学校记录确认");
    }

    private static AuthStore.Session renew(Context context, AuthStore.Session previous) throws Exception {
        CasClient client = new CasClient(previous.casCookie);
        String callbackUrl = client.authorize(previous.username, previous.password);
        String token = queryParam(callbackUrl, "token");
        String casual = queryParam(callbackUrl, "casual");
        if (token.isEmpty()) {
            String uid = queryParam(callbackUrl, "uid");
            String lzc = queryParam(callbackUrl, "lzc");
            if (uid.isEmpty()) throw new NeedLogin("校园登录会话已失效，请在应用内重新登录");
            casual = random(16);
            JSONObject request = new JSONObject().put("tyrzpt", "1").put("channeld", "1")
                    .put("yhzh", encode(encode(uid))).put("lzc", encode(encode(lzc)))
                    .put("caasual", casual);
            Response response;
            try {
                response = http("POST", SYS + "/rbac-yh/login-other",
                        "application/json;charset=UTF-8", request.toString(), "");
            } catch (HttpFailure error) {
                if (error.status == 400 || error.status == 401 || error.status == 403) {
                    throw new NeedLogin("学校业务登录未通过，请在应用内手动登录");
                }
                throw error;
            }
            JSONObject body = new JSONObject(response.body);
            JSONObject user = body.optJSONObject("data");
            token = user == null ? "" : user.optString("token", "");
        }
        if (token.isEmpty() || casual.length() < 8) {
            throw new NeedLogin("校园登录成功，但业务登录态获取失败，请重新登录");
        }
        AuthStore.Session next = new AuthStore.Session(token, casual, client.cookie(),
                previous.username, previous.password);
        AuthStore.save(context, next);
        return next;
    }

    private static JSONObject encryptedPost(String url, JSONObject data,
            AuthStore.Session session) throws Exception {
        if (session.casual.length() < 8) throw new NeedLogin("登录密钥缺失，请重新登录");
        String encrypted = encryptDes(data.toString(), session.casual);
        Response response = http("POST", url, "application/json;charset=UTF-8",
                JSONObject.quote(encrypted), session.token);
        return new JSONObject(response.body);
    }

    static String encryptDes(String plain, String casual) throws Exception {
        // The H5 client uses CryptoJS DES/ECB/Pkcs7 and the first eight bytes of casual.
        Cipher cipher = Cipher.getInstance("DES/ECB/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(
                casual.substring(0, 8).getBytes(StandardCharsets.UTF_8), "DES"));
        byte[] bytes = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) hex.append(String.format("%02x", value & 0xff));
        return hex.toString();
    }

    private static boolean hasUsableToken(String token) {
        try {
            String[] parts = token.split("\\.");
            JSONObject claims = new JSONObject(new String(Base64.decode(parts[1],
                    Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8));
            return claims.optLong("exp", 0) > System.currentTimeMillis() / 1000 + 60;
        } catch (Exception error) {
            return false;
        }
    }

    private static boolean isSuccess(JSONObject body) {
        return "200".equals(String.valueOf(body.opt("code")));
    }

    private static boolean isUnauthorized(JSONObject body) {
        String code = String.valueOf(body.opt("code"));
        return "203".equals(code) || "2031".equals(code) || "401".equals(code);
    }

    private static boolean isTrue(Object value) {
        return Boolean.TRUE.equals(value) || "1".equals(String.valueOf(value))
                || "true".equalsIgnoreCase(String.valueOf(value));
    }

    private static String random(int count) {
        SecureRandom generator = new SecureRandom();
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) result.append(RANDOM_CHARS.charAt(
                generator.nextInt(RANDOM_CHARS.length())));
        return result.toString();
    }

    private static String encode(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    }

    private static String queryParam(String url, String key) throws Exception {
        Matcher match = Pattern.compile("(?:[?&#])" + Pattern.quote(key) + "=([^&#]*)")
                .matcher(url);
        return match.find() ? URLDecoder.decode(match.group(1), "UTF-8") : "";
    }

    private static final class CasClient {
        private final Map<String, String> cookies = new LinkedHashMap<>();

        CasClient(String savedCookie) {
            addCookieHeader(savedCookie);
        }

        String cookie() {
            StringBuilder value = new StringBuilder();
            for (Map.Entry<String, String> entry : cookies.entrySet()) {
                if (value.length() > 0) value.append("; ");
                value.append(entry.getKey()).append('=').append(entry.getValue());
            }
            return value.toString();
        }

        String authorize(String username, String password) throws Exception {
            String url = SERVICE + encode(CALLBACK);
            Response response = follow(url);
            if (hasCallbackData(response.url)) return response.url;
            if (username.isEmpty() || password.isEmpty()) {
                throw new NeedLogin("校园登录会话已失效，请在应用内重新登录");
            }
            String execution = inputValue(response.body, "execution");
            String salt = inputValue(response.body, "pwdEncryptSalt");
            if (execution.isEmpty() || salt.isEmpty()) {
                throw new NeedLogin("学校登录页已变更，请在应用内重新登录");
            }
            Response captcha = request("GET", "https://ca.csu.edu.cn/authserver/checkNeedCaptcha.htl?username="
                    + encode(username), null, null);
            try {
                if (new JSONObject(captcha.body).optBoolean("isNeed")) {
                    throw new NeedLogin("学校要求验证码，请在应用内手动重新登录");
                }
            } catch (org.json.JSONException ignored) {
                throw new NeedLogin("无法确认学校验证码状态，请在应用内手动重新登录");
            }
            String form = "username=" + encode(username) + "&password="
                    + encode(encryptCasPassword(password, salt))
                    + "&captcha=&_eventId=submit&cllt=userNameLogin&dllt=generalLogin"
                    + "&lt=&execution=" + encode(execution) + "&rememberMe=true";
            Response submitted = request("POST", url, "application/x-www-form-urlencoded", form);
            if (submitted.location != null) {
                return follow(new URL(new URL(url), submitted.location).toString()).url;
            }
            throw new NeedLogin("账号密码登录未通过，可能需要验证码或二次验证；请在应用内手动登录");
        }

        private Response follow(String start) throws Exception {
            String url = start;
            for (int i = 0; i < 10; i++) {
                if (hasCallbackData(url)) return new Response(200, url, "", null);
                Response response = request("GET", url, null, null);
                if (response.location != null) {
                    url = new URL(new URL(url), response.location).toString();
                    continue;
                }
                Matcher uidMatch = JS_UID.matcher(response.body);
                if (uidMatch.find()) {
                    Matcher lzcMatch = JS_LZC.matcher(response.body);
                    String lzc = lzcMatch.find() ? lzcMatch.group(1) : "";
                    String callbackWithUid = "https://zhxg.csu.edu.cn/znzhxgpt_h5/?uid="
                            + encode(uidMatch.group(1)) + "&lzc=" + encode(lzc);
                    return new Response(200, callbackWithUid, "", null);
                }
                Matcher script = SCRIPT_REDIRECT.matcher(response.body);
                if (script.find()) {
                    url = script.group(1).replace("&amp;", "&");
                    continue;
                }
                return response;
            }
            throw new NeedLogin("校园登录跳转次数过多，请手动重新登录");
        }

        private Response request(String method, String url, String type, String body) throws Exception {
            if (!"ca.csu.edu.cn".equals(new URL(url).getHost())) {
                Response response = http(method, url, type, body, null);
                return response;
            }
            HttpURLConnection connection = open(method, url, type);
            if (!cookies.isEmpty()) connection.setRequestProperty("Cookie", cookie());
            write(connection, body);
            int status = connection.getResponseCode();
            for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) {
                if ("Set-Cookie".equalsIgnoreCase(header.getKey())) {
                    for (String value : header.getValue()) addCookieHeader(value.split(";", 2)[0]);
                }
            }
            String location = connection.getHeaderField("Location");
            String responseBody = read(connection);
            connection.disconnect();
            return new Response(status, url, responseBody, location);
        }

        private void addCookieHeader(String header) {
            if (header == null) return;
            for (String part : header.split(";")) {
                int equals = part.indexOf('=');
                if (equals > 0) cookies.put(part.substring(0, equals).trim(),
                        part.substring(equals + 1).trim());
            }
        }
    }

    private static boolean hasCallbackData(String url) {
        return url.contains("uid=") || url.contains("token=");
    }

    private static String inputValue(String html, String id) {
        Matcher tag = Pattern.compile("<input\\b[^>]*\\bid=[\"']" + Pattern.quote(id)
                + "[\"'][^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        if (!tag.find()) return "";
        Matcher value = Pattern.compile("\\bvalue=[\"']([^\"']*)[\"']",
                Pattern.CASE_INSENSITIVE).matcher(tag.group());
        return value.find() ? value.group(1).replace("&amp;", "&") : "";
    }

    private static String encryptCasPassword(String password, String salt) throws Exception {
        String chars = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678";
        SecureRandom random = new SecureRandom();
        StringBuilder prefix = new StringBuilder(64);
        StringBuilder iv = new StringBuilder(16);
        for (int i = 0; i < 64; i++) prefix.append(chars.charAt(random.nextInt(chars.length())));
        for (int i = 0; i < 16; i++) iv.append(chars.charAt(random.nextInt(chars.length())));
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(salt.trim().getBytes(StandardCharsets.UTF_8), "AES"),
                new javax.crypto.spec.IvParameterSpec(iv.toString().getBytes(StandardCharsets.UTF_8)));
        return Base64.encodeToString(cipher.doFinal((prefix + password).getBytes(StandardCharsets.UTF_8)),
                Base64.NO_WRAP);
    }

    private static Response http(String method, String url, String type, String body, String token)
            throws Exception {
        HttpURLConnection connection = open(method, url, type);
        if (token != null) connection.setRequestProperty("token", token);
        write(connection, body);
        int status = connection.getResponseCode();
        String location = connection.getHeaderField("Location");
        String responseBody = read(connection);
        connection.disconnect();
        if (status >= 400) throw new HttpFailure(status, method, new URL(url).getPath());
        return new Response(status, url, responseBody, location);
    }

    private static HttpURLConnection open(String method, String url, String type) throws Exception {
        URL parsed = new URL(url);
        String host = parsed.getHost();
        if (!"https".equals(parsed.getProtocol()) || !("ca.csu.edu.cn".equals(host)
                || "zhxg.csu.edu.cn".equals(host))) throw new SecurityException("Unexpected login host");
        HttpURLConnection connection = (HttpURLConnection) parsed.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(15000);
        if (type != null) connection.setRequestProperty("Content-Type", type);
        return connection;
    }

    private static void write(HttpURLConnection connection, String body) throws Exception {
        if (body == null) return;
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream stream = connection.getOutputStream()) { stream.write(bytes); }
    }

    private static String read(HttpURLConnection connection) throws Exception {
        InputStream source = connection.getResponseCode() >= 400
                ? connection.getErrorStream() : connection.getInputStream();
        if (source == null) return "";
        try (InputStream stream = source; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = stream.read(buffer)) >= 0 && output.size() < 128 * 1024) {
                output.write(buffer, 0, count);
            }
            return output.toString("UTF-8");
        }
    }

    private static final class Response {
        final int status;
        final String url;
        final String body;
        final String location;
        Response(int status, String url, String body, String location) {
            this.status = status;
            this.url = url;
            this.body = body;
            this.location = location;
        }
    }

    private static final class HttpFailure extends Exception {
        final int status;
        HttpFailure(int status, String method, String path) {
            super("HTTP " + status + " " + method + " " + path);
            this.status = status;
        }
    }
}
