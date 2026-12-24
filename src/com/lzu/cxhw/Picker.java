package com.lzu.cxhw;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Calendar;

/** 日期/时间圆盘选择器（主页「预计写完时间」用，和手动添加页同一套圆盘）。 */
public final class Picker {

    public interface Done {
        void onPicked(long ms);
    }

    private Picker() {
    }

    public static void pick(final Activity act, String title, long initialMs, final Done cb) {
        final Calendar when = Calendar.getInstance();
        if (initialMs > 0) {
            when.setTimeInMillis(initialMs);
        }
        pickDate(act, when, new Runnable() {
            @Override
            public void run() {
                pickTime(act, when, new Runnable() {
                    @Override
                    public void run() {
                        cb.onPicked(when.getTimeInMillis());
                    }
                });
            }
        });
    }

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }

    private static LinearLayout card(Activity a) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundResource(R.drawable.bg_picker_card);
        return c;
    }

    private static TextView head(Activity a, LinearLayout card, String text) {
        LinearLayout h = new LinearLayout(a);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setBackgroundResource(R.drawable.bg_picker_head);
        h.setPadding(dp(a, 20), dp(a, 18), dp(a, 20), dp(a, 16));
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(22f);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        h.addView(tv);
        card.addView(h, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return tv;
    }

    private static TextView action(Activity a, LinearLayout row, String label) {
        TextView tv = new TextView(a);
        tv.setText(label);
        tv.setTextSize(15f);
        tv.setTextColor(0xFF7C6CF8);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return tv;
    }

    private static void pickDate(final Activity act, final Calendar when, final Runnable done) {
        final int[] sel = new int[]{when.get(Calendar.YEAR), when.get(Calendar.MONTH) + 1, when.get(Calendar.DAY_OF_MONTH)};
        final int[] step = new int[]{0};
        final AlertDialog[] ref = new AlertDialog[1];
        final LinearLayout card = card(act);
        final TextView head = head(act, card, sel[0] + "年" + sel[1] + "月" + sel[2] + "日");
        final DialView dial = new DialView(act);
        card.addView(dial, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(act, 8), dp(act, 2), dp(act, 8), dp(act, 8));
        card.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        final TextView left = action(act, row, "取消");
        final TextView right = action(act, row, "下一步");

        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                int dm = daysInMonth(sel[0], sel[1]);
                if (sel[2] > dm) {
                    sel[2] = dm;
                }
                head.setText(sel[0] + "年" + sel[1] + "月" + sel[2] + "日");
                if (step[0] == 0) {
                    dial.setMode(DialView.MODE_MONTH);
                    dial.setValue(sel[1]);
                    left.setText("取消");
                    right.setText("下一步");
                } else if (step[0] == 1) {
                    dial.setDays(dm);
                    dial.setMode(DialView.MODE_DAY);
                    dial.setValue(sel[2]);
                    left.setText("上一步");
                    right.setText("好");
                } else {
                    dial.setMode(DialView.MODE_YEAR);
                    dial.setYearBase(sel[0] - 5);
                    dial.setValue(sel[0]);
                    left.setText("返回日期");
                    right.setText("好");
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
                if (ref[0] != null) {
                    ref[0].dismiss();
                }
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(done, 220);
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
                head.setText(sel[0] + "年" + sel[1] + "月" + sel[2] + "日");
            }

            @Override
            public void onSettled(int value) {
                onChanged(value);
                if (step[0] == 2) {
                    confirm.run();
                } else {
                    step[0]++;
                    apply.run();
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
        final AlertDialog dlg = new AlertDialog.Builder(act).setView(card).create();
        ref[0] = dlg;
        left.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (step[0] > 0) {
                    step[0]--;
                    apply.run();
                } else {
                    dlg.dismiss();
                }
            }
        });
        right.setOnClickListener(new View.OnClickListener() {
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

    private static void pickTime(final Activity act, final Calendar when, final Runnable done) {
        final int[] sel = new int[]{when.get(Calendar.HOUR_OF_DAY), Math.min(59, Math.max(0, when.get(Calendar.MINUTE)))};
        final int[] step = new int[]{0};
        final AlertDialog[] ref = new AlertDialog[1];
        final LinearLayout card = card(act);
        final TextView head = head(act, card, timeText(sel[0], sel[1]));
        final DialView dial = new DialView(act);
        card.addView(dial, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(act, 8), dp(act, 2), dp(act, 8), dp(act, 8));
        card.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        final TextView left = action(act, row, "取消");
        final TextView right = action(act, row, "下一步");

        final Runnable apply = new Runnable() {
            @Override
            public void run() {
                head.setText(timeText(sel[0], sel[1]));
                if (step[0] == 0) {
                    dial.setMode(DialView.MODE_HOUR);
                    dial.setValue(sel[0]);
                    left.setText("取消");
                    right.setText("下一步");
                } else {
                    dial.setMode(DialView.MODE_MINUTE);
                    dial.setValue(sel[1]);
                    left.setText("上一步");
                    right.setText("好");
                }
            }
        };
        final Runnable confirm = new Runnable() {
            @Override
            public void run() {
                when.set(Calendar.HOUR_OF_DAY, sel[0]);
                when.set(Calendar.MINUTE, sel[1]);
                when.set(Calendar.SECOND, 0);
                if (ref[0] != null) {
                    ref[0].dismiss();
                }
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(done, 120);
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
                head.setText(timeText(sel[0], sel[1]));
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
        final AlertDialog dlg = new AlertDialog.Builder(act).setView(card).create();
        ref[0] = dlg;
        left.setOnClickListener(new View.OnClickListener() {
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
        right.setOnClickListener(new View.OnClickListener() {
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

    private static String timeText(int h, int m) {
        return (h < 10 ? "0" + h : String.valueOf(h)) + ":" + (m < 10 ? "0" + m : String.valueOf(m));
    }

    private static int daysInMonth(int year, int month1) {
        Calendar c = Calendar.getInstance();
        c.set(year, month1 - 1, 1);
        return c.getActualMaximum(Calendar.DAY_OF_MONTH);
    }
}
