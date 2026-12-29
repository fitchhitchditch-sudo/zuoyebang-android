package com.lzu.cxhw;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 手机 ↔ 手表（国行三星 Watch 7 / Wear OS 7.0 无 GMS 环境）直连同步协议：
 * - 主通道：经典蓝牙 RFCOMM SPP（走现有系统配对，不依赖 Wi-Fi 与 GMS）
 * - 备通道：同局域网 UDP 发现 (23578) + HTTP (23579)
 * - 帧格式：4 字节大端长度 + UTF-8 JSON（单帧上限 2MB）
 */
public final class WatchBridge {

    public static final UUID SYNC_UUID = UUID.fromString("8d4b7c12-6f3a-4e91-b2c8-9a1d5e7f3042");
    public static final UUID PUSH_UUID = UUID.fromString("8d4b7c12-6f3a-4e91-b2c8-9a1d5e7f3043");
    public static final UUID INSECURE_UUID = UUID.fromString("8d4b7c12-6f3a-4e91-b2c8-9a1d5e7f3044");
    public static final String SERVICE_NAME = "ZuoYeBangSync";
    public static final int UDP_PORT = 23578;
    public static final int HTTP_PORT = 23579;
    public static final String DISCOVER_REQ = "ZYB_DISCOVER";
    public static final String DISCOVER_RESP = "ZYB_HERE:" + HTTP_PORT;

    private static final int MAX_FRAME = 2 * 1024 * 1024;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final java.util.concurrent.ScheduledExecutorService WATCHDOG = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private static volatile long lastPushQueuedMs = 0L;

    public interface PushCallback {
        void onDone(boolean ok, String message);
    }

    private WatchBridge() {
    }

