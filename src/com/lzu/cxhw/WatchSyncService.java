package com.lzu.cxhw;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;

/**
 * 手机端手表同步服务：
 * - 经典蓝牙 RFCOMM SPP 监听（Watch 主动拉取 / 标记已完成）
 * - 局域网 UDP 发现 (23578) + HTTP (23579) 兜底
 * - 可在设置里开启「后台常驻」静默前台服务
 */
public class WatchSyncService extends Service {

    private static final String CH_ID = "watch_bridge";
    private static final int NOTIF_ID = 4901;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private volatile boolean running = false;
    private volatile BluetoothServerSocket btServerSecure;
    private volatile BluetoothServerSocket btServerInsecure;
    private volatile ServerSocket httpServer;
    private volatile DatagramSocket udpServer;

    public static void ensureRunning(Context ctx) {
        if (ctx == null) {
            return;
        }
        Prefs p = Prefs.get(ctx);
        if (!p.watchSyncEnabled) {
            return;
        }
        try {
            Intent it = new Intent(ctx, WatchSyncService.class);
            if (p.watchKeepAlive && Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(it);
            } else {
                ctx.startService(it);
            }
        } catch (Throwable t) {
            Logx.w("watch svc start skipped: " + t.getMessage());
        }
    }

    public static void stop(Context ctx) {
        if (ctx == null) {
            return;
        }
        try {
            ctx.stopService(new Intent(ctx, WatchSyncService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Prefs p = Prefs.get(this);
        if (!p.watchSyncEnabled) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (p.watchKeepAlive) {
            promoteForeground();
        }
        if (!running) {
            running = true;
            startBtLoop(false);
            startBtLoop(true);
            startHttpLoop();
            startUdpLoop();
            Logx.i("watch sync service started");
        }
        return p.watchKeepAlive ? START_STICKY : START_NOT_STICKY;
    }

    private void promoteForeground() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH_ID, "手表同步服务", NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                ch.setDescription("保持手机与三星 Watch 7 的后台蓝牙同步通道");
                nm.createNotificationChannel(ch);
            }
            PendingIntent pi = PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new Notification.Builder(this, CH_ID)
                    .setContentTitle("作业帮 · 手表同步已就绪")
                    .setContentText("等待三星 Watch 7 自动拉取作业")
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable t) {
            Logx.w("watch fg promote err: " + t);
        }
    }

