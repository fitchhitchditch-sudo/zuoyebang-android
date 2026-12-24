package com.lzu.cxhw;

import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 雨课堂原生登录模块（基于开源社区验证的 WebSocket 扫码 + /pc/web_login 协议）：
 *  1) 连接 wss://<host>/wsapp/（后台线程保活，切到微信扫一扫也不会断线）
 *  2) 发送 {"op":"requestlogin","role":"web","version":1.4,"type":"qrcode","from":"web"}
 *  3) 收到 ticket 后下载二维码图片
 *  4) 用户扫码确认后，收到 UserID / Auth，再 POST /pc/web_login 换取 sessionid
 *  5) 另提供直接粘贴 sessionid / Cookie 校验登录能力
 */
public final class YuketangAuth {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final SecureRandom RNG = new SecureRandom();

    public static final class AuthResult {
        public boolean ok;
        public String host = "";
        public String cookie = "";
        public String userName = "";
        public String userAvatar = "";
        public String error = "";
    }

    public interface QrListener {
        void onStatus(String text);
        void onQrReady(byte[] imageBytes, int expireSeconds);
        void onSuccess(AuthResult result);
        void onError(String message);
    }

    public static final class QrSession {
        volatile boolean cancelled = false;
        volatile Socket socket;
        Thread worker;
        Thread pinger;

        public void cancel() {
            cancelled = true;
            Socket s = socket;
            socket = null;
            if (s != null) {
                try {
                    s.close();
                } catch (Exception ignored) {
                }
            }
            if (pinger != null) {
                pinger.interrupt();
            }
            if (worker != null) {
                worker.interrupt();
            }
        }
    }

    private YuketangAuth() {
    }

    public static String normalizeHost(String host) {
        String h = host == null ? "" : host.trim().toLowerCase(Locale.US);
        if (h.startsWith("https://")) {
            h = h.substring(8);
        } else if (h.startsWith("http://")) {
            h = h.substring(7);
        }
        int slash = h.indexOf('/');
        if (slash > 0) {
            h = h.substring(0, slash);
        }
        if (h.length() == 0) {
            h = YuketangClient.HOST_STANDARD;
        }
        return h;
    }

    public static String xtbzFor(String host) {
        String h = normalizeHost(host);
        if (h.contains("changjiang") || h.contains("pro.") || h.contains("huanghe")) {
            return "cloud";
        }
        return "ykt";
    }

