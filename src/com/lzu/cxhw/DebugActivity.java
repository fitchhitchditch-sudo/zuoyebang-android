package com.lzu.cxhw;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

/** 诊断页：把日志和原始响应拿出来发给开发者，用来校准接口解析。 */
public class DebugActivity extends Activity {

    private TextView tvRawHead, tvLog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_debug);
        EdgeToEdge.apply(this, findViewById(R.id.rootDebug), null);

        tvRawHead = (TextView) findViewById(R.id.tvRawHead);
        tvLog = (TextView) findViewById(R.id.tvLog);
        Button btnCopy = (Button) findViewById(R.id.btnCopy);
        Button btnShare = (Button) findViewById(R.id.btnShare);
        Button btnClear = (Button) findViewById(R.id.btnClear);

        render();

        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String all = buildReport();
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("cxhw debug", all));
                    Toast.makeText(DebugActivity.this, "已复制 " + all.length() + " 字", Toast.LENGTH_SHORT).show();
                }
            }
        });
        btnShare.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String all = buildReport();
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, "作业帮 诊断日志");
                i.putExtra(Intent.EXTRA_TEXT, all);
                try {
                    startActivity(Intent.createChooser(i, "分享/发送诊断日志"));
                } catch (Exception e) {
                    Toast.makeText(DebugActivity.this, "没有可分享的应用：" + e, Toast.LENGTH_SHORT).show();
                }
            }
        });
        btnClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Logx.clear();
                render();
                Toast.makeText(DebugActivity.this, "已清空", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void render() {
        String names = Logx.rawNames();
        tvRawHead.setText(names.length() == 0 ? "（本次运行还没有抓到的原始响应）" : names);
        String log = Logx.dump();
        tvLog.setText(log.length() == 0 ? "（暂无日志）" : log);
    }

    private String buildReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== 作业帮 诊断 ===\n");
        sb.append("时间：").append(Parse.fmtDateTime(System.currentTimeMillis())).append('\n');
        sb.append("机型：").append(android.os.Build.MANUFACTURER).append(' ')
                .append(android.os.Build.MODEL).append(" / Android ").append(android.os.Build.VERSION.RELEASE)
                .append(" / SDK ").append(android.os.Build.VERSION.SDK_INT).append('\n');
        Prefs p = Prefs.get(this);
        sb.append("登录：").append(p.loggedIn()).append(" / cookie 长度 ").append(p.cookie == null ? 0 : p.cookie.length()).append('\n');
        sb.append("雨课堂：").append(p.yktLoggedIn()).append(" / ").append(p.yktHost).append(" / cookie 长度 ").append(p.yktCookie == null ? 0 : p.yktCookie.length()).append('\n');
        sb.append("慕课：").append(p.moocLoggedIn()).append(" / cookie 长度 ").append(p.moocCookie == null ? 0 : p.moocCookie.length()).append('\n');
        sb.append("U校园：").append(p.unipusLoggedIn()).append(" / jwt 长度 ").append(p.unipusJwt == null ? 0 : p.unipusJwt.length()).append('\n');
        sb.append("51课堂：").append(p.kt51LoggedIn()).append(" / sniff 长度 ").append(p.kt51SniffJson == null ? 0 : p.kt51SniffJson.length()).append('\n');
        sb.append("上次同步：").append(p.lastSyncAt > 0 ? Parse.fmtDateTime(p.lastSyncAt) : "无")
                .append(" / ").append(p.lastSyncResult).append('\n');
        sb.append("\n===== 日志 =====\n").append(Logx.dump());
        sb.append("\n===== 原始响应（每段最多 20000 字）=====\n").append(Logx.rawDump(20000));
        return sb.toString();
    }
}
