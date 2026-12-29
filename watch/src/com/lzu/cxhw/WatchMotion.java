package com.lzu.cxhw;

import android.graphics.Typeface;
import android.view.View;

/**
 * 统一的视图动画合成器与干净无衬线字体常量：
 * 将圆形表盘边缘缩放、入场弹簧与液态玻璃按压缩放乘性合成，
 * 避免多个动画器互相覆盖 scaleX / scaleY / alpha / translationY。
 */
public final class WatchMotion {

    // 显式指定 sans-serif，规避三星 One UI Watch 将 DEFAULT_BOLD 回退为宋体/衬线体
    public static final Typeface FONT_REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    public static final Typeface FONT_MEDIUM  = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface FONT_BOLD    = Typeface.create("sans-serif", Typeface.BOLD);

    private WatchMotion() {
    }

    public static final class State {
        public float circScale = 1f;
        public float circAlpha = 1f;
        public float circTransY = 0f;
        public float pressScale = 1f;
        public float introProgress = 1f;
        public float introOffsetPx = 0f;

        public void apply(View v) {
            if (v == null) { return; }
            float introScale = 0.90f + 0.10f * introProgress;
            float s = circScale * pressScale * introScale;
            if (s < 0.1f) { s = 0.1f; }
            v.setScaleX(s);
            v.setScaleY(s);
            float introA = introProgress < 0f ? 0f : (introProgress > 1f ? 1f : introProgress);
            float a = circAlpha * introA;
            if (a < 0f) { a = 0f; }
            if (a > 1f) { a = 1f; }
            v.setAlpha(a);
            v.setTranslationY(circTransY + (1f - introProgress) * introOffsetPx);
        }
    }

    public static State of(View v) {
        if (v == null) { return new State(); }
        Object tag = v.getTag(R.id.tag_watch_motion);
        if (tag instanceof State) {
            return (State) tag;
        }
        State st = new State();
        v.setTag(R.id.tag_watch_motion, st);
        return st;
    }
}