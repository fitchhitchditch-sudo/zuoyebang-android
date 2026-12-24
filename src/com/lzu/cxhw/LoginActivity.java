package com.lzu.cxhw;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/** 用 WebSocket 扫码 / WebView / sessionid 登录学习通或雨课堂，Cookie 仅存本机。 */
public class LoginActivity extends Activity {

    private static final String LOGIN_URL = "https://passport2.chaoxing.com/login?fid=&refer=https%3A%2F%2Fi.chaoxing.com";
    /** 风控/验证页：主页「去验证」传入这个地址 */
    public static final String VERIFY_URL = "https://mooc1.chaoxing.com/antispiderShowVerify.ac";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_PLATFORM = "platform";
    public static final String PLATFORM_CX = "cx";
    public static final String PLATFORM_YKT = "ykt";
    public static final String PLATFORM_MOOC = "mooc";
    public static final String PLATFORM_UNIPUS = "unipus";
    public static final String PLATFORM_51 = "51";

    private static final int MODE_QR = 0;
    private static final int MODE_WEB = 1;
    private static final int MODE_COOKIE = 2;

    private static final String[] HOSTS = {
            "https://chaoxing.com",
            "https://passport2.chaoxing.com",
            "https://i.chaoxing.com",
            "https://mooc1.chaoxing.com",
            "https://mooc1-1.chaoxing.com",
            "https://mooc1-2.chaoxing.com",
            "https://mooc2-ans.chaoxing.com",
            "https://notice.chaoxing.com",
            "https://mooc1-api.chaoxing.com",
            "https://mobilelearn.chaoxing.com"
    };

    private static final String[] YKT_HOSTS = {
            "https://yuketang.cn",
            "https://www.yuketang.cn",
            "https://changjiang.yuketang.cn",
            "https://pro.yuketang.cn",
            "https://huanghe.yuketang.cn"
    };

    /** 注入每个 HTML 文档（含 iframe）：hook XHR/fetch，把 JSON 响应攒进本窗口的 __z51_buf（支持 POST 请求体）。 */
    private static final String KT51_SNIFF_JS =
            "(function(){if(window.__z51_hooked)return;window.__z51_hooked=true;window.__z51_buf=window.__z51_buf||[];"
            + "function push(u,m,rb,b){try{if(!b||b.length<12||b.length>150000)return;var s=b.trim();if(s[0]!=='{'&&s[0]!=='[')return;window.__z51_buf.push({url:String(u||''),method:String(m||'GET'),reqBody:typeof rb==='string'?rb:'',body:s});if(window.__z51_buf.length>35)window.__z51_buf.shift();}catch(e){}}"
            + "try{var ox=XMLHttpRequest.prototype.open,os=XMLHttpRequest.prototype.send;XMLHttpRequest.prototype.open=function(m,u){this.__z51_m=m;this.__z51_u=u;return ox.apply(this,arguments);};XMLHttpRequest.prototype.send=function(d){this.__z51_rb=typeof d==='string'?d:'';this.addEventListener('load',function(){push(this.responseURL||this.__z51_u,this.__z51_m,this.__z51_rb,this.responseText);});return os.apply(this,arguments);};}catch(e){}"
            + "try{if(window.fetch){var of=window.fetch;window.fetch=function(r,i){var u=typeof r==='string'?r:(r&&r.url||'');var m=(i&&i.method)||'GET';var rb=(i&&typeof i.body==='string')?i.body:'';return of.apply(this,arguments).then(function(res){try{res.clone().text().then(function(t){push(res.url||u,m,rb,t);});}catch(e){}return res;});};}}catch(e){}"
            + "})();";
    private final Handler ui = new Handler(Looper.getMainLooper());

    private WebView web;
    private View rootLogin, rowYktHost, rowYktMode, paneYktQr, paneYktCookie;
    private TextView tvTip, tvLoginTitle, tvLoginSub, tvQrStatus;
    private TextView chipYktStd, chipYktCj, chipYktPro, chipYktHh;
    private TextView tabYktQr, tabYktWeb, tabYktCookie;
    private ImageView ivYktQr;
    private EditText etYktSession;
    private Button btnDone, btnSaveAndWechat, btnRefreshQr, btnVerifySession;

    private boolean loggedIn = false;
    private boolean verifyMode = false;
    private boolean yktMode = false;
    private boolean moocMode = false;
    private boolean unipusMode = false;
    private boolean kt51Mode = false;
    private String unipusDetectedJwt = "";
    private final org.json.JSONArray kt51Captured = new org.json.JSONArray();
    private final java.util.Set<String> kt51SeenKeys = new java.util.HashSet<String>();
    private int yktTab = MODE_QR;
    private String selectedYktHost = YuketangClient.HOST_STANDARD;
    private boolean reachedVerify = false;
    private boolean verifyPassed = false;
    private boolean inForeground = false;
    private boolean finishing = false;
    private long lastMoocCheckAt = 0L;
    private boolean moocChecking = false;
    private long lastUnipusCheckAt = 0L;
    private boolean unipusChecking = false;

    private YuketangAuth.QrSession qrSession;
    private byte[] latestQrBytes;
    private int qrRemainSec = 0;
    private boolean webExchanging = false;
    private String lastLoggedYktCookieKeys = "";

