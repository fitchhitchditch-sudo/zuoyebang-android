package com.lzu.cxhw;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Calendar;

/**
 * 手动添加：截图 + 描述 + 截止时间，直接生成一条日历日程（不用等自动同步）。
 */
public class ManualActivity extends Activity {

    private static final int REQ_IMAGE = 21;

    /** 从主页「长按 → 修改」传进来的参数：有 key 就是编辑模式。 */
    public static final String EXTRA_KEY = "key";
    public static final String EXTRA_EID = "eid";
    public static final String EXTRA_COURSE = "course";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_DL = "dl";

    private EditText etCourse;
    private EditText etName;
    private EditText etNote;
    private TextView tvDeadline;
    private TextView tvPlan;
    private TextView tvHint;
    private ImageView ivImage;
    private CheckBox cbNag;
    private Button btnClearPlan;
    private Button btnProof;

    private final Calendar when = Calendar.getInstance();
    private long plannedMs = 0L;
    private String imagePath = "";

    private boolean editing = false;
    private String editKey = "";
    private long editEid = 0L;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_manual);
        EdgeToEdge.apply(this, findViewById(R.id.manualScroll), null);

        etCourse = (EditText) findViewById(R.id.etMCourse);
        etName = (EditText) findViewById(R.id.etMName);
        etNote = (EditText) findViewById(R.id.etMNote);
        tvDeadline = (TextView) findViewById(R.id.tvMDeadline);
        tvPlan = (TextView) findViewById(R.id.tvMPlan);
        tvHint = (TextView) findViewById(R.id.tvMHint);
        ivImage = (ImageView) findViewById(R.id.ivMImage);
        cbNag = (CheckBox) findViewById(R.id.cbMNag);
        btnClearPlan = (Button) findViewById(R.id.btnMClearPlan);
        btnProof = (Button) findViewById(R.id.btnMProof);

        Intent in = getIntent();
        editKey = in.getStringExtra(EXTRA_KEY) == null ? "" : in.getStringExtra(EXTRA_KEY);
        editEid = in.getLongExtra(EXTRA_EID, 0L);
        editing = editKey.length() > 0;

        if (editing) {
            TextView tvTitle = (TextView) findViewById(R.id.tvManualTitle);
            TextView tvSub = (TextView) findViewById(R.id.tvManualSub);
            if (tvTitle != null) {
                tvTitle.setText("作业详情");
            }
            if (tvSub != null) {
                tvSub.setText("可直接提交完成证明，或修改课程名、截止与计划时间");
            }
            String c = in.getStringExtra(EXTRA_COURSE);
            String n = in.getStringExtra(EXTRA_NAME);
            long dl = in.getLongExtra(EXTRA_DL, 0L);
            if (c != null) {
                etCourse.setText(c);
            }
            if (n != null) {
                etName.setText(n);
            }
            if (dl > 0) {
                when.setTimeInMillis(dl);
            }
            Prefs p = Prefs.get(this);
            plannedMs = CalendarSyncer.getPlanned(p, editKey);
            cbNag.setChecked(Nag.watching(p, editKey));
            try {
                JSONObject record = new JSONObject(p.syncMap).getJSONObject(editKey);
                String old = record.has("note") && record.has("image")
                        ? "" : CalendarSyncer.eventDescription(this, editEid);
                etNote.setText(record.optString("note", CalendarSyncer.legacyNote(old)));
                imagePath = record.optString("image", CalendarSyncer.legacyImage(old));
                if (!imagePath.isEmpty() && new File(imagePath).getCanonicalFile().getParentFile()
                        .equals(new File(getFilesDir(), "manual").getCanonicalFile())) {
                    showImage();
                }
            } catch (Exception e) {
                Logx.w("read edit fields failed: " + e);
            }
            Button btn = (Button) findViewById(R.id.btnMCreate);
            btn.setText("💾 保存修改");
            tvHint.setVisibility(View.VISIBLE);
            tvHint.setText("保存后会保留你的修改，同步时不会覆盖。");
            btnProof.setVisibility(View.VISIBLE);
            btnProof.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openProof();
                }
            });
        } else {
            when.add(Calendar.HOUR_OF_DAY, 3);
            when.set(Calendar.MINUTE, 0);
            when.set(Calendar.SECOND, 0);
            when.set(Calendar.MILLISECOND, 0);
        }
        renderDeadline();
        renderPlan();

        Button btnPickPlan = (Button) findViewById(R.id.btnMPickPlan);
        btnPickPlan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickPlannedTime();
            }
        });
        btnClearPlan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                plannedMs = 0L;
                renderPlan();
            }
        });

        Button btnDate = (Button) findViewById(R.id.btnMPickDate);
        btnDate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickDate();
            }
        });

        Button btnTime = (Button) findViewById(R.id.btnMPickTime);
        btnTime.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickTime();
            }
        });

        Button btnImage = (Button) findViewById(R.id.btnMImage);
        btnImage.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.setType("image/*");
                i.addCategory(Intent.CATEGORY_OPENABLE);
                try {
                    startActivityForResult(i, REQ_IMAGE);
                } catch (Exception e) {
                    Logx.e("pick image failed: " + e);
                    tvHint.setText("这台设备没有可用的图片选择器，只能先不附截图。");
                }
            }
        });

        Button btnCreate = (Button) findViewById(R.id.btnMCreate);
        if (!editing && (!Prefs.get(this).writeCalendar || !CalendarSyncer.hasPermission(this))) {
            btnCreate.setText("保存到待办");
        }
        btnCreate.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                create();
            }
        });
    }

    private void renderDeadline() {
        tvDeadline.setText("已选截止：" + Parse.fmtDateTime(when.getTimeInMillis()));
    }

    private void renderPlan() {
        if (tvPlan == null) {
            return;
        }
        if (plannedMs > 0L) {
            tvPlan.setText("计划写完：" + Parse.fmtDateTime(plannedMs) + "（到点会提醒你交证明）");
            if (btnClearPlan != null) {
                btnClearPlan.setVisibility(View.VISIBLE);
            }
        } else {
            tvPlan.setText("未设置计划写完时间");
            if (btnClearPlan != null) {
                btnClearPlan.setVisibility(View.GONE);
            }
        }
    }

    private void pickPlannedTime() {
        final long dl = when.getTimeInMillis();
        long now = System.currentTimeMillis();
        if (dl <= now + 60000L) {
            Toast.makeText(this, "离截止不足一分钟，无法再设置计划提醒", Toast.LENGTH_SHORT).show();
            return;
        }
        long initial = plannedMs > now && plannedMs < dl ? plannedMs
                : Math.min(dl - 60000L, now + 2L * 3600000L);
        Picker.pick(this, "预计写完时间", initial, new Picker.Done() {
            @Override
            public void onPicked(long ms) {
                if (dl > 0L && ms >= dl) {
                    warnPlanAfterDeadline(dl, true);
                    return;
                }
                if (ms <= System.currentTimeMillis()) {
                    Toast.makeText(ManualActivity.this, "请选择晚于现在的时间", Toast.LENGTH_SHORT).show();
                    return;
                }
                plannedMs = ms;
                renderPlan();
            }
        });
    }

    private void warnPlanAfterDeadline(long dl, final boolean repick) {
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("计划时间需要提前")
                .setMessage("请在 " + Parse.fmtDateTime(dl) + " 截止前留出提交时间。")
                .setPositiveButton("重新选", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (repick) {
                            pickPlannedTime();
                        }
                    }
                })
                .setNegativeButton("算了", null)
                .create();
        Glass.show(dlg);
    }

    private void openProof() {
        Intent it = new Intent(this, ProofActivity.class);
        it.putExtra(ProofActivity.EXTRA_KEY, editKey);
        it.putExtra(ProofActivity.EXTRA_COURSE, etCourse.getText().toString().trim());
        it.putExtra(ProofActivity.EXTRA_NAME, etName.getText().toString().trim());
        it.putExtra(ProofActivity.EXTRA_DEADLINE, when.getTimeInMillis());
        it.putExtra(ProofActivity.EXTRA_DETAIL, etNote.getText().toString().trim());
        startActivity(it);
        finish();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            tvHint.setVisibility(View.VISIBLE);
            String selected = copyImage(data.getData());
            if (!selected.isEmpty()) {
                imagePath = selected;
                try {
                    showImage();
                    tvHint.setText("截图已附上，生成日程后路径会写在备注里。");
                } catch (Exception e) {
                    Logx.w("preview image failed: " + e);
                }
            } else {
                tvHint.setText("截图没存下来，可以再选一次。");
            }
        }
    }

    private void showImage() {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(imagePath, options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 512) {
            options.inSampleSize *= 2;
        }
        ivImage.setImageBitmap(BitmapFactory.decodeFile(imagePath, options));
    }

    /** 把选的图片拷进 App 自己的目录，避免授权过期后看不到。 */
    private String copyImage(Uri uri) {
        InputStream in = null;
        FileOutputStream out = null;
        try {
            File dir = new File(getFilesDir(), "manual");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File f = new File(dir, "shot_" + System.currentTimeMillis() + ".jpg");
            in = getContentResolver().openInputStream(uri);
            out = new FileOutputStream(f);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            Logx.i("manual image saved: " + f.getAbsolutePath());
            return f.getAbsolutePath();
        } catch (Exception e) {
            Logx.e("save manual image failed: " + e);
            return "";
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void create() {
        String name = etName.getText().toString().trim();
        if (name.length() == 0) {
            tvHint.setVisibility(View.VISIBLE);
            tvHint.setText("先写一句作业内容，比如「第九章习题 1–5 题」。");
            etName.requestFocus();
            return;
        }
        long dl = when.getTimeInMillis();
        if (dl < System.currentTimeMillis() - 6L * 3600 * 1000) {
            tvHint.setVisibility(View.VISIBLE);
            tvHint.setText("这个截止时间已经过去很久了，换个时间吧。");
            return;
        }
        if (plannedMs > 0L && plannedMs >= dl) {
            warnPlanAfterDeadline(dl, true);
            return;
        }
        String course = etCourse.getText().toString().trim();
        String note = etNote.getText().toString().trim();
        Prefs p = Prefs.get(this);
        Assignment a = new Assignment();
        a.key = editKey;
        a.courseName = course;
        a.name = name;
        a.deadlineMs = dl;
        if (!CalendarSyncer.saveEntry(this, p, a, note, imagePath)) {
            tvHint.setVisibility(View.VISIBLE);
            tvHint.setText("保存失败，请返回列表确认这条作业是否还在。");
            return;
        }
        CalendarSyncer.setPlanned(this, p, a.key, plannedMs);
        if (cbNag.isChecked()) {
            Nag.watch(this, p, a.key, course, name, dl);
        } else {
            Nag.stopWatching(this, p, a.key);
        }
        String message = a.eventId > 0 ? "已保存到待办和日历" : "已保存到本地待办";
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        setResult(RESULT_OK);
        finish();
    }

    private void pickDate() {
        final int[] sel = new int[]{
                when.get(Calendar.YEAR),
                when.get(Calendar.MONTH) + 1,
                when.get(Calendar.DAY_OF_MONTH)};
        final int[] step = new int[]{0};
        final AlertDialog[] dlgRef = new AlertDialog[1];

        final LinearLayout card = pickerCard();
        final LinearLayout head = pickerHead(card, dateText(sel));
        final DialView dial = new DialView(this);
        card.addView(dial, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        final TextView btnLeft = pickerAction(card, "取消");
        final TextView btnRight = pickerAction(card, "下一步");

        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                int dm = daysInMonth(sel[0], sel[1]);
                if (sel[2] > dm) {
                    sel[2] = dm;
                }
                pickerHeadText(head, dateText(sel));
                if (step[0] == 0) {
                    dial.setMode(DialView.MODE_MONTH);
                    dial.setValue(sel[1]);
                    btnLeft.setText("取消");
                    btnRight.setText("下一步");
                } else if (step[0] == 1) {
                    dial.setDays(dm);
                    dial.setMode(DialView.MODE_DAY);
                    dial.setValue(sel[2]);
                    btnLeft.setText("上一步");
                    btnRight.setText("好");
                } else {
                    dial.setMode(DialView.MODE_YEAR);
                    dial.setYearBase(sel[0] - 5);
                    dial.setValue(sel[0]);
                    btnLeft.setText("返回日期");
                    btnRight.setText("好");
                }
            }
        };

        final Runnable confirm = new Runnable() {
            @Override
            public void run() {
                int dm = daysInMonth(sel[0], sel[1]);
                when.set(Calendar.YEAR, sel[0]);
                when.set(Calendar.MONTH, sel[1] - 1);
                when.set(Calendar.DAY_OF_MONTH, Math.min(sel[2], dm));
                showDeadline();
                if (dlgRef[0] != null) {
                    dlgRef[0].dismiss();
                }
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        pickTime();
                    }
                }, 260);
            }
        };

        dial.setListener(new DialView.Listener() {
            @Override
            public void onChanged(int value) {
                if (step[0] == 0) {
                    sel[1] = value;
                } else if (step[0] == 1) {
                    sel[2] = value;
                } else {
                    sel[0] = value;
                }
                int dm = daysInMonth(sel[0], sel[1]);
                if (sel[2] > dm) {
                    sel[2] = dm;
                }
                pickerHeadText(head, dateText(sel));
            }

            @Override
            public void onSettled(int value) {
                onChanged(value);
                if (step[0] == 0) {
                    step[0] = 1;
                    apply.run();
                } else {
                    confirm.run();
                }
            }
        });

        head.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                step[0] = step[0] == 2 ? 1 : 2;
                apply.run();
            }
        });

        final AlertDialog dlg = new AlertDialog.Builder(this).setView(card).create();
        dlgRef[0] = dlg;
        btnLeft.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (step[0] == 2) {
                    step[0] = 1;
                    apply.run();
                } else if (step[0] == 1) {
                    step[0] = 0;
                    apply.run();
                } else {
                    dlg.dismiss();
                }
            }
        });
        btnRight.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (step[0] == 0) {
                    step[0] = 1;
                    apply.run();
                } else {
                    confirm.run();
                }
            }
        });
        apply.run();
        Glass.showPlain(dlg);
    }

    private void pickTime() {
        final int[] sel = new int[]{
                when.get(Calendar.HOUR_OF_DAY),
                Math.min(59, Math.max(0, when.get(Calendar.MINUTE)))};
        final int[] step = new int[]{0};
        final AlertDialog[] dlgRef = new AlertDialog[1];

        final LinearLayout card = pickerCard();
        final LinearLayout head = pickerHead(card, timeText(sel[0], sel[1]));
        final DialView dial = new DialView(this);
        card.addView(dial, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        final TextView btnLeft = pickerAction(card, "取消");
        final TextView btnRight = pickerAction(card, "下一步");

        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                pickerHeadText(head, timeText(sel[0], sel[1]));
                if (step[0] == 0) {
                    dial.setMode(DialView.MODE_HOUR);
                    dial.setValue(sel[0]);
                    btnLeft.setText("取消");
                    btnRight.setText("下一步");
                } else {
                    dial.setMode(DialView.MODE_MINUTE);
                    dial.setValue(sel[1]);
                    btnLeft.setText("上一步");
                    btnRight.setText("好");
                }
            }
        };

        final Runnable confirm = new Runnable() {
            @Override
            public void run() {
                when.set(Calendar.HOUR_OF_DAY, sel[0]);
                when.set(Calendar.MINUTE, sel[1]);
                when.set(Calendar.SECOND, 0);
                showDeadline();
                if (dlgRef[0] != null) {
                    dlgRef[0].dismiss();
                }
            }
        };

        dial.setListener(new DialView.Listener() {
            @Override
            public void onChanged(int value) {
                if (step[0] == 0) {
                    sel[0] = value;
                } else {
                    sel[1] = value;
                }
                pickerHeadText(head, timeText(sel[0], sel[1]));
            }

            @Override
            public void onSettled(int value) {
                onChanged(value);
                if (step[0] == 0) {
                    step[0] = 1;
                    apply.run();
                } else {
                    confirm.run();
                }
            }
        });

        final AlertDialog dlg = new AlertDialog.Builder(this).setView(card).create();
        dlgRef[0] = dlg;
        btnLeft.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (step[0] == 1) {
                    step[0] = 0;
                    apply.run();
                } else {
                    dlg.dismiss();
                }
            }
        });
        btnRight.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (step[0] == 0) {
                    step[0] = 1;
                    apply.run();
                } else {
                    confirm.run();
                }
            }
        });
        apply.run();
        Glass.showPlain(dlg);
    }


    private LinearLayout pickerCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_picker_card);
        return card;
    }

    private LinearLayout pickerHead(LinearLayout card, String text) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setBackgroundResource(R.drawable.bg_picker_head);
        head.setPadding(dp(20), dp(18), dp(20), dp(16));
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(22f);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        head.addView(tv);
        card.addView(head, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return head;
    }

    private void pickerHeadText(LinearLayout head, String text) {
        for (int i = 0; i < head.getChildCount(); i++) {
            View v = head.getChildAt(i);
            if (v instanceof TextView) {
                ((TextView) v).setText(text);
                return;
            }
        }
    }


    private LinearLayout actionRow;

    private TextView pickerAction(LinearLayout card, String label) {
        LinearLayout row = getRow(card);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(15f);
        tv.setTextColor(0xFF7C6CF8);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return tv;
    }

    private LinearLayout getRow(LinearLayout card) {
        if (actionRow == null || actionRow.getParent() != card) {
            actionRow = new LinearLayout(this);
            actionRow.setOrientation(LinearLayout.HORIZONTAL);
            actionRow.setPadding(dp(8), dp(2), dp(8), dp(8));
            card.addView(actionRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        return actionRow;
    }

    private String dateText(int[] sel) {
        return sel[0] + "年" + sel[1] + "月" + sel[2] + "日";
    }

    private String timeText(int h, int m) {
        return two(h) + ":" + two(m);
    }

    private String two(int v) {
        return v < 10 ? "0" + v : String.valueOf(v);
    }

    private int daysInMonth(int year, int month1) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.YEAR, year);
        c.set(Calendar.MONTH, month1 - 1);
        c.set(Calendar.DAY_OF_MONTH, 1);
        return c.getActualMaximum(Calendar.DAY_OF_MONTH);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void showDeadline() {
        if (tvDeadline == null) {
            return;
        }
        tvDeadline.setText("已选截止：" + Parse.fmtDateTime(when.getTimeInMillis()));
    }
}