    public static boolean hasBtPermission(Context ctx) {
        if (ctx == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            return ctx.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    public static BluetoothAdapter getAdapter(Context ctx) {
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            if (bm != null && bm.getAdapter() != null) {
                return bm.getAdapter();
            }
        } catch (Throwable ignored) {
        }
        try {
            return BluetoothAdapter.getDefaultAdapter();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void writeFrame(OutputStream os, byte[] data) throws IOException {
        if (data == null) {
            data = new byte[0];
        }
        if (data.length > MAX_FRAME) {
            throw new IOException("frame too large: " + data.length);
        }
        DataOutputStream dos = new DataOutputStream(os);
        dos.writeInt(data.length);
        dos.write(data);
        dos.flush();
    }

    public static byte[] readFrame(InputStream is) throws IOException {
        DataInputStream dis = new DataInputStream(is);
        int len = dis.readInt();
        if (len < 0 || len > MAX_FRAME) {
            throw new IOException("invalid frame len: " + len);
        }
        byte[] buf = new byte[len];
        dis.readFully(buf);
        return buf;
    }

    public static String buildSnapshotJson(Context ctx) {
        Prefs p = Prefs.get(ctx);
        JSONObject root = new JSONObject();
        try {
            root.put("ok", true);
            root.put("v", 1);
            root.put("ts", System.currentTimeMillis());
            root.put("lastSyncAt", p.lastSyncAt);
            root.put("streak", Stats.streakDays(p));
            root.put("grade", Stats.grade(p));
            JSONArray rDays = new JSONArray();
            for (int d : p.remindDaysArray()) { rDays.put(d); }
            root.put("remindDays", rDays);
            JSONObject nagAll = Nag.load(p);

            List<String> plats = new ArrayList<String>();
            if (p.loggedIn()) { plats.add("学习通"); }
            if (p.yktLoggedIn()) { plats.add("雨课堂"); }
            if (p.moocLoggedIn()) { plats.add("慕课"); }
            if (p.unipusLoggedIn()) { plats.add("U校园"); }
            if (p.kt51LoggedIn()) { plats.add("51课堂"); }
            StringBuilder psb = new StringBuilder();
            for (int i = 0; i < plats.size(); i++) {
                if (i > 0) { psb.append("·"); }
                psb.append(plats.get(i));
            }
            root.put("platforms", psb.toString());

            JSONObject cache;
            try {
                cache = new JSONObject(p.itemCache == null || p.itemCache.trim().length() == 0 ? "{}" : p.itemCache);
            } catch (Exception e) {
                cache = new JSONObject();
            }

            List<Assignment> pending = CalendarSyncer.pending(p);
            long nearest = 0L;
            JSONArray items = new JSONArray();
            for (Assignment a : pending) {
                if (nearest == 0L && a.deadlineMs > 0L) {
                    nearest = a.deadlineMs;
                }
                String key = (a.key != null && a.key.length() > 0) ? a.key : CalendarSyncer.keyOf(a);
                JSONObject cached = cache.optJSONObject(key);
                JSONObject o = new JSONObject();
                o.put("k", key);
                o.put("c", Parse.oneLine(a.courseName));
                o.put("n", Parse.oneLine(a.displayName()));
                o.put("dl", a.deadlineMs);
                o.put("pw", a.plannedMs);
                o.put("st", a.status == null ? "" : Parse.oneLine(a.status));
                o.put("src", platformLabel(key, a.courseId));
                JSONObject ne = nagAll.optJSONObject(key);
                boolean isNag = ne != null && !"plan".equals(ne.optString("mode", ""));
                o.put("nag", isNag);
                if (isNag && ne.optJSONArray("ls") != null) {
                    o.put("nagLines", ne.optJSONArray("ls"));
                }
                if (cached != null) {
                    String sum = cached.optString("sum", "").trim();
                    String det = cached.optString("det", "").trim();
                    if (sum.length() > 300) { sum = sum.substring(0, 300) + "…"; }
                    if (det.length() > 900) { det = det.substring(0, 900) + "…"; }
                    o.put("sum", sum);
                    o.put("det", det);
                }
                items.put(o);
                if (items.length() >= 80) {
                    break;
                }
            }
            root.put("cheer", Stats.cheerText(p, nearest));
            root.put("items", items);
        } catch (Exception e) {
            Logx.w("watch buildSnapshot err: " + e);
        }
        return root.toString();
    }

    private static String platformLabel(String key, String courseId) {
        String k = (key == null ? "" : key) + "|" + (courseId == null ? "" : courseId);
        if (k.contains("ykt_")) { return "雨课堂"; }
        if (k.contains("mooc_")) { return "慕课"; }
        if (k.contains("unipus_")) { return "U校园"; }
        if (k.contains("51_")) { return "51课堂"; }
        if (key != null && key.startsWith("manual:")) { return "手动"; }
        return "学习通";
    }

    public static String handleWatchCommand(Context ctx, String raw) {
        try {
            JSONObject req = (raw == null || raw.trim().length() == 0) ? new JSONObject() : new JSONObject(raw);
            String cmd = req.optString("cmd", "PULL").toUpperCase(java.util.Locale.US);
            if ("DONE".equals(cmd)) {
                String key = req.optString("key", "").trim();
                if (key.length() > 0) {
                    Prefs p = Prefs.get(ctx);
                    CalendarSyncer.markDone(ctx, p, key);
                    CxhwWidget.updateAll(ctx);
                    Logx.i("watch cmd DONE key=" + key);
                }
            }
        } catch (Exception e) {
            Logx.w("watch handleCmd err: " + e);
        }
        return buildSnapshotJson(ctx);
    }

    public static void pushToWatchAsync(Context ctx) {
        pushToWatchAsync(ctx, null);
    }

    public static void pushToWatchAsync(final Context ctx, final PushCallback cb) {
        if (ctx == null) {
            return;
        }
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                Prefs p = Prefs.get(app);
                if (!p.watchSyncEnabled) {
                    notifyCb(cb, false, "手表同步已关闭");
                    return;
                }
                long nowMs = System.currentTimeMillis();
                if (cb == null && nowMs - lastPushQueuedMs < 800L) {
                    return;
                }
                lastPushQueuedMs = nowMs;
                if (!hasBtPermission(app)) {
                    notifyCb(cb, false, "未授予「附近设备 / 蓝牙」权限");
                    return;
                }
                BluetoothAdapter adapter = getAdapter(app);
                if (adapter == null || !adapter.isEnabled()) {
                    notifyCb(cb, false, "手机蓝牙未开启");
                    return;
                }
                List<BluetoothDevice> targets = new ArrayList<BluetoothDevice>();
                try {
                    Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                    if (bonded == null || bonded.isEmpty()) {
                        notifyCb(cb, false, "未找到已配对的蓝牙手表");
                        return;
                    }
                    String savedMac = p.watchMac == null ? "" : p.watchMac.trim();
                    java.util.Set<String> seenMacs = new java.util.HashSet<String>();
                    List<BluetoothDevice> tierSaved = new ArrayList<BluetoothDevice>();
                    List<BluetoothDevice> tierWatch = new ArrayList<BluetoothDevice>();
                    List<BluetoothDevice> tierOther = new ArrayList<BluetoothDevice>();
                    for (BluetoothDevice d : bonded) {
                        String addr = d.getAddress() == null ? "" : d.getAddress().toUpperCase(java.util.Locale.US);
                        if (addr.length() == 0 || !seenMacs.add(addr)) { continue; }
                        if (savedMac.length() > 0 && savedMac.equalsIgnoreCase(addr)) {
                            tierSaved.add(d);
                        } else if (looksLikeWatch(d)) {
                            tierWatch.add(d);
                        } else {
                            BluetoothClass bc = null;
                            try { bc = d.getBluetoothClass(); } catch (SecurityException ignored) {}
                            int major = bc != null ? bc.getMajorDeviceClass() : -1;
                            if (major != BluetoothClass.Device.Major.AUDIO_VIDEO) {
                                tierOther.add(d);
                            }
                        }
                    }
                    targets.addAll(tierSaved);
                    targets.addAll(tierWatch);
                    targets.addAll(tierOther);
                } catch (SecurityException se) {
                    notifyCb(cb, false, "蓝牙权限被拒绝");
                    return;
                }

                String snap = buildSnapshotJson(app);
                JSONObject env = new JSONObject();
                try {
                    env.put("cmd", "PUSH");
                    env.put("data", new JSONObject(snap));
                } catch (Exception e) {
                    notifyCb(cb, false, "打包数据失败");
                    return;
                }
                byte[] payload = env.toString().getBytes(UTF8);

                for (BluetoothDevice dev : targets) {
                    for (int mode = 0; mode < 3; mode++) {
                        BluetoothSocket sock = null;
                        java.util.concurrent.ScheduledFuture<?> guard = null;
                        try {
                            if (mode == 0) {
                                sock = dev.createInsecureRfcommSocketToServiceRecord(PUSH_UUID);
                            } else if (mode == 1) {
                                sock = dev.createRfcommSocketToServiceRecord(PUSH_UUID);
                            } else {
                                sock = dev.createRfcommSocketToServiceRecord(SYNC_UUID);
                            }
                            final BluetoothSocket fsock = sock;
                            guard = WATCHDOG.schedule(new Runnable() {
                                @Override public void run() { try { fsock.close(); } catch (Throwable ignored) {} }
                            }, 8000L, java.util.concurrent.TimeUnit.MILLISECONDS);
                            sock.connect();
                            if (guard != null) { guard.cancel(false); }
                            guard = WATCHDOG.schedule(new Runnable() {
                                @Override public void run() { try { fsock.close(); } catch (Throwable ignored) {} }
                            }, 6000L, java.util.concurrent.TimeUnit.MILLISECONDS);
                            writeFrame(sock.getOutputStream(), payload);
                            try {
                                sock.getInputStream().read();
                            } catch (Exception ignored) {
                            }
                            Prefs p2 = Prefs.get(app);
                            p2.watchMac = dev.getAddress();
                            p2.lastWatchSyncAt = System.currentTimeMillis();
                            p2.save();
                            String nm = safeName(dev);
                            Logx.i("watch push ok (m" + mode + ") -> " + nm + " (" + dev.getAddress() + ") len=" + payload.length);
                            notifyCb(cb, true, "已推送到 " + nm);
                            return;
                        } catch (SecurityException se) {
                            notifyCb(cb, false, "蓝牙权限被拒绝");
                            return;
                        } catch (Exception e) {
                            Logx.w("watch push skip " + dev.getAddress() + " m" + mode + ": " + e.getMessage());
                        } finally {
                            if (guard != null) { guard.cancel(false); }
                            if (sock != null) {
                                try { sock.close(); } catch (Exception ignored) {}
                            }
                        }
                    }
                }
                notifyCb(cb, false, "手表未打开作业帮接收，待手表下次自动拉取");
            }
        }, "watch-push");
        t.setDaemon(true);
        t.start();
    }

    private static void notifyCb(PushCallback cb, boolean ok, String msg) {
        if (cb != null) {
            cb.onDone(ok, msg);
        }
    }

    private static boolean looksLikeWatch(BluetoothDevice d) {
        try {
            BluetoothClass bc = d.getBluetoothClass();
            if (bc != null && bc.getMajorDeviceClass() == BluetoothClass.Device.Major.WEARABLE) {
                return true;
            }
            String name = d.getName();
            if (name != null) {
                String l = name.toLowerCase(java.util.Locale.US);
                return l.contains("watch") || l.contains("wear") || l.contains("galaxy") || l.contains("手表");
            }
        } catch (SecurityException ignored) {
        }
        return false;
    }

    private static String safeName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return (n != null && n.length() > 0) ? n : d.getAddress();
        } catch (SecurityException e) {
            return "Watch";
        }
    }

    public static String getLocalIpAddress() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }
}