    public static QrSession startQrLogin(final String rawHost, final QrListener listener) {
        final String host = normalizeHost(rawHost);
        final QrSession session = new QrSession();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                runQrLoop(session, host, listener);
            }
        }, "ykt-qr");
        t.setDaemon(true);
        session.worker = t;
        t.start();
        return session;
    }

    private static void runQrLoop(final QrSession session, final String host, final QrListener listener) {
        Socket sock = null;
        boolean finished = false;
        try {
            if (listener != null) {
                listener.onStatus("正在连接 " + host + " 获取二维码…");
            }
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            SSLSocket ssl = (SSLSocket) factory.createSocket(host, 443);
            ssl.setSoTimeout(75000);
            ssl.startHandshake();
            sock = ssl;
            session.socket = sock;
            if (session.cancelled) {
                return;
            }

            final OutputStream rawOut = sock.getOutputStream();
            final Object writeLock = new Object();
            InputStream rawIn = new BufferedInputStream(sock.getInputStream());

            byte[] keyBytes = new byte[16];
            RNG.nextBytes(keyBytes);
            String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);
            String req = "GET /wsapp/ HTTP/1.1\r\n"
                    + "Host: " + host + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "Origin: https://" + host + "\r\n"
                    + "User-Agent: " + Http.UA_PC + "\r\n\r\n";
            synchronized (writeLock) {
                rawOut.write(req.getBytes(UTF8));
                rawOut.flush();
            }

            String header = readHttpHeaders(rawIn);
            String statusLine = header.split("\r\n", 2)[0];
            Logx.i("ykt ws handshake[" + host + "]: " + statusLine);
            if (!statusLine.contains(" 101")) {
                if (listener != null && !session.cancelled) {
                    listener.onError("雨课堂登录服务连接失败（" + statusLine + "）");
                }
                finished = true;
                return;
            }

            JSONObject reqLogin = new JSONObject();
            reqLogin.put("op", "requestlogin");
            reqLogin.put("role", "web");
            reqLogin.put("version", 1.4);
            reqLogin.put("type", "qrcode");
            reqLogin.put("from", "web");
            sendWsFrame(rawOut, writeLock, 0x1, reqLogin.toString().getBytes(UTF8));

            // 后台每 18 秒发一次 Ping，防止切去微信扫码时系统/NAT 断开长连接
            Thread pinger = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (!session.cancelled && session.socket != null) {
                        try {
                            Thread.sleep(18000L);
                        } catch (InterruptedException e) {
                            break;
                        }
                        if (session.cancelled || session.socket == null) {
                            break;
                        }
                        try {
                            sendWsFrame(rawOut, writeLock, 0x9, new byte[0]);
                        } catch (Exception e) {
                            break;
                        }
                    }
                }
            }, "ykt-qr-ping");
            pinger.setDaemon(true);
            session.pinger = pinger;
            pinger.start();

            ByteArrayOutputStream frag = new ByteArrayOutputStream();
            while (!session.cancelled) {
                int b0 = rawIn.read();
                if (b0 < 0) {
                    break;
                }
                int b1 = rawIn.read();
                if (b1 < 0) {
                    break;
                }
                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                if (len == 126) {
                    len = ((readByte(rawIn) & 0xFFL) << 8) | (readByte(rawIn) & 0xFFL);
                } else if (len == 127) {
                    len = 0L;
                    for (int i = 0; i < 8; i++) {
                        len = (len << 8) | (readByte(rawIn) & 0xFFL);
                    }
                }
                if (len < 0 || len > 4 * 1024 * 1024) {
                    throw new IOException("ws frame too large: " + len);
                }
                byte[] maskKey = null;
                if (masked) {
                    maskKey = new byte[4];
                    readFully(rawIn, maskKey);
                }
                byte[] payload = new byte[(int) len];
                readFully(rawIn, payload);
                if (masked && maskKey != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] = (byte) (payload[i] ^ maskKey[i & 3]);
                    }
                }

                if (opcode == 0x8) {
                    break;
                } else if (opcode == 0x9) {
                    sendWsFrame(rawOut, writeLock, 0xA, payload);
                    continue;
                } else if (opcode == 0xA) {
                    continue;
                } else if (opcode == 0x1 || opcode == 0x0) {
                    frag.write(payload);
                    if (!fin) {
                        continue;
                    }
                    String msg = new String(frag.toByteArray(), UTF8);
                    frag.reset();
                    boolean done = handleWsMessage(session, host, msg, listener);
                    if (done) {
                        finished = true;
                        break;
                    }
                }
            }
        } catch (Exception e) {
            if (!session.cancelled && !finished) {
                Logx.w("ykt ws err[" + host + "]: " + e);
                if (listener != null) {
                    listener.onError("二维码已过期或网络断开，请点刷新二维码");
                }
                finished = true;
            }
        } finally {
            session.cancelled = true;
            if (session.pinger != null) {
                session.pinger.interrupt();
            }
            if (sock != null) {
                try {
                    sock.close();
                } catch (Exception ignored) {
                }
            }
            if (session.socket == sock) {
                session.socket = null;
            }
            if (!finished && listener != null) {
                listener.onError("二维码已过期或连接断开，请点击刷新二维码");
            }
        }
    }

    private static boolean handleWsMessage(QrSession session, String host, String msg, QrListener listener) {
        try {
            JSONObject o = new JSONObject(msg);
            String op = o.optString("op", "");
            String ticket = o.optString("ticket", "");
            if (ticket != null && ticket.length() > 0 && ticket.startsWith("http")) {
                int expire = o.optInt("expire_seconds", 60);
                Logx.i("ykt ws ticket received[" + host + "] expire=" + expire);
                if (listener != null) {
                    listener.onStatus("正在下载登录二维码…");
                }
                byte[] img = downloadBytes(ticket);
                if (session.cancelled) {
                    return true;
                }
                if (img == null || img.length < 100) {
                    if (listener != null) {
                        listener.onError("二维码图片下载失败，请点击刷新重试");
                    }
                    return true;
                }
                if (listener != null) {
                    listener.onQrReady(img, expire > 0 ? expire : 60);
                }
                return false;
            }

            String auth = firstNonEmpty(o.optString("Auth", ""), o.optString("auth", ""));
            String uid = firstNonEmpty(optStr(o, "UserID"), optStr(o, "user_id"));
            boolean isLoginMsg = "loginsuccess".equalsIgnoreCase(op)
                    || o.has("subscribe_status")
                    || (auth.length() > 0 && uid.length() > 0);
            if (isLoginMsg && auth.length() > 0 && uid.length() > 0) {
                Logx.i("ykt ws scan ok[" + host + "] op=" + op + ", exchanging web_login");
                if (listener != null) {
                    listener.onStatus("扫码成功，正在换取登录凭证…");
                }
                AuthResult res = exchangeWebLogin(host, uid, auth);
                if (session.cancelled) {
                    return true;
                }
                if (listener != null) {
                    if (res.ok) {
                        listener.onSuccess(res);
                    } else {
                        listener.onError(res.error);
                    }
                }
                return true;
            }

            if (o.has("subscribe_status") && auth.length() == 0) {
                if (listener != null) {
                    listener.onStatus("已扫描，请在手机微信上点「确认登录」…");
                }
            }
        } catch (Exception e) {
            Logx.w("ykt ws parse err: " + e);
        }
        return false;
    }

    public static AuthResult exchangeWebLogin(String rawHost, String userIdStr, String auth) {
        String host = normalizeHost(rawHost);
        String baseUrl = "https://" + host;
        AuthResult out = new AuthResult();
        out.host = host;

        if (userIdStr == null || userIdStr.trim().length() == 0 || auth == null || auth.trim().length() == 0) {
            out.error = "扫码返回的身份参数不完整，请刷新二维码重试";
            return out;
        }

        LinkedHashMap<String, String> jar = new LinkedHashMap<String, String>();
        // Step A: 先 GET /web 拿 csrftoken
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(baseUrl + "/web").openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", Http.UA_PC);
            c.getResponseCode();
            collectSetCookies(c, jar);
            c.disconnect();
        } catch (Exception e) {
            Logx.w("ykt preflight /web failed: " + e);
        }

        // Step B: POST /pc/web_login 换取 sessionid
        try {
            JSONObject body = new JSONObject();
            String uidTrim = userIdStr.trim();
            try {
                body.put("UserID", Long.parseLong(uidTrim));
            } catch (NumberFormatException ignored) {
                body.put("UserID", uidTrim);
            }
            body.put("Auth", auth.trim());
            byte[] payload = body.toString().getBytes(UTF8);

            String curUrl = baseUrl + "/pc/web_login";
            int lastCode = 0;
            String lastBody = "";
            for (int hop = 0; hop < 4; hop++) {
                HttpURLConnection c = (HttpURLConnection) new URL(curUrl).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent", Http.UA_PC);
                c.setRequestProperty("Accept", "application/json, text/plain, */*");
                c.setRequestProperty("Accept-Encoding", "gzip");
                c.setRequestProperty("Origin", baseUrl);
                c.setRequestProperty("Referer", baseUrl + "/web");
                c.setRequestProperty("xtbz", xtbzFor(host));
                String csrf = jar.get("csrftoken");
                if (csrf != null && csrf.length() > 0) {
                    c.setRequestProperty("X-CSRFToken", csrf);
                    c.setRequestProperty("x-csrftoken", csrf);
                }
                String ck = serializeJar(jar);
                if (ck.length() > 0) {
                    c.setRequestProperty("Cookie", ck);
                }
                if (hop == 0) {
                    c.setRequestMethod("POST");
                    c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                    c.setDoOutput(true);
                    c.setFixedLengthStreamingMode(payload.length);
                    OutputStream os = c.getOutputStream();
                    os.write(payload);
                    os.flush();
                    os.close();
                } else {
                    c.setRequestMethod("GET");
                }
                lastCode = c.getResponseCode();
                collectSetCookies(c, jar);
                String loc = c.getHeaderField("Location");
                InputStream is = lastCode >= 400 ? c.getErrorStream() : c.getInputStream();
                lastBody = readHttpBody(is, c.getContentEncoding());
                c.disconnect();
                if (lastCode >= 300 && lastCode < 400 && loc != null && loc.length() > 0) {
                    curUrl = new URL(new URL(curUrl), loc).toString();
                    continue;
                }
                break;
            }
            Logx.i("ykt web_login[" + host + "] HTTP " + lastCode + " cookies=" + jar.keySet());
            String sid = jar.get("sessionid");
            if (sid == null || sid.length() == 0) {
                String msg = "";
                try {
                    JSONObject o = new JSONObject(lastBody);
                    msg = firstNonEmpty(o.optString("msg", ""), o.optString("errmsg", ""), o.optString("message", ""));
                } catch (Exception ignored) {
                }
                out.error = "雨课堂未返回 sessionid（HTTP " + lastCode + (msg.length() > 0 ? "，" + msg : "") + "）。请确认是否选对了学校版本（雨课堂/长江/荷塘/黄河）";
                return out;
            }
        } catch (Exception e) {
            Logx.w("ykt web_login err[" + host + "]: " + e);
            out.error = "换取登录凭证失败：" + e.getClass().getSimpleName();
            return out;
        }

        // Step C: 校验并读取用户名/头像/university_id
        return verifyCookieJar(host, jar);
    }

    public static AuthResult verifySessionInput(String rawHost, String rawInput) {
        String host = normalizeHost(rawHost);
        AuthResult out = new AuthResult();
        out.host = host;

        String s = rawInput == null ? "" : rawInput.trim();
        if (s.length() == 0) {
            out.error = "请先粘贴 sessionid 或完整 Cookie";
            return out;
        }
        if (s.toLowerCase(Locale.US).startsWith("cookie:")) {
            s = s.substring(7).trim();
        }
        LinkedHashMap<String, String> jar = new LinkedHashMap<String, String>();
        if (!s.contains("=")) {
            jar.put("sessionid", s.replace("\r", "").replace("\n", "").trim());
        } else {
            for (String part : s.split("[;\r\n]+")) {
                String kv = part.trim();
                int eq = kv.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = kv.substring(0, eq).trim();
                String v = kv.substring(eq + 1).trim();
                if (k.length() > 0 && v.length() > 0) {
                    jar.put(k, v);
                }
            }
        }
        String sid = jar.get("sessionid");
        if (sid == null || sid.length() == 0) {
            out.error = "没找到 sessionid，请直接粘贴 sessionid 的值，或包含 sessionid=... 的完整 Cookie";
            return out;
        }
        if (!jar.containsKey("csrftoken")) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL("https://" + host + "/web").openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                c.setRequestMethod("GET");
                c.setRequestProperty("User-Agent", Http.UA_PC);
                c.getResponseCode();
                collectSetCookies(c, jar);
                c.disconnect();
            } catch (Exception ignored) {
            }
        }
        return verifyCookieJar(host, jar);
    }

    private static AuthResult verifyCookieJar(String host, LinkedHashMap<String, String> jar) {
        String baseUrl = "https://" + host;
        AuthResult out = new AuthResult();
        out.host = host;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(baseUrl + "/v2/api/web/userinfo").openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(15000);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", Http.UA_PC);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            c.setRequestProperty("Accept-Encoding", "gzip");
            c.setRequestProperty("Origin", baseUrl);
            c.setRequestProperty("Referer", baseUrl + "/v2/web/index");
            c.setRequestProperty("xtbz", xtbzFor(host));
            c.setRequestProperty("x-client", "web");
            String sid = jar.get("sessionid");
            if (sid != null && sid.length() > 0) {
                c.setRequestProperty("sessionid", sid);
            }
            String csrf = jar.get("csrftoken");
            if (csrf != null && csrf.length() > 0) {
                c.setRequestProperty("X-CSRFToken", csrf);
                c.setRequestProperty("x-csrftoken", csrf);
            }
            c.setRequestProperty("Cookie", serializeJar(jar));
            int code = c.getResponseCode();
            collectSetCookies(c, jar);
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = readHttpBody(is, c.getContentEncoding());
            Logx.i("ykt verify[" + host + "] HTTP " + code + " len=" + body.length() + " cookies=" + jar.keySet());
            if (code == 401 || code == 403) {
                out.error = "凭证已过期或区域选错（HTTP " + code + "），请检查是否选对了雨课堂/长江/荷塘/黄河";
                return out;
            }
            if (code < 200 || code >= 300) {
                out.error = "验证失败（HTTP " + code + "），请稍后重试";
                return out;
            }
            JSONObject o = new JSONObject(body);
            int err = o.optInt("errcode", 0);
            if (err != 0) {
                String msg = firstNonEmpty(o.optString("errmsg", ""), o.optString("msg", ""));
                out.error = "凭证无效或已过期（" + err + (msg.length() > 0 ? "：" + msg : "") + "）";
                return out;
            }
            JSONObject data = o.optJSONObject("data");
            if (data != null) {
                out.userName = firstNonEmpty(data.optString("name", ""), data.optString("nickname", ""), data.optString("school_number", ""));
                String avatar = firstNonEmpty(data.optString("avatar", ""), data.optString("avatar_96", ""));
                if (avatar.startsWith("//")) {
                    avatar = "https:" + avatar;
                } else if (avatar.startsWith("http://")) {
                    avatar = "https://" + avatar.substring(7);
                }
                out.userAvatar = avatar;
                String uv = optStr(data, "university_id");
                if (uv.length() > 0 && !"0".equals(uv) && !jar.containsKey("university_id")) {
                    jar.put("university_id", uv);
                }
            }
            out.cookie = serializeJar(jar);
            out.ok = out.cookie.contains("sessionid=");
            if (!out.ok) {
                out.error = "未获取到有效 sessionid";
            }
            return out;
        } catch (Exception e) {
            Logx.w("ykt verify err[" + host + "]: " + e);
            out.error = "校验网络错误：" + e.getClass().getSimpleName();
            return out;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static void collectSetCookies(HttpURLConnection c, Map<String, String> jar) {
        Map<String, List<String>> hdrs = c.getHeaderFields();
        if (hdrs == null) {
            return;
        }
        for (Map.Entry<String, List<String>> e : hdrs.entrySet()) {
            String key = e.getKey();
            if (key == null || !"set-cookie".equalsIgnoreCase(key)) {
                continue;
            }
            List<String> vals = e.getValue();
            if (vals == null) {
                continue;
            }
            for (String sc : vals) {
                if (sc == null || sc.length() == 0) {
                    continue;
                }
                String first = sc.split(";", 2)[0].trim();
                int eq = first.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = first.substring(0, eq).trim();
                String v = first.substring(eq + 1).trim();
                if (k.length() > 0 && v.length() > 0 && !"\"\"".equals(v)) {
                    jar.put(k, v);
                }
            }
        }
    }

    public static String serializeJar(Map<String, String> jar) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : jar.entrySet()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static byte[] downloadBytes(String urlStr) {
        String cur = urlStr;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(cur).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(12000);
                c.setReadTimeout(15000);
                c.setRequestProperty("User-Agent", Http.UA_PC);
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc != null && loc.length() > 0) {
                        cur = new URL(new URL(cur), loc).toString();
                        continue;
                    }
                }
                if (code < 200 || code >= 300) {
                    return null;
                }
                InputStream is = c.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) >= 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 2 * 1024 * 1024) {
                        break;
                    }
                }
                return bos.toByteArray();
            } catch (Exception e) {
                Logx.w("ykt qr download err: " + e);
                return null;
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        return null;
    }

    private static String readHttpHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int match = 0;
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("ws handshake EOF");
            }
            bos.write(b);
            if (bos.size() > 16384) {
                throw new IOException("ws handshake headers too large");
            }
            if ((match == 0 || match == 2) && b == '\r') {
                match++;
            } else if ((match == 1 || match == 3) && b == '\n') {
                match++;
                if (match == 4) {
                    break;
                }
            } else {
                match = (b == '\r') ? 1 : 0;
            }
        }
        return new String(bos.toByteArray(), UTF8);
    }

    private static void sendWsFrame(OutputStream out, Object lock, int opcode, byte[] data) throws IOException {
        if (data == null) {
            data = new byte[0];
        }
        byte[] mask = new byte[4];
        RNG.nextBytes(mask);
        ByteArrayOutputStream frame = new ByteArrayOutputStream(data.length + 14);
        frame.write(0x80 | (opcode & 0x0F));
        int len = data.length;
        if (len < 126) {
            frame.write(0x80 | len);
        } else if (len <= 0xFFFF) {
            frame.write(0x80 | 126);
            frame.write((len >> 8) & 0xFF);
            frame.write(len & 0xFF);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) {
                frame.write((int) (((long) len >> (i * 8)) & 0xFF));
            }
        }
        frame.write(mask);
        for (int i = 0; i < len; i++) {
            frame.write(data[i] ^ mask[i & 3]);
        }
        byte[] bytes = frame.toByteArray();
        synchronized (lock) {
            out.write(bytes);
            out.flush();
        }
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) {
            throw new EOFException("ws EOF");
        }
        return b;
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) {
                throw new EOFException("ws EOF");
            }
            off += n;
        }
    }

    private static String readHttpBody(InputStream is, String contentEnc) {
        if (is == null) {
            return "";
        }
        try {
            if (contentEnc != null && contentEnc.toLowerCase(Locale.US).contains("gzip")) {
                is = new GZIPInputStream(is);
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) >= 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 512 * 1024) {
                    break;
                }
            }
            return new String(bos.toByteArray(), UTF8);
        } catch (Exception e) {
            return "";
        }
    }

    private static String optStr(JSONObject o, String k) {
        if (o == null || !o.has(k) || o.isNull(k)) {
            return "";
        }
        Object v = o.opt(k);
        if (v == null) {
            return "";
        }
        String s = String.valueOf(v).trim();
        return "null".equalsIgnoreCase(s) ? "" : s;
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && v.trim().length() > 0) {
                return v.trim();
            }
        }
        return "";
    }
}