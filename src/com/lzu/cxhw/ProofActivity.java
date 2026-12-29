package com.lzu.cxhw;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 「我已写完」证明页：拍照/相册（最多 5 张）→ 每张 OCR → 大模型判断与本作业是否相关
 * → 只要有一张不符就判不符 → 全部相符再问「是不是你自己写的」
 * → 是：AI 鼓励并记完成；不是：AI 最凶地反问；不符：AI 怒斥「自欺欺人」。
 */
public class ProofActivity extends Activity {

    public static final String EXTRA_KEY = "proof_key";
    public static final String EXTRA_NAME = "proof_name";
    public static final String EXTRA_COURSE = "proof_course";
    public static final String EXTRA_DEADLINE = "proof_deadline";
    public static final String EXTRA_DETAIL = "proof_detail";

    public static final String OCR_URL = "https://api.ocr.space/parse/image";
    public static final String OCR_DEMO_KEY = "helloworld";

    private static final int REQ_CAMERA = 2301;
    private static final int REQ_GALLERY = 2302;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<File> shots = new ArrayList<File>();

    private String key = "";
    private String name = "";
    private String course = "";
    private long deadline = 0L;
    private String detail = "";
    private File cameraOut;

    private ImageView ivProof;
    private TextView tvWho;
    private TextView tvOcr;
    private TextView tvVerdict;
    private TextView btnSubmit;
    private View rowHonest;
    private boolean judging;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_proof);
        EdgeToEdge.apply(this, null, null);
        Intent it = getIntent();
        key = it == null ? "" : safe(it.getStringExtra(EXTRA_KEY));
        name = it == null ? "" : safe(it.getStringExtra(EXTRA_NAME));
        course = it == null ? "" : safe(it.getStringExtra(EXTRA_COURSE));
        deadline = it == null ? 0L : it.getLongExtra(EXTRA_DEADLINE, 0L);
        detail = it == null ? "" : safe(it.getStringExtra(EXTRA_DETAIL));

        tvWho = (TextView) findViewById(R.id.tvProofWho);
        tvWho.setText((course.length() > 0 ? course + " · " : "") + name
                + (deadline > 0 ? "　（截止 " + Parse.fmtDateTime(deadline) + "）" : ""));

        ivProof = (ImageView) findViewById(R.id.ivProof);
        tvOcr = (TextView) findViewById(R.id.tvOcr);
        tvVerdict = (TextView) findViewById(R.id.tvVerdict);
        btnSubmit = (TextView) findViewById(R.id.btnSubmit);
        rowHonest = findViewById(R.id.rowHonest);

        findViewById(R.id.btnShoot).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shoot();
            }
        });
        findViewById(R.id.btnPick).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (shots.size() >= 5) {
                    Toast.makeText(ProofActivity.this, "最多 5 张", Toast.LENGTH_SHORT).show();
                    return;
                }
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("image/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(i, REQ_GALLERY);
                } catch (Exception e) {
                    Toast.makeText(ProofActivity.this, "这台手机没有可用的相册选择器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        btnSubmit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submit();
            }
        });
        findViewById(R.id.btnHonest).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                assertIndependent(true);
            }
        });
        findViewById(R.id.btnDishonest).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                assertIndependent(false);
            }
        });
        findViewById(R.id.btnBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
    }

    private void shoot() {
        if (shots.size() >= 5) {
            Toast.makeText(this, "最多 5 张", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            File dir = new File(getFilesDir(), "proof");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            cameraOut = new File(dir, "shot_" + System.currentTimeMillis() + ".jpg");
            Uri uri = ProofProvider.uriFor(cameraOut.getName());
            Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_CAMERA);
        } catch (Exception e) {
            Logx.w("proof camera failed: " + e);
            Toast.makeText(this, "打不开相机：" + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) {
            return;
        }
        try {
            if (requestCode == REQ_CAMERA) {
                if (cameraOut != null && cameraOut.exists() && cameraOut.length() > 1000) {
                    shots.add(cameraOut);
                    showPic(cameraOut);
                    refreshCount();
                } else {
                    Toast.makeText(this, "相机没写回照片，换「从相册选」试试", Toast.LENGTH_LONG).show();
                }
            } else if (requestCode == REQ_GALLERY && data != null) {
                List<Uri> uris = new ArrayList<Uri>();
                ClipData cp = data.getClipData();
                if (cp != null) {
                    for (int i = 0; i < cp.getItemCount(); i++) {
                        uris.add(cp.getItemAt(i).getUri());
                    }
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }
                for (Uri src : uris) {
                    if (shots.size() >= 5) {
                        break;
                    }
                    File f = copyIn(src);
                    if (f != null) {
                        shots.add(f);
                        showPic(f);
                    }
                }
                refreshCount();
            }
        } catch (Exception e) {
            Logx.w("proof pic failed: " + e);
            Toast.makeText(this, "读取图片失败：" + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    private File copyIn(Uri src) throws Exception {
        File dir = new File(getFilesDir(), "proof");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File f = new File(dir, "pick_" + System.currentTimeMillis() + "_" + shots.size() + ".jpg");
        InputStream in = getContentResolver().openInputStream(src);
        OutputStream out = new FileOutputStream(f);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        out.close();
        in.close();
        return f;
    }

    private void refreshCount() {
        tvOcr.setText(shots.isEmpty() ? "" : "已选 " + shots.size() + " 张（最多 5 张）");
        tvVerdict.setVisibility(View.GONE);
        rowHonest.setVisibility(View.GONE);
    }

    private void showPic(File f) {
        try {
            Bitmap bm = decode(f, 1400);
            if (bm != null) {
                ivProof.setImageBitmap(bm);
            }
            Logx.i("proof pic: " + f.getName() + " " + f.length() + "B");
        } catch (Throwable t) {
            Logx.w("proof show pic failed: " + t);
        }
    }

    private void submit() {
        if (judging) {
            return;
        }
        if (shots.isEmpty()) {
            Toast.makeText(this, "先拍一张或选一张作业照片", Toast.LENGTH_SHORT).show();
            return;
        }
        judging = true;
        btnSubmit.setText("识别中…");
        final List<File> list = new ArrayList<File>(shots);

        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<String> texts = new ArrayList<String>();
                String err = null;
                for (int i = 0; i < list.size(); i++) {
                    final int idx = i;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            tvOcr.setText("正在识别第 " + (idx + 1) + "/" + list.size() + " 张…");
                        }
                    });
                    String ocr = "";
                    try {
                        byte[] jpg = compress(list.get(i));
                        Map<String, String> f = new HashMap<String, String>();
                        f.put("apikey", OCR_DEMO_KEY);
                        f.put("language", "chs");
                        f.put("OCREngine", "2");
                        f.put("scale", "true");
                        Http.Resp r = Http.postMultipart(OCR_URL, f, "file", "proof.jpg", jpg);
                        if (!r.ok()) {
                            err = "OCR 请求失败：" + (r.error != null ? r.error : "HTTP " + r.code);
                            break;
                        }
                        ocr = parseOcr(r.body);
                    } catch (Throwable t) {
                        err = "OCR 出错：" + t.getClass().getSimpleName();
                        break;
                    }
                    texts.add(ocr);
                }
                final String error = err;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (error != null) {
                            judging = false;
                            btnSubmit.setText("识别并判断");
                            tvOcr.setText(error);
                            return;
                        }
                        judgeAll(texts);
                    }
                });
            }
        }, "cxhw-proof-ocr").start();
    }

    /** 每张都要判；只要有一张不符（或认不出字），就算不符。 */
    private void judgeAll(final List<String> texts) {
        tvOcr.setText("正在判断这 " + texts.size() + " 张是不是这份作业…");
        final Prefs p = Prefs.get(this);
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean bad = false;
                String badWhy = "";
                for (int i = 0; i < texts.size(); i++) {
                    String t = texts.get(i);
                    if (t == null || t.trim().length() < 6) {
                        bad = true;
                        badWhy = "第 " + (i + 1) + " 张认不出字";
                        break;
                    }
                    if (!Summarizer.proofRelated(p, course, name, detail, t)) {
                        bad = true;
                        badWhy = "第 " + (i + 1) + " 张跟这份作业没关系";
                        break;
                    }
                }
                final boolean fail = bad;
                final String why = badWhy;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        judging = false;
                        btnSubmit.setText("重新识别");
                        if (fail) {
                            String msg = Summarizer.proofScoldFake(p, name);
                            showVerdict(msg, "#C53030");
                            tvOcr.setText("没通过：" + why + "。");
                            Logx.i("proof judged unrelated: " + why);
                        } else {
                            tvVerdict.setVisibility(View.VISIBLE);
                            tvVerdict.setTextColor(Color.parseColor("#2F855A"));
                            tvVerdict.setText("✓ " + texts.size() + " 张都像是这份作业。\n最后确认一下：");
                            rowHonest.setVisibility(View.VISIBLE);
                            tvOcr.setText("全部通过，回答下面那个问题就记完成。");
                        }
                    }
                });
            }
        }, "cxhw-proof-judge").start();
    }

    private void assertIndependent(final boolean honest) {
        rowHonest.setVisibility(View.GONE);
        final Prefs p = Prefs.get(this);
        tvOcr.setText("正在生成反馈…");
        final String img = shots.isEmpty() ? "" : shots.get(0).getAbsolutePath();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long early = deadline > 0 ? Math.max(0L, deadline - System.currentTimeMillis()) : 0L;
                String msg = honest ? Summarizer.proofPraise(p, name, early) : Summarizer.proofScoldCheat(p, name);
                Stats.record(p, key, name, course, deadline, honest, true, img, msg);
                CalendarSyncer.markDone(ProofActivity.this, p, key);
                final String text = msg;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        showVerdict(text, honest ? "#2F855A" : "#C53030");
                        tvOcr.setText(honest ? "已记为完成。" : "已记下。自己重做一遍再来证明。");
                        btnSubmit.setEnabled(false);
                        btnSubmit.setAlpha(0.5f);
                        CxhwWidget.updateAll(ProofActivity.this);
                if (p.watchSyncEnabled) { WatchBridge.pushToWatchAsync(ProofActivity.this); }
                    }
                });
            }
        }, "cxhw-proof-feedback").start();
    }

    private void showVerdict(String text, String color) {
        tvVerdict.setVisibility(View.VISIBLE);
        tvVerdict.setText(text);
        try {
            tvVerdict.setTextColor(Color.parseColor(color));
        } catch (Exception ignored) {
        }
    }

    private static String parseOcr(String body) {
        try {
            JSONObject o = new JSONObject(body);
            if (o.optBoolean("IsErroredOnProcessing", false)) {
                return "";
            }
            JSONArray arr = o.optJSONArray("ParsedResults");
            if (arr == null || arr.length() == 0) {
                return "";
            }
            String t = arr.optJSONObject(0).optString("ParsedText", "");
            return t == null ? "" : t.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] compress(File f) {
        Bitmap bm = decode(f, 1100);
        if (bm == null) {
            return new byte[0];
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.JPEG, 82, bos);
        return bos.toByteArray();
    }

    private static Bitmap decode(File f, int maxW) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int scale = 1;
            while (o.outWidth / scale > maxW) {
                scale *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = Math.max(1, scale);
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try {
            ui.removeCallbacksAndMessages(null);
        } catch (Exception ignored) {
        }
    }
}
