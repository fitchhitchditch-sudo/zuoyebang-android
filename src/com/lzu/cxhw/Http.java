package com.lzu.cxhw;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.zip.GZIPInputStream;

/** 无第三方依赖的 HTTP 工具：跟随重定向、gzip、字符集探测、Cookie 头。 */
public final class Http {
    public static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36";
    public static final String UA_PC =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Safari/537.36 Edg/129.0.0.0";

    /** 会话票据类 Cookie：每次进 mooc1 都会重发，回放旧值会被判异常（9010 风控的主要诱因）。 */
    private static final String[] VOLATILE = {"route", "k8s", "k8sexam", "jrose"};

    /** 去掉易失票据，只保留身份类 Cookie（_uid/_tid/sso_puid/fid 等）。 */
    public static String cleanCookie(String jar) {
        if (jar == null || jar.length() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String part : jar.split(";")) {
            String kv = part.trim();
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = kv.substring(0, eq).trim();
            boolean drop = false;
            for (String v : VOLATILE) {
                if (v.equalsIgnoreCase(k)) {
                    drop = true;
                    break;
                }
            }
            if (drop) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(k).append('=').append(kv.substring(eq + 1).trim());
        }
        return sb.toString();
    }

    private static final int MAX_BODY = 6 * 1024 * 1024;

    public static final class Resp {
        public int code;
        public String body = "";
        public String url = "";
        public String error;

        public boolean ok() {
            return error == null && code >= 200 && code < 400 && body != null && body.length() > 0;
        }

        public String brief() {
            if (error != null) {
                return "ERR " + error;
            }
            return "HTTP " + code + " len=" + (body == null ? 0 : body.length());
        }
    }

    private Http() {
    }

    public static Resp get(String url, String cookie, String referer) {
        return req("GET", url, cookie, referer, null, UA_PC, false);
    }

    public static Resp getPc(String url, String cookie, String referer) {
        return req("GET", url, cookie, referer, null, UA_PC, false);
    }

    public static Resp postForm(String url, String cookie, String referer, String form) {
        return req("POST", url, cookie, referer, form, UA_PC, false);
    }

    public static Resp postFormPc(String url, String cookie, String referer, String form) {
        return req("POST", url, cookie, referer, form, UA_PC, false);
    }

    /** ajax 风格：带 X-Requested-With 和 ajax 的 Accept（作业列表 / 通知列表这类接口更认这个）。 */
    public static Resp getPcAjax(String url, String cookie, String referer) {
        return req("GET", url, cookie, referer, null, UA_PC, true);
    }

    public static Resp postFormPcAjax(String url, String cookie, String referer, String form) {
        return req("POST", url, cookie, referer, form, UA_PC, true, null);
    }

    public static Resp getWithHeaders(String url, String cookie, String referer, java.util.Map<String, String> extraHeaders) {
        return req("GET", url, cookie, referer, null, UA_PC, true, extraHeaders);
    }

    public static Resp postFormWithHeaders(String url, String cookie, String referer, String form, java.util.Map<String, String> extraHeaders) {
        return req("POST", url, cookie, referer, form, UA_PC, true, extraHeaders);
    }

