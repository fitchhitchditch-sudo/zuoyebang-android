package com.lzu.cxhw;

import android.app.Application;

public class App extends Application {
    /** 与 AndroidManifest 里的 versionName 一致，诊断日志一开头就能看出跑的是哪一版。 */
    public static final String VERSION = "2.19.0";
    private static App sInstance;

    public static App get() {
        return sInstance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        Logx.init(getFilesDir());
        Logx.i("app start v" + VERSION);
    }
}