    private void startBtLoop(final boolean insecure) {
        final String modeName = insecure ? "insecure" : "secure";
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    if (!WatchBridge.hasBtPermission(WatchSyncService.this)) {
                        try { Thread.sleep(2000L); } catch (InterruptedException e) { break; }
                        continue;
                    }
                    BluetoothAdapter adapter = WatchBridge.getAdapter(WatchSyncService.this);
                    if (adapter == null || !adapter.isEnabled()) {
                        try { Thread.sleep(3000L); } catch (InterruptedException e) { break; }
                        continue;
                    }
                    BluetoothServerSocket srv = null;
                    try {
                        if (insecure) {
                            srv = adapter.listenUsingInsecureRfcommWithServiceRecord(
                                    WatchBridge.SERVICE_NAME + "I", WatchBridge.INSECURE_UUID);
                            btServerInsecure = srv;
                        } else {
                            srv = adapter.listenUsingRfcommWithServiceRecord(
                                    WatchBridge.SERVICE_NAME, WatchBridge.SYNC_UUID);
                            btServerSecure = srv;
                        }
                        Logx.i("watch bt listening (" + modeName + ")");
                        while (running && srv != null) {
                            BluetoothSocket sock = srv.accept();
                            handleBtSocket(sock);
                        }
                    } catch (SecurityException se) {
                        Logx.w("watch bt accept denied (" + modeName + "): " + se.getMessage());
                        try { Thread.sleep(5000L); } catch (InterruptedException e) { break; }
                    } catch (Throwable e) {
                        if (running) {
                            Logx.w("watch bt loop err (" + modeName + "): " + e.getMessage());
                            try { Thread.sleep(3000L); } catch (InterruptedException ie) { break; }
                        }
                    } finally {
                        if (srv != null) {
                            try { srv.close(); } catch (Exception ignored) {}
                        }
                        if (insecure) {
                            if (btServerInsecure == srv) { btServerInsecure = null; }
                        } else {
                            if (btServerSecure == srv) { btServerSecure = null; }
                        }
                    }
                }
            }
        }, insecure ? "watch-bt-srv-ins" : "watch-bt-srv-sec");
        t.setDaemon(true);
        t.start();
    }

    private void handleBtSocket(final BluetoothSocket sock) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    BluetoothDevice remote = sock.getRemoteDevice();
                    byte[] in = WatchBridge.readFrame(sock.getInputStream());
                    String resp = WatchBridge.handleWatchCommand(WatchSyncService.this, new String(in, UTF8));
                    WatchBridge.writeFrame(sock.getOutputStream(), resp.getBytes(UTF8));
                    Prefs p = Prefs.get(WatchSyncService.this);
                    if (remote != null) {
                        p.watchMac = remote.getAddress();
                    }
                    p.lastWatchSyncAt = System.currentTimeMillis();
                    p.save();
                    Logx.i("watch bt pull served, len=" + resp.length());
                } catch (Exception e) {
                    Logx.w("watch bt client err: " + e.getMessage());
                } finally {
                    try { sock.close(); } catch (Exception ignored) {}
                }
            }
        }, "watch-bt-cli");
        t.setDaemon(true);
        t.start();
    }

    private void startHttpLoop() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    httpServer = new ServerSocket(WatchBridge.HTTP_PORT);
                    while (running && httpServer != null) {
                        final Socket cli = httpServer.accept();
                        handleHttpClient(cli);
                    }
                } catch (Throwable e) {
                    if (running) {
                        Logx.w("watch http srv stopped: " + e.getMessage());
                    }
                } finally {
                    closeHttpServer();
                }
            }
        }, "watch-http-srv");
        t.setDaemon(true);
        t.start();
    }

    private void handleHttpClient(final Socket cli) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    cli.setSoTimeout(5000);
                    BufferedReader br = new BufferedReader(new InputStreamReader(cli.getInputStream(), UTF8));
                    String line = br.readLine();
                    if (line == null || line.length() == 0) {
                        return;
                    }
                    String[] parts = line.split(" ");
                    String path = parts.length >= 2 ? parts[1] : "/";
                    String body;
                    if (path.startsWith("/done")) {
                        String key = Uri.parse("http://x" + path).getQueryParameter("key");
                        if (key != null && key.length() > 0) {
                            Prefs p = Prefs.get(WatchSyncService.this);
                            CalendarSyncer.markDone(WatchSyncService.this, p, key);
                            CxhwWidget.updateAll(WatchSyncService.this);
                        }
                        body = WatchBridge.buildSnapshotJson(WatchSyncService.this);
                    } else if (path.startsWith("/sync.json") || "/".equals(path)) {
                        body = WatchBridge.buildSnapshotJson(WatchSyncService.this);
                        Prefs p = Prefs.get(WatchSyncService.this);
                        p.lastWatchSyncAt = System.currentTimeMillis();
                        p.save();
                    } else {
                        body = "{\"ok\":false}";
                    }
                    byte[] bytes = body.getBytes(UTF8);
                    OutputStream os = cli.getOutputStream();
                    String hdr = "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: application/json; charset=utf-8\r\n"
                            + "Content-Length: " + bytes.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    os.write(hdr.getBytes(UTF8));
                    os.write(bytes);
                    os.flush();
                } catch (Exception ignored) {
                } finally {
                    try { cli.close(); } catch (Exception ignored) {}
                }
            }
        }, "watch-http-cli");
        t.setDaemon(true);
        t.start();
    }

    private void startUdpLoop() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    udpServer = new DatagramSocket(WatchBridge.UDP_PORT);
                    udpServer.setBroadcast(true);
                    byte[] buf = new byte[256];
                    while (running && udpServer != null) {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        udpServer.receive(pkt);
                        String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), UTF8).trim();
                        if (WatchBridge.DISCOVER_REQ.equals(msg)) {
                            byte[] reply = WatchBridge.DISCOVER_RESP.getBytes(UTF8);
                            DatagramPacket out = new DatagramPacket(reply, reply.length, pkt.getAddress(), pkt.getPort());
                            udpServer.send(out);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    closeUdpServer();
                }
            }
        }, "watch-udp-srv");
        t.setDaemon(true);
        t.start();
    }

    private void closeBtServer() {
        BluetoothServerSocket s1 = btServerSecure;
        btServerSecure = null;
        if (s1 != null) { try { s1.close(); } catch (Exception ignored) {} }
        BluetoothServerSocket s2 = btServerInsecure;
        btServerInsecure = null;
        if (s2 != null) { try { s2.close(); } catch (Exception ignored) {} }
    }

    private void closeHttpServer() {
        ServerSocket s = httpServer;
        httpServer = null;
        if (s != null) { try { s.close(); } catch (Exception ignored) {} }
    }

    private void closeUdpServer() {
        DatagramSocket s = udpServer;
        udpServer = null;
        if (s != null) { try { s.close(); } catch (Exception ignored) {} }
    }

    @Override
    public void onDestroy() {
        running = false;
        closeBtServer();
        closeHttpServer();
        closeUdpServer();
        super.onDestroy();
    }
}