    /** multipart 上传（OCR 用）：fields 是普通表单，fileBytes 作为 file 字段。 */
    public static Resp postMultipart(String url, java.util.Map<String, String> fields,
                                     String fileField, String fileName, byte[] fileBytes) {
        Resp out = new Resp();
        HttpURLConnection c = null;
        try {
            String boundary = "----cxhw" + Long.toHexString(System.currentTimeMillis());
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(90000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA_PC);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            if (fields != null) {
                for (java.util.Map.Entry<String, String> e : fields.entrySet()) {
                    bos.write(("--" + boundary + "\r\n").getBytes("UTF-8"));
                    bos.write(("Content-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n").getBytes("UTF-8"));
                    bos.write((e.getValue() == null ? "" : e.getValue()).getBytes("UTF-8"));
                    bos.write("\r\n".getBytes("UTF-8"));
                }
            }
            if (fileBytes != null && fileBytes.length > 0) {
                bos.write(("--" + boundary + "\r\n").getBytes("UTF-8"));
                bos.write(("Content-Disposition: form-data; name=\"" + fileField + "\"; filename=\""
                        + (fileName == null ? "upload.jpg" : fileName) + "\"\r\n").getBytes("UTF-8"));
                bos.write("Content-Type: image/jpeg\r\n\r\n".getBytes("UTF-8"));
                bos.write(fileBytes);
                bos.write("\r\n".getBytes("UTF-8"));
            }
            bos.write(("--" + boundary + "--\r\n").getBytes("UTF-8"));
            byte[] data = bos.toByteArray();
            c.setFixedLengthStreamingMode(data.length);
            OutputStream os = c.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            out.code = c.getResponseCode();
            out.url = url;
            InputStream is = out.code >= 400 ? c.getErrorStream() : c.getInputStream();
            out.body = decode(readAll(is), c.getContentType());
            return out;
        } catch (Exception e) {
            out.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            out.url = url;
            return out;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** OpenAI 兼容接口用：发 JSON，带 Bearer 头。 */
    public static Resp postJson(String url, String bearer, String json) {
        Resp out = new Resp();
        HttpURLConnection c = null;
        try {
            URL u = new URL(url);
            c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(120000);
            c.setRequestMethod("POST");
            c.setRequestProperty("User-Agent", "cxhw/1.0");
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (bearer != null && bearer.length() > 0) {
                c.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            byte[] data = json == null ? new byte[0] : json.getBytes(Charset.forName("UTF-8"));
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(data.length);
            OutputStream os = c.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            out.code = c.getResponseCode();
            out.url = url;
            InputStream is = out.code >= 400 ? c.getErrorStream() : c.getInputStream();
            String enc = c.getContentEncoding();
            if (is != null && enc != null && enc.toLowerCase(java.util.Locale.US).contains("gzip")) {
                is = new GZIPInputStream(is);
            }
            out.body = decode(readAll(is), c.getContentType());
            return out;
        } catch (Exception e) {
            out.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            out.url = url;
            return out;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static Resp req(String method, String urlStr, String cookie, String referer, String form, String ua, boolean ajax) {
        return req(method, urlStr, cookie, referer, form, ua, ajax, null);
    }

    private static Resp req(String method, String urlStr, String cookie, String referer, String form, String ua, boolean ajax, java.util.Map<String, String> extraHeaders) {
        Resp out = new Resp();
        String cur = urlStr;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection c = null;
            try {
                URL u = new URL(cur);
                c = (HttpURLConnection) u.openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(15000);
                c.setReadTimeout(25000);
                c.setRequestMethod(method);
                c.setRequestProperty("User-Agent", ua);
                c.setRequestProperty("Accept", ajax
                        ? "application/json, text/javascript, */*; q=0.01"
                        : "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8");
                c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
                c.setRequestProperty("Accept-Encoding", "gzip");
                c.setRequestProperty("Connection", "keep-alive");
                if (ajax) {
                    c.setRequestProperty("X-Requested-With", "XMLHttpRequest");
                }
                if (cookie != null && cookie.length() > 1) {
                    c.setRequestProperty("Cookie", cookie);
                }
                if (referer != null && referer.length() > 0) {
                    c.setRequestProperty("Referer", referer);
                }
                if (extraHeaders != null) {
                    for (java.util.Map.Entry<String, String> he : extraHeaders.entrySet()) {
                        if (he.getKey() != null && he.getValue() != null && he.getValue().length() > 0) {
                            c.setRequestProperty(he.getKey(), he.getValue());
                        }
                    }
                }
                if ("POST".equals(method)) {
                    c.setRequestProperty("Origin", "https://" + u.getHost());
                    byte[] data = form == null ? new byte[0] : form.getBytes(Charset.forName("UTF-8"));
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                    c.setFixedLengthStreamingMode(data.length);
                    OutputStream os = c.getOutputStream();
                    os.write(data);
                    os.flush();
                    os.close();
                }
                int code = c.getResponseCode();
                out.code = code;
                out.url = cur;
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc != null && loc.trim().length() > 0) {
                        String abs = new URL(u, loc.trim()).toString();
                        // 风控验证页：不要跟进去（跟进去只会拿到验证码 HTML），交给上层处理
                        if (abs.toLowerCase(java.util.Locale.US).contains("antispider")) {
                            out.code = code;
                            out.url = abs;
                            out.body = "";
                            return out;
                        }
                        cur = abs;
                        continue;
                    }
                }
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                String enc = c.getContentEncoding();
                if (is != null && enc != null && enc.toLowerCase(java.util.Locale.US).contains("gzip")) {
                    is = new GZIPInputStream(is);
                }
                byte[] bytes = readAll(is);
                out.body = decode(bytes, c.getContentType());
                return out;
            } catch (Exception e) {
                out.error = e.getClass().getSimpleName() + ": " + e.getMessage();
                out.url = cur;
                return out;
            } finally {
                if (c != null) {
                    c.disconnect();
                }
            }
        }
        out.error = "too many redirects";
        return out;
    }

    private static byte[] readAll(InputStream is) throws Exception {
        if (is == null) {
            return new byte[0];
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
            total += n;
            if (total > MAX_BODY) {
                break;
            }
        }
        try {
            is.close();
        } catch (Exception ignored) {
        }
        return bos.toByteArray();
    }

    private static String decode(byte[] bytes, String contentType) {
        String cs = "UTF-8";
        if (contentType != null) {
            int i = contentType.toLowerCase(java.util.Locale.US).indexOf("charset=");
            if (i >= 0) {
                String t = contentType.substring(i + 8).trim();
                int semi = t.indexOf(';');
                if (semi >= 0) {
                    t = t.substring(0, semi);
                }
                t = t.replace("\"", "").trim();
                if (t.length() > 0) {
                    cs = t;
                }
            }
        }
        String s;
        try {
            s = new String(bytes, Charset.forName(cs));
        } catch (Exception e) {
            s = new String(bytes, Charset.forName("UTF-8"));
        }
        // 如果乱码，尝试 GBK
        if (contentType == null || contentType.toLowerCase(java.util.Locale.US).indexOf("charset") < 0) {
            int bad = 0;
            for (int i = 0; i < s.length(); i++) {
                if (s.charAt(i) == '\uFFFD') {
                    bad++;
                }
            }
            if (bad > 3) {
                try {
                    s = new String(bytes, Charset.forName("GBK"));
                } catch (Exception ignored) {
                }
            }
        }
        if (cs.toLowerCase(java.util.Locale.US).contains("gbk") || cs.toLowerCase(java.util.Locale.US).contains("gb2312")) {
            try {
                s = new String(bytes, Charset.forName("GBK"));
            } catch (Exception ignored) {
            }
        }
        return s;
    }
}
