package com.lzu.cxhw;

/** 简单进度回调（避免依赖任何第三方库）。 */
public final class Flow {
    public interface Progress {
        void step(String message, int percent);
    }

    private Flow() {
    }
}
