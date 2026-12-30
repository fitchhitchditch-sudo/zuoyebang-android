package com.lzu.cxhw;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 手表端零 GMS 双通道同步客户端（Iter 4）：
 * - 全局串行 SYNC_EXEC 防止并发 RFCOMM 互踢
 * - WATCHDOG 6s 强制关闭挂起 BluetoothSocket，绝不永久死锁
 * - 集成离线完成队列 flushPendingDone()（先回传完成项再拉取最新快照）
 * - 保存 IP 失效时自动重跑 2 次 UDP 探测发现新 DHCP IP；httpGet 限流 2MB 防 OOM
 */
public final class PhoneSyncClient {

    public static final UUID SYNC_UUID = UUID.fromString("8d4b7c12-6f3a-4e91-b2c8-9a1d5e7f3042");
    public static final UUID PUSH_UUID = UUID.fromString("8d4b7c12-6f3a-4e91-b2c8-9a1d5e7f3043");
    public static final UUID INSECURE_UUID = UUID.fromString("8d4b7c12-6f3a-4e91-b2c8-9a1d5e7f3044");
    public static final int UDP_PORT = 23578;
    public static final int HTTP_PORT = 23579;
    private static final int MAX_FRAME = 2 * 1024 * 1024;
    private static final long BT_CONNECT_TIMEOUT_MS = 10000L;
    private static final long BT_IO_TIMEOUT_MS = 8000L;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static final Object BT_LOCK = new Object();
    private static final Object FLUSH_LOCK = new Object();
    private static volatile BluetoothSocket activeBtSocket;
    private static volatile Thread activeBtOwner;
    private static final ExecutorService SYNC_EXEC = Executors.newSingleThreadExecutor();
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor();

    public static final class SyncResult {
        public boolean ok;
        public String via = "";
        public String message = "";
        public int count = 0;
    }

    private PhoneSyncClient() {
    }

