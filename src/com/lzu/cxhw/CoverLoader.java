package com.lzu.cxhw;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 课程封面图加载：内存缓存 + 磁盘缓存 + 2 线程下载。
 * 纯系统 API，不引第三方库；失败就静默，UI 用首字/颜色兜底。
 */
public final class CoverLoader {

    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b == null ? 0 : b.getByteCount();
        }
    };
    private static final java.util.concurrent.ExecutorService POOL =
            java.util.concurrent.Executors.newFixedThreadPool(2);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private CoverLoader() {
    }

    /** 把 url 的图加载进 iv（会先查内存/磁盘，都没有才下载）。 */
    public static void into(final ImageView iv, final String url, final String cookie) {
        if (iv == null) {
            return;
        }
        if (url == null || url.length() < 8) {
            iv.setTag(null);
            iv.setImageDrawable(null);
            return;
        }
        // 学习通有些封面是 http://，本 App 禁明文，统一升成 https 再拉
        String u = url.startsWith("http://") ? "https://" + url.substring(7) : url;
        iv.setTag(u);
        Bitmap mem = MEM.get(u);
        if (mem != null) {
            iv.setImageBitmap(mem);
            return;
        }
        iv.setImageDrawable(null);
        final Context ctx = iv.getContext().getApplicationContext();
        final File f = fileFor(ctx, u);
        final String fixUrl = u;
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap b = decode(f);
                if (b == null) {
                    b = download(fixUrl, cookie, f);
                }
                if (b == null) {
                    return;
                }
                final Bitmap loaded = b;
                MEM.put(fixUrl, loaded);
                UI.post(new Runnable() {
                    @Override
                    public void run() {
                        if (fixUrl.equals(iv.getTag())) {
                            iv.setImageBitmap(loaded);
                        }
                    }
                });
            }
        });
    }

    private static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "cover");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    private static File fileFor(Context ctx, String url) {
        return new File(dir(ctx), Integer.toHexString(url.hashCode()) + ".img");
    }

    private static Bitmap decode(File f) {
        try {
            if (f == null || !f.exists() || f.length() < 32) {
                return null;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int scale = 1;
            while (o.outWidth / scale > 360) {
                scale *= 2;
            }
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = scale;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap download(String url, String cookie, File out) {
        HttpURLConnection c = null;
        InputStream in = null;
        FileOutputStream fo = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", Http.UA_PC);
            if (cookie != null && cookie.length() > 0) {
                c.setRequestProperty("Cookie", Http.cleanCookie(cookie));
            }
            c.setRequestProperty("Referer", "https://mooc2-ans.chaoxing.com/");
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code != 200) {
                Logx.w("cover http " + code + " " + url);
                return null;
            }
            in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > 4 * 1024 * 1024) {
                    break;
                }
                bo.write(buf, 0, n);
            }
            byte[] data = bo.toByteArray();
            if (data.length < 64) {
                return null;
            }
            try {
                File parent = out.getParentFile();
                if (parent != null) {
                    parent.mkdirs();
                }
                fo = new FileOutputStream(out);
                fo.write(data);
            } catch (Exception ignored) {
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Exception e) {
            Logx.w("cover fail " + url + " : " + e);
            return null;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (fo != null) {
                    fo.close();
                }
            } catch (Exception ignored) {
            }
            if (c != null) {
                c.disconnect();
            }
        }
    }
}
