package com.lzu.cxhw;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.List;

/** 历史作业：总体评级（A/B/C/D）+ 每条完成记录（照片、提前多久、当时的 AI 评价）。 */
public class HistoryActivity extends Activity {

    private static final android.util.LruCache<String, Bitmap> HIST_MEM =
            new android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
                @Override
                protected int sizeOf(String k, Bitmap b) {
                    return b == null ? 0 : b.getByteCount();
                }
            };
    private static final java.util.concurrent.ExecutorService HIST_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(2);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_history);
        EdgeToEdge.apply(this, findViewById(R.id.histScroll), null);

        Prefs p = Prefs.get(this);
        TextView tvGrade = (TextView) findViewById(R.id.tvGrade);
        TextView tvGradeLine = (TextView) findViewById(R.id.tvGradeLine);
        TextView tvEmpty = (TextView) findViewById(R.id.tvHistEmpty);
        LinearLayout ll = (LinearLayout) findViewById(R.id.llHist);

        tvGrade.setText(Stats.grade(p));
        tvGradeLine.setText(Stats.gradeLine(p));

        List<Stats.One> all = Stats.all(p);
        if (all.isEmpty()) {
            tvEmpty.setVisibility(View.VISIBLE);
            ll.setVisibility(View.GONE);
        } else {
            tvEmpty.setVisibility(View.GONE);
            ll.setVisibility(View.VISIBLE);
            // 新的在前
            for (int i = all.size() - 1; i >= 0; i--) {
                ll.addView(row(all.get(i), i));
            }
        }

        findViewById(R.id.btnHistBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
    }

    private View row(final Stats.One one, int index) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_glass_card);
        card.setElevation(dp(1));
        int pad = dp(16);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        card.addView(top);

        if (one.img != null && one.img.length() > 0) {
            final ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(64), dp(64));
            ilp.rightMargin = dp(14);
            iv.setLayoutParams(ilp);
            iv.setClipToOutline(true);
            final float r = dp(10);
            iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
                }
            });
            top.addView(iv);
            final String path = one.img;
            Bitmap cached = HIST_MEM.get(path);
            if (cached != null) {
                iv.setImageBitmap(cached);
            } else {
                iv.setTag(path);
                HIST_POOL.execute(new Runnable() {
                    @Override
                    public void run() {
                        final Bitmap bm = loadImg(path);
                        if (bm != null) {
                            HIST_MEM.put(path, bm);
                        }
                        iv.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!path.equals(iv.getTag())) {
                                    return;
                                }
                                if (bm != null) {
                                    iv.setImageBitmap(bm);
                                } else {
                                    iv.setVisibility(View.GONE);
                                }
                            }
                        });
                    }
                });
            }
        }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(col);

        TextView name = new TextView(this);
        name.setText(one.name == null || one.name.length() == 0 ? "（未命名作业）" : one.name);
        name.setTextSize(15);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setTextColor(getColor(R.color.text));
        col.addView(name);

        String when = one.doneAt > 0
                ? "完成于 " + Parse.fmtDateTime(one.doneAt)
                : "完成时间未知";
        TextView meta = new TextView(this);
        meta.setText(when + "　·　" + earlyText(one.earlyMs));
        meta.setTextSize(12);
        meta.setTextColor(getColor(R.color.text_dim));
        meta.setPadding(0, dp(4), 0, 0);
        col.addView(meta);

        if (one.note != null && one.note.trim().length() > 0) {
            TextView note = new TextView(this);
            note.setText("当时：" + one.note.trim());
            note.setTextSize(12.5f);
            note.setTextColor(getColor(R.color.accent));
            note.setPadding(0, dp(8), 0, 0);
            col.addView(note);
        }

        return card;
    }

    private String earlyText(long earlyMs) {
        long h = earlyMs / 3600000L;
        if (earlyMs <= 0) {
            return "踩着截止交的";
        }
        if (h >= 24) {
            return "提前 " + (h / 24) + " 天 " + (h % 24) + " 小时";
        }
        if (h >= 1) {
            return "提前 " + h + " 小时 " + ((earlyMs % 3600000L) / 60000L) + " 分";
        }
        return "提前 " + (earlyMs / 60000L) + " 分钟";
    }

    private Bitmap loadImg(String path) {
        try {
            if (path == null || path.length() == 0) {
                return null;
            }
            File f = new File(path);
            if (!f.exists()) {
                return null;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 4;
            return BitmapFactory.decodeFile(path, o);
        } catch (Throwable e) {
            Logx.w("history img failed: " + e);
            return null;
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