    public static boolean hasBtPermission(Context ctx) {
        if (Build.VERSION.SDK_INT >= 31) {
            return ctx.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    public static BluetoothAdapter getAdapter(Context ctx) {
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            return bm != null ? bm.getAdapter() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void abortActiveBtSocket() {
        abortActiveBtSocket(null);
    }

    public static void abortActiveBtSocket(Thread owner) {
        if (owner != null && activeBtOwner != owner) { return; }
        BluetoothSocket s = activeBtSocket;
        activeBtSocket = null;
        activeBtOwner = null;
        if (s != null) { try { s.close(); } catch (Throwable ignored) {} }
    }

    public static ScheduledFuture<?> scheduleSocketClose(final BluetoothSocket sock, long timeoutMs) {
        return WATCHDOG.schedule(new Runnable() {
            @Override
            public void run() {
                try { sock.close(); } catch (Throwable ignored) {}
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);
    }

    public static void writeFrame(OutputStream os, byte[] data) throws IOException {
        DataOutputStream dos = new DataOutputStream(os);
        dos.writeInt(data.length);
        dos.write(data);
        dos.flush();
    }

    public static byte[] readFrame(InputStream is) throws IOException {
        DataInputStream dis = new DataInputStream(is);
        int len = dis.readInt();
        if (len < 0 || len > MAX_FRAME) {
            throw new IOException("bad len " + len);
        }
        byte[] buf = new byte[len];
        dis.readFully(buf);
        return buf;
    }

    public static int flushPendingDone(Context ctx) {
        synchronized (FLUSH_LOCK) {
            List<String> keys = WatchStore.getPendingDoneKeys(ctx);
            if (keys.isEmpty()) { return 0; }
            int flushed = 0;
            for (String key : keys) {
                if (Thread.currentThread().isInterrupted()) { break; }
                if (sendDoneOnce(ctx, key)) {
                    WatchStore.clearPendingDone(ctx, key);
                    flushed++;
                } else {
                    break;
                }
            }
            return flushed;
        }
    }

    public static void flushPendingDoneAsync(final Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (!WatchStore.hasPendingDone(app)) { return; }
        SYNC_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                flushPendingDone(app);
            }
        });
    }

    private static boolean sendDoneOnce(Context ctx, String key) {
        try {
            JSONObject req = new JSONObject();
            req.put("cmd", "DONE");
            req.put("key", key);
            String btResp = sendBtCommand(ctx, req.toString());
            if (btResp != null) {
                WatchStore.applySnapshot(ctx, btResp, true);
                return true;
            }
            String ip = WatchStore.phoneIp(ctx);
            if (ip.length() > 0) {
                String resp = httpGet("http://" + ip + ":" + HTTP_PORT + "/done?key=" + URLEncoder.encode(key, "UTF-8"));
                if (resp != null) {
                    WatchStore.applySnapshot(ctx, resp, true);
                    return true;
                }
            }
            String found = discoverPhoneIp();
            if (found.length() > 0 && !found.equals(ip)) {
                String resp = httpGet("http://" + found + ":" + HTTP_PORT + "/done?key=" + URLEncoder.encode(key, "UTF-8"));
                if (resp != null) {
                    WatchStore.setPhoneIp(ctx, found);
                    WatchStore.applySnapshot(ctx, resp, true);
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static SyncResult syncNow(Context ctx) {
        return syncNow(ctx, false);
    }

    public static SyncResult syncNow(Context ctx, boolean syncCommit) {
        final Context app = ctx.getApplicationContext();
        SyncResult res = new SyncResult();

        // 先尝试冲刷离线已标记完成的作业
        flushPendingDone(app);

        JSONObject req = new JSONObject();
        try { req.put("cmd", "PULL"); req.put("v", 1); } catch (Exception ignored) {}

        // 1) 主通道：经典蓝牙直连手机
        boolean btPerm = hasBtPermission(app);
        BluetoothAdapter adapter = btPerm ? getAdapter(app) : null;
        boolean btEnabled = adapter != null && adapter.isEnabled();
        boolean hasBonded = false;
        if (btEnabled) {
            try {
                Set<BluetoothDevice> b = adapter.getBondedDevices();
                hasBonded = (b != null && !b.isEmpty());
            } catch (SecurityException ignored) {}
            String btResp = sendBtCommand(app, req.toString());
            if (btResp != null && WatchStore.applySnapshot(app, btResp, syncCommit)) {
                res.ok = true;
                res.via = "蓝牙";
                res.count = WatchStore.loadItems(app).size();
                res.message = "蓝牙已同步 " + res.count + " 条作业";
                return res;
            }
        }

        // 2) 备通道：同 Wi-Fi 局域网（保存 IP 失败自动重探新 IP）
        String savedIp = WatchStore.phoneIp(app);
        if (savedIp.length() > 0) {
            String httpResp = httpGet("http://" + savedIp + ":" + HTTP_PORT + "/sync.json");
            if (httpResp != null && WatchStore.applySnapshot(app, httpResp, syncCommit)) {
                res.ok = true;
                res.via = "Wi-Fi";
                res.count = WatchStore.loadItems(app).size();
                res.message = "Wi-Fi 已同步 " + res.count + " 条作业";
                return res;
            }
        }
        String discovered = discoverPhoneIp();
        if (discovered.length() > 0 && !discovered.equals(savedIp)) {
            String httpResp = httpGet("http://" + discovered + ":" + HTTP_PORT + "/sync.json");
            if (httpResp != null && WatchStore.applySnapshot(app, httpResp, syncCommit)) {
                WatchStore.setPhoneIp(app, discovered);
                res.ok = true;
                res.via = "Wi-Fi";
                res.count = WatchStore.loadItems(app).size();
                res.message = "Wi-Fi 已同步 " + res.count + " 条作业";
                return res;
            }
        }

        res.ok = false;
        if (!btPerm) {
            res.message = "未授权蓝牙权限，请在连接设置授权";
        } else if (!btEnabled) {
            res.message = "手表蓝牙未开启，请先打开蓝牙";
        } else if (!hasBonded) {
            res.message = "未配对手机，请先蓝牙连接手机";
        } else {
            res.message = "蓝牙未连上手机：请打开手机作业帮并允许「附近设备」权限";
        }
        WatchStore.setLastSyncError(app, res.message);
        return res;
    }

    public static void markDoneOnPhone(final Context ctx, final String key) {
        final Context app = ctx.getApplicationContext();
        final List<String> allKeys = WatchStore.markPendingDone(app, key);
        if (allKeys.isEmpty()) { return; }
        SYNC_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                synchronized (FLUSH_LOCK) {
                    for (String k : allKeys) {
                        if (sendDoneOnce(app, k)) {
                            WatchStore.clearPendingDone(app, k);
                        }
                    }
                }
            }
        });
    }

    private static String sendBtCommand(Context ctx, String json) {
        if (!hasBtPermission(ctx)) {
            WatchStore.setBtDiag(ctx, "无蓝牙权限");
            return null;
        }
        BluetoothAdapter adapter = getAdapter(ctx);
        if (adapter == null || !adapter.isEnabled()) {
            WatchStore.setBtDiag(ctx, "蓝牙未开启");
            return null;
        }

        int bondedCount = 0;
        List<BluetoothDevice> targets = new ArrayList<BluetoothDevice>();
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) {
                WatchStore.setBtDiag(ctx, "无已配对设备");
                return null;
            }
            bondedCount = bonded.size();
            String savedMac = WatchStore.phoneMac(ctx);
            java.util.Set<String> seen = new java.util.HashSet<String>();
            List<BluetoothDevice> tierSaved = new ArrayList<BluetoothDevice>();
            List<BluetoothDevice> tierPhone = new ArrayList<BluetoothDevice>();
            List<BluetoothDevice> tierOther = new ArrayList<BluetoothDevice>();
            List<BluetoothDevice> tierLow = new ArrayList<BluetoothDevice>();
            for (BluetoothDevice d : bonded) {
                String addr = d.getAddress() == null ? "" : d.getAddress().toUpperCase(java.util.Locale.US);
                if (addr.length() == 0 || !seen.add(addr)) { continue; }
                int devType = BluetoothDevice.DEVICE_TYPE_UNKNOWN;
                try { devType = d.getType(); } catch (SecurityException ignored) {}
                BluetoothClass bc = null;
                try { bc = d.getBluetoothClass(); } catch (SecurityException ignored) {}
                int major = bc != null ? bc.getMajorDeviceClass() : -1;

                if (savedMac.length() > 0 && savedMac.equalsIgnoreCase(addr)) {
                    tierSaved.add(d);
                } else if (major == BluetoothClass.Device.Major.PHONE && devType != BluetoothDevice.DEVICE_TYPE_LE) {
                    tierPhone.add(d);
                } else if (major != BluetoothClass.Device.Major.AUDIO_VIDEO
                        && major != BluetoothClass.Device.Major.PERIPHERAL
                        && devType != BluetoothDevice.DEVICE_TYPE_LE) {
                    tierOther.add(d);
                } else {
                    tierLow.add(d);
                }
            }
            targets.addAll(tierSaved);
            targets.addAll(tierPhone);
            targets.addAll(tierOther);
            // Skip BLE-only / headphone / peripheral devices (saves up to 60s of wasted radio TX)
        } catch (SecurityException se) {
            WatchStore.setBtDiag(ctx, "读取配对被拒");
            return null;
        }

        byte[] outBytes = json.getBytes(UTF8);
        int tried = 0;
        String lastErr = "服务未响应";
        synchronized (BT_LOCK) {
            for (BluetoothDevice dev : targets) {
                if (Thread.currentThread().isInterrupted()) { return null; }
                tried++;
                for (int mode = 0; mode < 3; mode++) {
                    if (Thread.currentThread().isInterrupted()) { return null; }
                    BluetoothSocket sock = null;
                    ScheduledFuture<?> guard = null;
                    try {
                        if (mode == 0) {
                            sock = dev.createInsecureRfcommSocketToServiceRecord(INSECURE_UUID);
                        } else if (mode == 1) {
                            sock = dev.createRfcommSocketToServiceRecord(SYNC_UUID);
                        } else {
                            sock = dev.createInsecureRfcommSocketToServiceRecord(SYNC_UUID);
                        }
                        activeBtSocket = sock;
                        activeBtOwner = Thread.currentThread();
                        guard = scheduleSocketClose(sock, BT_CONNECT_TIMEOUT_MS);
                        sock.connect();
                        if (guard != null) { guard.cancel(false); }
                        // 连接成功后重新武装 8s 读写超时，避免慢连接刚连上即被误杀
                        guard = scheduleSocketClose(sock, BT_IO_TIMEOUT_MS);
                        writeFrame(sock.getOutputStream(), outBytes);
                        byte[] inBytes = readFrame(sock.getInputStream());
                        WatchStore.setPhoneMac(ctx, dev.getAddress());
                        String nm = dev.getAddress();
                        try {
                            String rn = dev.getName();
                            if (rn != null && rn.length() > 0) { nm = rn; }
                        } catch (SecurityException ignored) {}
                        WatchStore.setBtDiag(ctx, "已连 " + nm);
                        return new String(inBytes, UTF8);
                    } catch (SecurityException se) {
                        WatchStore.setBtDiag(ctx, "蓝牙连接被拒");
                        return null;
                    } catch (Exception e) {
                        String em = e.getMessage();
                        if (em == null || em.length() == 0) {
                            em = e.getClass().getSimpleName();
                        }
                        if (em.length() > 26) { em = em.substring(0, 26); }
                        lastErr = "m" + mode + ":" + em;
                    } finally {
                        if (guard != null) { guard.cancel(false); }
                        activeBtSocket = null;
                        activeBtOwner = null;
                        if (sock != null) { try { sock.close(); } catch (Exception ignored) {} }
                    }
                }
            }
        }
        WatchStore.setBtDiag(ctx, "配对" + bondedCount + "台·试" + tried + "台·" + lastErr);
        return null;
    }

    private static String discoverPhoneIp() {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (Thread.currentThread().isInterrupted()) { return ""; }
            DatagramSocket ds = null;
            try {
                ds = new DatagramSocket();
                ds.setBroadcast(true);
                ds.setSoTimeout(800);
                byte[] req = "ZYB_DISCOVER".getBytes(UTF8);
                DatagramPacket pkt = new DatagramPacket(req, req.length,
                        InetAddress.getByName("255.255.255.255"), UDP_PORT);
                ds.send(pkt);
                byte[] buf = new byte[128];
                DatagramPacket resp = new DatagramPacket(buf, buf.length);
                ds.receive(resp);
                String msg = new String(resp.getData(), resp.getOffset(), resp.getLength(), UTF8).trim();
                if (msg.startsWith("ZYB_HERE")) {
                    return WatchStore.sanitizeIp(resp.getAddress().getHostAddress());
                }
            } catch (Exception ignored) {
            } finally {
                if (ds != null) { ds.close(); }
            }
        }
        return "";
    }

    private static boolean isLocalLanHost(String host) {
        try {
            InetAddress addr = InetAddress.getByName(host);
            return addr.isSiteLocalAddress() || addr.isLinkLocalAddress() || addr.isLoopbackAddress();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection c = null;
        InputStream is = null;
        try {
            URL u = new URL(urlStr);
            if (!isLocalLanHost(u.getHost())) { return null; }
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(4500);
            c.setRequestMethod("GET");
            c.setInstanceFollowRedirects(false);
            if (c.getResponseCode() != 200) { return null; }
            is = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = is.read(buf)) > 0) {
                if (Thread.currentThread().isInterrupted()) { return null; }
                total += n;
                if (total > MAX_FRAME) { return null; }
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), UTF8);
        } catch (Exception e) {
            return null;
        } finally {
            if (is != null) { try { is.close(); } catch (Exception ignored) {} }
            if (c != null) { c.disconnect(); }
        }
    }
}