    private final Runnable qrTick = new Runnable() {
        @Override
        public void run() {
            if (!yktMode || yktTab != MODE_QR || loggedIn || finishing) {
                return;
            }
            if (qrRemainSec > 0) {
                qrRemainSec--;
                if (qrRemainSec > 0) {
                    tvQrStatus.setText("请在 " + qrRemainSec + " 秒内用微信扫一扫（" + selectedYktHost + "）");
                    ui.postDelayed(this, 1000L);
                } else {
                    if (inForeground) {
                        tvQrStatus.setText("二维码已过期，正在自动刷新…");
                        startYktQr();
                    } else {
                        tvQrStatus.setText("二维码已过期，请点击下方「刷新二维码」");
                    }
                }
            }
        }
    };

    private final Runnable webPoll = new Runnable() {
        @Override
        public void run() {
            if (loggedIn || finishing) {
                return;
            }
            try {
                CookieManager.getInstance().flush();
            } catch (Exception ignored) {
            }
            if (yktMode && yktTab == MODE_WEB) {
                checkLogin();
                if (!loggedIn && !webExchanging && web != null) {
                    pollWebLocalStorage();
                }
            } else if (moocMode) {
                checkMoocLogin();
            } else if (unipusMode) {
                pollUnipusToken();
            } else if (kt51Mode) {
                pollKt51Sniff();
            } else {
                return;
            }
            if (!loggedIn && !finishing) {
                ui.postDelayed(this, kt51Mode ? 600L : 1500L);
            }
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_login);

        rootLogin = findViewById(R.id.rootLogin);
        EdgeToEdge.apply(this, rootLogin, null);

        web = (WebView) findViewById(R.id.web);
        tvTip = (TextView) findViewById(R.id.tvTip);
        tvLoginTitle = (TextView) findViewById(R.id.tvLoginTitle);
        tvLoginSub = (TextView) findViewById(R.id.tvLoginSub);
        rowYktHost = findViewById(R.id.rowYktHost);
        rowYktMode = findViewById(R.id.rowYktMode);
        paneYktQr = findViewById(R.id.paneYktQr);
        paneYktCookie = findViewById(R.id.paneYktCookie);
        chipYktStd = (TextView) findViewById(R.id.chipYktStd);
        chipYktCj = (TextView) findViewById(R.id.chipYktCj);
        chipYktPro = (TextView) findViewById(R.id.chipYktPro);
        chipYktHh = (TextView) findViewById(R.id.chipYktHh);
        tabYktQr = (TextView) findViewById(R.id.tabYktQr);
        tabYktWeb = (TextView) findViewById(R.id.tabYktWeb);
        tabYktCookie = (TextView) findViewById(R.id.tabYktCookie);
        ivYktQr = (ImageView) findViewById(R.id.ivYktQr);
        tvQrStatus = (TextView) findViewById(R.id.tvQrStatus);
        etYktSession = (EditText) findViewById(R.id.etYktSession);
        btnDone = (Button) findViewById(R.id.btnDone);
        btnSaveAndWechat = (Button) findViewById(R.id.btnSaveAndWechat);
        btnRefreshQr = (Button) findViewById(R.id.btnRefreshQr);
        btnVerifySession = (Button) findViewById(R.id.btnVerifySession);

        String platform = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_PLATFORM);
        yktMode = PLATFORM_YKT.equals(platform);
        moocMode = PLATFORM_MOOC.equals(platform);
        unipusMode = PLATFORM_UNIPUS.equals(platform);
        kt51Mode = PLATFORM_51.equals(platform);
        String target = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_URL);
        verifyMode = !yktMode && !moocMode && !unipusMode && !kt51Mode && target != null && target.length() > 0;

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        if (yktMode || moocMode || unipusMode || kt51Mode) {
            s.setUserAgentString(Http.UA_PC);
        }
        web.setWebChromeClient(new WebChromeClient());

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (!kt51Mode || request == null || request.getUrl() == null) {
                    return super.shouldInterceptRequest(view, request);
                }
                try {
                    if (!"GET".equalsIgnoreCase(request.getMethod())) {
                        return null;
                    }
                    Uri uri = request.getUrl();
                    String host = uri.getHost();
                    if (host == null || !host.endsWith("51learning.com.cn")) {
                        return null;
                    }
                    String path = uri.getPath() == null ? "" : uri.getPath().toLowerCase();
                    Map<String, String> reqHdrs = request.getRequestHeaders();
                    String accept = reqHdrs == null ? "" : (reqHdrs.get("Accept") == null ? "" : reqHdrs.get("Accept").toLowerCase());
                    boolean isHtmlReq = request.isForMainFrame()
                            || path.endsWith(".html") || path.endsWith(".htm") || path.endsWith("/")
                            || accept.contains("text/html");
                    if (!isHtmlReq) {
                        return null;
                    }
                    String urlStr = uri.toString();
                    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(urlStr).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(12000);
                    c.setRequestMethod("GET");
                    c.setRequestProperty("User-Agent", Http.UA_PC);
                    String ck = CookieManager.getInstance().getCookie(urlStr);
                    if (ck != null && ck.length() > 0) {
                        c.setRequestProperty("Cookie", ck);
                    }
                    if (reqHdrs != null && reqHdrs.containsKey("Referer")) {
                        c.setRequestProperty("Referer", reqHdrs.get("Referer"));
                    }
                    int code = c.getResponseCode();
                    String ctype = c.getContentType();
                    if (code != 200 || ctype == null || !ctype.toLowerCase().contains("html")) {
                        c.disconnect();
                        return null;
                    }
                    InputStream in = c.getInputStream();
                    String encHeader = c.getContentEncoding();
                    if (encHeader != null && encHeader.toLowerCase().contains("gzip")) {
                        in = new java.util.zip.GZIPInputStream(in);
                    }
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bo.write(buf, 0, n);
                        if (bo.size() > 2 * 1024 * 1024) {
                            break;
                        }
                    }
                    in.close();
                    c.disconnect();
                    String html = new String(bo.toByteArray(), "UTF-8");
                    int h = html.toLowerCase().indexOf("<head");
                    int ins = h >= 0 ? html.indexOf('>', h) + 1 : 0;
                    String inj = "<script>" + KT51_SNIFF_JS + "</script>";
                    html = ins > 0 ? html.substring(0, ins) + inj + html.substring(ins) : inj + html;
                    return new WebResourceResponse("text/html", "UTF-8", new ByteArrayInputStream(html.getBytes("UTF-8")));
                } catch (Exception e) {
                    Logx.w("51 inject err: " + e);
                    return null;
                }
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                if (kt51Mode) {
                    injectKt51Sniffer();
                    pollKt51Sniff();
                    return;
                }
                if (moocMode) {
                    checkMoocLogin();
                    return;
                }
                if (unipusMode) {
                    pollUnipusToken();
                    return;
                }
                if (!yktMode && url != null) {
                    if (url.contains("antispider")) {
                        reachedVerify = true;
                    } else if (verifyMode && reachedVerify
                            && !url.contains("passport2.chaoxing.com/login")) {
                        verifyPassed = true;
                    }
                }
                checkLogin();
            }
        });

        if (yktMode) {
            Prefs p = Prefs.get(this);
            selectedYktHost = YuketangAuth.normalizeHost(p.yktHost);
            tvLoginTitle.setText("🌧 登录雨课堂");
            tvLoginSub.setText("推荐用「微信扫码」，切去微信扫一扫不会断线；也支持网页登录与粘贴凭证");
            rowYktHost.setVisibility(View.VISIBLE);
            rowYktMode.setVisibility(View.VISIBLE);
            setupHostChips();
            setupModeTabs();
            setupYktButtons();
            updateHostChips();
            switchYktTab(MODE_QR);
        } else if (moocMode) {
            tvLoginTitle.setText("🎓 登录中国大学MOOC");
            tvLoginSub.setText("支持手机 / 邮箱 / 学校账号登录，Cookie 仅存本机");
            tvTip.setText("在下方网页登录中国大学MOOC，登录成功后会自动识别并保存。");
            web.loadUrl("https://www.icourse163.org/member/login.htm#/webLoginIndex");
            ui.postDelayed(webPoll, 1500L);
        } else if (unipusMode) {
            tvLoginTitle.setText("📘 登录 U校园");
            tvLoginSub.setText("登录后自动读取网页版会话凭证（仅存本机）");
            tvTip.setText("在下方登录 U校园（ucloud.unipus.cn），进入首页后会自动识别凭证；若未自动跳转，可点底部按钮保存。");
            web.loadUrl("https://ucloud.unipus.cn/");
            ui.postDelayed(webPoll, 1500L);
        } else if (kt51Mode) {
            tvLoginTitle.setText("📝 51外语课堂（试水版）");
            tvLoginSub.setText("登录后点进「作业」列表页，应用会自动嗅探接口数据");
            tvTip.setText("请先登录 51外语课堂，并点进你的课程作业页让数据加载出来，再点下方按钮保存。");
            btnDone.setText("✅ 保存嗅探到的作业与登录态");
            web.loadUrl("https://ketang.51learning.com.cn/");
            ui.postDelayed(webPoll, 1500L);
        } else if (verifyMode) {
            tvLoginTitle.setText("🛡 学习通风控验证");
            tvTip.setText("这是学习通的风控验证页：按提示完成验证（滑块 / 短信 / 点确认），完成后会自动存下新的 Cookie，回主页再点一次同步即可。");
            btnDone.setText("✅ 验证完成，回主页");
            web.loadUrl(target);
        } else {
            web.loadUrl(LOGIN_URL);
        }

        btnDone.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (yktMode) {
                    String cookie = collectYktCookies(true);
                    if (cookie == null || !cookie.contains("sessionid=")) {
                        Toast.makeText(LoginActivity.this, "还没检测到 sessionid，可改用「微信扫码」或「粘贴凭证」", Toast.LENGTH_LONG).show();
                        return;
                    }
                    verifyAndFinishYkt(cookie);
                    return;
                }
                if (moocMode) {
                    final String ck = collectMoocCookies();
                    if (!ck.contains("NTESSTUDYSI=") && !ck.contains("STUDY_SESS=") && !ck.contains("STUDY_INFO=")) {
                        Toast.makeText(LoginActivity.this, "还没检测到慕课登录状态，请先完成登录", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Toast.makeText(LoginActivity.this, "正在保存慕课登录状态…", Toast.LENGTH_SHORT).show();
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            final boolean ok = MoocClient.checkLoggedIn(ck);
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (!ok) {
                                        Logx.w("mooc manual save forced despite checkLoggedIn=false");
                                    }
                                    saveMoocAndFinish(ck);
                                }
                            });
                        }
                    }).start();
                    return;
                }
                if (unipusMode) {
                    final String ck = collectHostCookies(new String[]{"https://unipus.cn", "https://ucloud.unipus.cn", "https://sso.unipus.cn", "https://uai.unipus.cn"});
                    final String jw = unipusDetectedJwt;
                    if (jw.length() < 12 && !ck.contains("JWT") && !ck.contains("jwt=")) {
                        Toast.makeText(LoginActivity.this, "还没检测到 U校园登录凭证，请先完成登录并进入课程主页", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Toast.makeText(LoginActivity.this, "正在保存 U校园登录状态…", Toast.LENGTH_SHORT).show();
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            final boolean ok = jw.length() >= 12 && UnipusClient.checkAlive(jw, ck);
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (!ok) {
                                        Logx.w("unipus manual save forced despite checkAlive=false");
                                    }
                                    saveUnipusAndFinish(jw, ck);
                                }
                            });
                        }
                    }).start();
                    return;
                }                if (kt51Mode) {
                    String ck = collectHostCookies(new String[]{"https://ketang.51learning.com.cn", "https://51learning.com.cn"});
                    if (kt51Captured.length() == 0 && ck.length() < 8) {
                        Toast.makeText(LoginActivity.this, "还没检测到登录或接口数据，请先登录并点进作业页", Toast.LENGTH_LONG).show();
                        return;
                    }
                    saveKt51AndFinish(ck);
                    return;
                }
                String cookie = collectCookies();
                if (cookie == null || !cookie.contains("_uid=")) {
                    Toast.makeText(LoginActivity.this, "还没检测到登录状态，请先登录", Toast.LENGTH_SHORT).show();
                    return;
                }
                Prefs p = Prefs.get(LoginActivity.this);
                p.cookie = cookie;
                p.lastRisk = "";
                p.save();
                Logx.i("login ok, cookie len=" + cookie.length());
                Toast.makeText(LoginActivity.this, verifyMode ? "验证信息已保存，回主页再同步一次" : "登录信息已保存", Toast.LENGTH_SHORT).show();
                SyncJobService.schedule(LoginActivity.this);
                setResult(RESULT_OK, new Intent());
                finish();
            }
        });
    }

    private String yktLoginUrl() {
        return "https://" + selectedYktHost + "/web";
    }

    private void setupHostChips() {
        chipYktStd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchYktHost(YuketangClient.HOST_STANDARD);
            }
        });
        chipYktCj.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchYktHost(YuketangClient.HOST_CHANGJIANG);
            }
        });
        chipYktPro.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchYktHost(YuketangClient.HOST_HETANG);
            }
        });
        chipYktHh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchYktHost(YuketangClient.HOST_HUANGHE);
            }
        });
    }

    private void setupModeTabs() {
        tabYktQr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchYktTab(MODE_QR);
            }
        });
        tabYktWeb.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchYktTab(MODE_WEB);
            }
        });
        tabYktCookie.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                switchYktTab(MODE_COOKIE);
            }
        });
    }

    private void setupYktButtons() {
        btnRefreshQr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startYktQr();
            }
        });
        btnSaveAndWechat.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveQrAndOpenWechat();
            }
        });
        btnVerifySession.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String raw = etYktSession.getText().toString().trim();
                if (raw.length() == 0) {
                    Toast.makeText(LoginActivity.this, "请先粘贴 sessionid 或 Cookie", Toast.LENGTH_SHORT).show();
                    return;
                }
                btnVerifySession.setEnabled(false);
                btnVerifySession.setText("正在验证…");
                final String host = selectedYktHost;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        final YuketangAuth.AuthResult res = YuketangAuth.verifySessionInput(host, raw);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (finishing) {
                                    return;
                                }
                                btnVerifySession.setEnabled(true);
                                btnVerifySession.setText("✅ 验证并保存登录");
                                if (res.ok) {
                                    saveYktSuccessAndFinish(res);
                                } else {
                                    Toast.makeText(LoginActivity.this, res.error, Toast.LENGTH_LONG).show();
                                    tvTip.setText(res.error);
                                }
                            }
                        });
                    }
                }, "ykt-verify").start();
            }
        });
    }

    private void switchYktTab(int mode) {
        yktTab = mode;
        loggedIn = false;
        ui.removeCallbacks(qrTick);
        ui.removeCallbacks(webPoll);
        styleTab(tabYktQr, mode == MODE_QR);
        styleTab(tabYktWeb, mode == MODE_WEB);
        styleTab(tabYktCookie, mode == MODE_COOKIE);

        paneYktQr.setVisibility(mode == MODE_QR ? View.VISIBLE : View.GONE);
        web.setVisibility(mode == MODE_WEB ? View.VISIBLE : View.GONE);
        paneYktCookie.setVisibility(mode == MODE_COOKIE ? View.VISIBLE : View.GONE);
        btnDone.setVisibility(mode == MODE_WEB ? View.VISIBLE : View.GONE);

        if (mode == MODE_QR) {
            tvTip.setText("默认打开 " + selectedYktHost + "。先点「保存二维码并打开微信」，在微信扫一扫里选相册第一张即可完成登录。");
            startYktQr();
        } else if (mode == MODE_WEB) {
            cancelQr();
            tvTip.setText("网页模式支持账号密码 / 短信验证码 / 学校统一认证。已修复后台保活，切去微信不会暂停；登录成功后会自动识别。");
            web.loadUrl(yktLoginUrl());
            ui.postDelayed(webPoll, 1500L);
        } else {
            cancelQr();
            tvTip.setText("如果你已经在电脑登录了雨课堂，直接把 Cookies 里的 sessionid 粘进来是最稳的方式。");
        }
    }

    private void switchYktHost(String host) {
        if (host.equals(selectedYktHost)) {
            return;
        }
        selectedYktHost = host;
        loggedIn = false;
        updateHostChips();
        if (yktTab == MODE_QR) {
            tvTip.setText("已切换至 " + host + "，正在重新获取二维码…");
            startYktQr();
        } else if (yktTab == MODE_WEB) {
            tvTip.setText("已切换至 " + host + "，请完成登录。");
            web.loadUrl(yktLoginUrl());
        } else {
            tvTip.setText("已切换至 " + host + "，请粘贴对应域名的 sessionid。");
        }
    }

    private void updateHostChips() {
        styleChip(chipYktStd, YuketangClient.HOST_STANDARD.equals(selectedYktHost));
        styleChip(chipYktCj, YuketangClient.HOST_CHANGJIANG.equals(selectedYktHost));
        styleChip(chipYktPro, YuketangClient.HOST_HETANG.equals(selectedYktHost));
        styleChip(chipYktHh, YuketangClient.HOST_HUANGHE.equals(selectedYktHost));
    }

    private void styleChip(TextView tv, boolean on) {
        tv.setBackgroundResource(on ? R.drawable.bg_tab_on : R.drawable.bg_chip_action);
        tv.setTextColor(on ? 0xFFFFFFFF : 0xFF201D35);
        tv.setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    private void styleTab(TextView tv, boolean on) {
        if (on) {
            tv.setBackgroundResource(R.drawable.bg_tab_on);
            tv.setTextColor(0xFFFFFFFF);
            tv.setTypeface(null, android.graphics.Typeface.BOLD);
        } else {
            tv.setBackground(null);
            tv.setTextColor(0xFF201D35);
            tv.setTypeface(null, android.graphics.Typeface.NORMAL);
        }
    }

    private void cancelQr() {
        ui.removeCallbacks(qrTick);
        if (qrSession != null) {
            qrSession.cancel();
            qrSession = null;
        }
    }

    private void startYktQr() {
        cancelQr();
        latestQrBytes = null;
        ivYktQr.setImageDrawable(null);
        btnSaveAndWechat.setEnabled(false);
        tvQrStatus.setText("正在连接 " + selectedYktHost + " 获取二维码…");
        final String host = selectedYktHost;
        final YuketangAuth.QrSession[] holder = new YuketangAuth.QrSession[1];
        YuketangAuth.QrSession s = YuketangAuth.startQrLogin(host, new YuketangAuth.QrListener() {
            @Override
            public void onStatus(final String text) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (finishing || qrSession != holder[0]) {
                            return;
                        }
                        tvQrStatus.setText(text);
                    }
                });
            }

            @Override
            public void onQrReady(final byte[] imageBytes, final int expireSeconds) {
                final Bitmap bmp = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (finishing || qrSession != holder[0]) {
                            return;
                        }
                        if (bmp == null) {
                            tvQrStatus.setText("二维码解码失败，请点击刷新重试");
                            return;
                        }
                        latestQrBytes = imageBytes;
                        ivYktQr.setImageBitmap(bmp);
                        btnSaveAndWechat.setEnabled(true);
                        qrRemainSec = Math.max(20, expireSeconds);
                        tvQrStatus.setText("请在 " + qrRemainSec + " 秒内用微信扫一扫（" + host + "）");
                        ui.removeCallbacks(qrTick);
                        ui.postDelayed(qrTick, 1000L);
                    }
                });
            }

            @Override
            public void onSuccess(final YuketangAuth.AuthResult result) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (finishing || qrSession != holder[0]) {
                            return;
                        }
                        saveYktSuccessAndFinish(result);
                    }
                });
            }

            @Override
            public void onError(final String message) {
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (finishing || qrSession != holder[0]) {
                            return;
                        }
                        ui.removeCallbacks(qrTick);
                        btnSaveAndWechat.setEnabled(false);
                        tvQrStatus.setText(message);
                    }
                });
            }
        });
        holder[0] = s;
        qrSession = s;
    }

    private void saveQrAndOpenWechat() {
        byte[] data = latestQrBytes;
        if (data == null || data.length == 0) {
            Toast.makeText(this, "二维码还没准备好，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean saved = saveQrToGallery(data);
        if (saved) {
            Toast.makeText(this, "二维码已存到相册（首张），打开微信扫一扫选图即可", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "没能写入相册，你也可以直接截图后打开微信扫码", Toast.LENGTH_LONG).show();
        }
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage("com.tencent.mm");
            if (intent != null) {
                intent.putExtra("LauncherUI.From.Scaner.Shortcut", true);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(intent);
            } else {
                Toast.makeText(this, "未检测到微信，请用另一台设备扫码", Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "请手动打开微信 → 扫一扫 → 选择相册二维码", Toast.LENGTH_LONG).show();
        }
    }

    private boolean saveQrToGallery(byte[] bytes) {
        String name = "ykt_login_" + System.currentTimeMillis() + ".jpg";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ZuoYeBang");
                cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    return false;
                }
                OutputStream os = cr.openOutputStream(uri);
                if (os == null) {
                    return false;
                }
                os.write(bytes);
                os.flush();
                os.close();
                cv.clear();
                cv.put(MediaStore.Images.Media.IS_PENDING, 0);
                cr.update(uri, cv, null, null);
                return true;
            } else {
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "ZuoYeBang");
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                File f = new File(dir, name);
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(bytes);
                fos.flush();
                fos.close();
                sendBroadcast(new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE, Uri.fromFile(f)));
                return true;
            }
        } catch (Exception e) {
            Logx.w("save qr failed: " + e);
            return false;
        }
    }

    private void pollWebLocalStorage() {
        web.evaluateJavascript(
                "(function(){try{return JSON.stringify({u:localStorage.getItem('UserID'),a:localStorage.getItem('Auth')});}catch(e){return '';}})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (loggedIn || webExchanging || finishing || value == null || value.length() < 10) {
                            return;
                        }
                        try {
                            String raw = value;
                            if (raw.startsWith("\"") && raw.endsWith("\"")) {
                                raw = new org.json.JSONTokener(raw).nextValue().toString();
                            }
                            if (raw.length() == 0) {
                                return;
                            }
                            JSONObject o = new JSONObject(raw);
                            String u = o.isNull("u") ? "" : o.optString("u", "").trim();
                            String a = o.isNull("a") ? "" : o.optString("a", "").trim();
                            if (u.length() > 0 && a.length() > 0 && !"null".equals(u) && !"null".equals(a)) {
                                webExchanging = true;
                                Logx.i("ykt web localStorage auth detected, exchanging web_login");
                                final String host = selectedYktHost;
                                new Thread(new Runnable() {
                                    @Override
                                    public void run() {
                                        final YuketangAuth.AuthResult res = YuketangAuth.exchangeWebLogin(host, u, a);
                                        ui.post(new Runnable() {
                                            @Override
                                            public void run() {
                                                webExchanging = false;
                                                if (finishing) {
                                                    return;
                                                }
                                                if (res.ok) {
                                                    saveYktSuccessAndFinish(res);
                                                }
                                            }
                                        });
                                    }
                                }, "ykt-web-ex").start();
                            }
                        } catch (Exception ignored) {
                        }
                    }
                });
    }

    private void verifyAndFinishYkt(final String cookie) {
        final String host = selectedYktHost;
        btnDone.setEnabled(false);
        btnDone.setText("正在验证登录…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final YuketangAuth.AuthResult res = YuketangAuth.verifySessionInput(host, cookie);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (finishing) {
                            return;
                        }
                        btnDone.setEnabled(true);
                        btnDone.setText("✅ 登录好了，回主页");
                        if (res.ok) {
                            saveYktSuccessAndFinish(res);
                        } else {
                            Toast.makeText(LoginActivity.this, res.error, Toast.LENGTH_LONG).show();
                            tvTip.setText(res.error);
                        }
                    }
                });
            }
        }, "ykt-web-verify").start();
    }

    private void saveYktSuccessAndFinish(YuketangAuth.AuthResult res) {
        if (finishing) {
            return;
        }
        finishing = true;
        loggedIn = true;
        cancelQr();
        ui.removeCallbacks(webPoll);
        Prefs p = Prefs.get(this);
        p.yktCookie = res.cookie;
        p.yktHost = res.host;
        if (res.userName != null && res.userName.length() > 0) {
            p.yktUserName = res.userName;
        }
        if (res.userAvatar != null && res.userAvatar.length() > 0) {
            p.yktUserAvatar = res.userAvatar;
        }
        p.save();
        Logx.i("ykt login ok host=" + res.host + " cookie len=" + res.cookie.length()
                + (res.userName != null && res.userName.length() > 0 ? " user=" + res.userName : ""));
        String label = (res.userName != null && res.userName.length() > 0) ? res.userName : res.host;
        Toast.makeText(this, "雨课堂登录成功（" + label + "）", Toast.LENGTH_SHORT).show();
        SyncJobService.schedule(this);
        setResult(RESULT_OK, new Intent());
        finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        inForeground = true;
        if (!yktMode || yktTab == MODE_WEB) {
            web.onResume();
        }
        if (yktMode && yktTab == MODE_WEB && !loggedIn && !finishing) {
            ui.removeCallbacks(webPoll);
            ui.postDelayed(webPoll, 800L);
        }
        if (!yktMode || yktTab == MODE_WEB) {
            checkLogin();
        }
    }

    @Override
    protected void onPause() {
        inForeground = false;
        // 雨课堂 / 慕课 / U校园 / 51课堂 切去微信或短信验证码时不冻结 WebView
        if (!yktMode && !moocMode && !unipusMode && !kt51Mode) {
            web.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        finishing = true;
        cancelQr();
        ui.removeCallbacksAndMessages(null);
        try {
            web.destroy();
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    private void checkLogin() {
        if (yktMode) {
            if (loggedIn || yktTab != MODE_WEB) {
                return;
            }
            String c = collectYktCookies(false);
            if (c.contains("sessionid=")) {
                loggedIn = true;
                btnDone.setEnabled(true);
                tvTip.setText("已检测到雨课堂登录（" + selectedYktHost + "）✓ 正在保存…");
                Logx.i("ykt login detected on " + selectedYktHost);
                verifyAndFinishYkt(c);
            }
            return;
        }
        if (loggedIn && !verifyMode) {
            return;
        }
        for (String host : HOSTS) {
            String c = CookieManager.getInstance().getCookie(host);
            if (c != null && c.contains("_uid=")) {
                loggedIn = true;
                btnDone.setEnabled(true);
                Logx.i("login detected on " + host);
                if (verifyMode) {
                    if (!verifyPassed) {
                        tvTip.setText("验证还没通过：请在页面里完成验证码（4 位图片码 / 滑块 / 短信）。"
                                + "通过后会自动跳回去，这里会变成「验证完成 ✓」。\n若页面一直不动，也可以直接点下面按钮强行保存 Cookie 再回主页同步试试。");
                        return;
                    }
                    String ck = collectCookies();
                    Prefs p = Prefs.get(LoginActivity.this);
                    p.cookie = ck;
                    p.lastRisk = "";
                    p.save();
                    tvTip.setText("验证完成 ✓ 新 Cookie 已存好，回主页再点一次「立即同步」就行");
                    SyncJobService.schedule(LoginActivity.this);
                } else {
                    tvTip.setText("已登录 ✓ 点下面「登录好了，回主页」");
                }
                return;
            }
        }
    }

    private String collectHostCookies(String[] hosts) {
        Map<String, String> jar = new LinkedHashMap<String, String>();
        for (String h : hosts) {
            mergeCookieJar(jar, CookieManager.getInstance().getCookie(h));
        }
        return YuketangAuth.serializeJar(jar);
    }
    private String collectMoocCookies() {
        return collectHostCookies(new String[]{
                "https://icourse163.org",
                "https://www.icourse163.org",
                "https://reg.icourse163.org",
                "https://passport.163.com"
        });
    }
    private void checkMoocLogin() {
        if (!moocMode || loggedIn || finishing || moocChecking) {
            return;
        }
        final String ck = collectMoocCookies();
        int i = ck.indexOf("NTESSTUDYSI=");
        if (i < 0) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastMoocCheckAt < 3000L) {
            return;
        }
        lastMoocCheckAt = now;
        moocChecking = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean ok = MoocClient.checkLoggedIn(ck);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        moocChecking = false;
                        if (ok && !loggedIn && !finishing) {
                            saveMoocAndFinish(ck);
                        }
                    }
                });
            }
        }).start();
    }    private void saveMoocAndFinish(String ck) {
        if (finishing) {
            return;
        }
        finishing = true;
        loggedIn = true;
        ui.removeCallbacks(webPoll);
        Prefs p = Prefs.get(this);
        p.moocCookie = ck;
        p.save();
        Logx.i("mooc login ok cookie len=" + ck.length());
        Toast.makeText(this, "中国大学MOOC登录已保存", Toast.LENGTH_SHORT).show();
        SyncJobService.schedule(this);
        setResult(RESULT_OK, new Intent());
        finish();
    }
    private void pollUnipusToken() {
        if (!unipusMode || loggedIn || finishing || unipusChecking || web == null) {
            return;
        }
        web.evaluateJavascript(
                "(function(){try{var out='';try{var p=localStorage.getItem('PORTAL_STATE_PERSISTENT');if(p){out+=p+'\\n';try{var o=JSON.parse(p);if(o){if(o.tokenInfo&&o.tokenInfo.jwt)out+='JWT:'+o.tokenInfo.jwt+'\\n';if(typeof o.Authorization==='string'&&o.Authorization)out+='JWT:'+o.Authorization+'\\n';}}catch(e){}}}catch(e){}try{for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);if(k&&/token|jwt|auth/i.test(k)){out+=localStorage.getItem(k)+'\\n';}}}catch(e){}try{for(var i=0;i<sessionStorage.length;i++){out+=sessionStorage.getItem(sessionStorage.key(i))+'\\n';}}catch(e){}try{out+=document.cookie+'\\n';}catch(e){}return out;}catch(e){return '';}})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (loggedIn || finishing || unipusChecking || value == null) {
                            return;
                        }
                        try {
                            String raw = value;
                            if (raw.startsWith("\"") && raw.endsWith("\"")) {
                                raw = new org.json.JSONTokener(raw).nextValue().toString();
                            }
                            String found = "";
                            java.util.regex.Matcher m = java.util.regex.Pattern.compile("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}").matcher(raw);
                            if (m.find()) {
                                found = m.group(0);
                            } else {
                                java.util.regex.Matcher m2 = java.util.regex.Pattern.compile("JWT:([A-Za-z0-9._-]{20,})").matcher(raw);
                                if (m2.find()) {
                                    found = m2.group(1);
                                }
                            }
                            if (found.length() < 12) {
                                return;
                            }
                            unipusDetectedJwt = found;
                            long now = System.currentTimeMillis();
                            if (now - lastUnipusCheckAt < 2500L) {
                                return;
                            }
                            lastUnipusCheckAt = now;
                            unipusChecking = true;
                            final String fw = found;
                            final String ck = collectHostCookies(new String[]{"https://unipus.cn", "https://ucloud.unipus.cn", "https://sso.unipus.cn", "https://uai.unipus.cn"});
                            new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    final boolean ok = UnipusClient.checkAlive(fw, ck);
                                    ui.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            unipusChecking = false;
                                            if (ok && !loggedIn && !finishing) {
                                                saveUnipusAndFinish(fw, ck);
                                            }
                                        }
                                    });
                                }
                            }).start();
                        } catch (Exception ignored) {
                        }
                    }
                });
    }    private void saveUnipusAndFinish(String jwt, String ck) {
        if (finishing) {
            return;
        }
        finishing = true;
        loggedIn = true;
        ui.removeCallbacks(webPoll);
        Prefs p = Prefs.get(this);
        p.unipusJwt = jwt == null ? "" : jwt;
        p.unipusCookie = ck == null ? "" : ck;
        p.save();
        Logx.i("unipus login ok jwt len=" + p.unipusJwt.length() + " ck len=" + p.unipusCookie.length());
        Toast.makeText(this, "U校园登录已保存", Toast.LENGTH_SHORT).show();
        SyncJobService.schedule(this);
        setResult(RESULT_OK, new Intent());
        finish();
    }
    private void injectKt51Sniffer() {
        if (web == null) {
            return;
        }
        String wrap = "(function(){var fn=" + KT51_SNIFF_JS + ";"
                + "function inj(w){try{if(!w.__z51_hooked){var s=w.document.createElement('script');s.textContent='(function(){'+fn.toString()+'})()';(w.document.head||w.document.documentElement).appendChild(s);}}catch(e){}try{var ifs=w.document.querySelectorAll('iframe');for(var i=0;i<ifs.length;i++){(function(f){if(!f.__z51_l){f.__z51_l=true;f.addEventListener('load',function(){inj(f.contentWindow);});}})(ifs[i]);inj(ifs[i].contentWindow);}}catch(e){}}"
                + "inj(window);})();";
        web.evaluateJavascript(wrap, null);
    }
    private void pollKt51Sniff() {
        if (!kt51Mode || finishing || web == null) {
            return;
        }
        web.evaluateJavascript(
                "(function(){try{var out=[];function g(w){try{if(w.__z51_buf&&w.__z51_buf.length){out=out.concat(w.__z51_buf);w.__z51_buf=[];}}catch(e){}try{var fs=w.frames;for(var i=0;i<fs.length;i++){g(fs[i]);}}catch(e){}}g(window);return out.length?JSON.stringify(out):'';}catch(e){return '';}})()",
                new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (finishing || value == null || value.length() < 4) {
                            return;
                        }
                        try {
                            String raw = value;
                            if (raw.startsWith("\"") && raw.endsWith("\"")) {
                                raw = new org.json.JSONTokener(raw).nextValue().toString();
                            }
                            if (raw.trim().length() < 3) {
                                return;
                            }
                            org.json.JSONArray arr = new org.json.JSONArray(raw);
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject item = arr.optJSONObject(i);
                                if (item == null) {
                                    continue;
                                }
                                String key = item.optString("method", "") + "|" + item.optString("url", "");
                                if (!kt51SeenKeys.contains(key)) {
                                    kt51SeenKeys.add(key);
                                    kt51Captured.put(item);
                                }
                            }
                            if (kt51Captured.length() > 0) {
                                tvTip.setText("已嗅探到 " + kt51Captured.length() + " 条接口响应。点进作业页加载出作业列表后，点下方按钮保存即可。");
                            }
                        } catch (Exception ignored) {
                        }
                    }
                });
    }    private void saveKt51AndFinish(String ck) {
        if (finishing) {
            return;
        }
        finishing = true;
        loggedIn = true;
        ui.removeCallbacks(webPoll);
        Prefs p = Prefs.get(this);
        p.kt51Cookie = ck == null ? "" : ck;
        if (kt51Captured.length() > 0) {
            p.kt51SniffJson = kt51Captured.toString();
        }
        p.save();
        Logx.i("51 login saved cookie len=" + p.kt51Cookie.length() + " sniff=" + kt51Captured.length());
        Toast.makeText(this, "51外语课堂数据已保存（嗅探 " + kt51Captured.length() + " 条）", Toast.LENGTH_SHORT).show();
        SyncJobService.schedule(this);
        setResult(RESULT_OK, new Intent());
        finish();
    }
    private String collectYktCookies(boolean forceLog) {
        Map<String, String> jar = new LinkedHashMap<String, String>();
        for (String host : YKT_HOSTS) {
            mergeCookieJar(jar, CookieManager.getInstance().getCookie(host));
        }
        mergeCookieJar(jar, CookieManager.getInstance().getCookie("https://" + selectedYktHost));
        String keys = jar.keySet().toString();
        if (forceLog || !keys.equals(lastLoggedYktCookieKeys)) {
            lastLoggedYktCookieKeys = keys;
            Logx.i("ykt cookies: " + keys);
        }
        return YuketangAuth.serializeJar(jar);
    }

    private String collectCookies() {
        Map<String, String> jar = new LinkedHashMap<String, String>();
        for (String host : HOSTS) {
            mergeCookieJar(jar, CookieManager.getInstance().getCookie(host));
        }
        Logx.i("collected cookies: " + jar.keySet());
        return YuketangAuth.serializeJar(jar);
    }

    private static void mergeCookieJar(Map<String, String> jar, String raw) {
        if (raw == null) {
            return;
        }
        for (String part : raw.split(";")) {
            String kv = part.trim();
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String k = kv.substring(0, eq).trim();
            String v = kv.substring(eq + 1).trim();
            if (k.length() == 0) {
                continue;
            }
            if (!jar.containsKey(k) || v.length() > 0) {
                jar.put(k, v);
            }
        }
    }
}