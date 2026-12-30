package com.lzu.cxhw;

import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Intent;
import android.os.IBinder;

import java.nio.charset.Charset;
import java.util.concurrent.ScheduledFuture;

/** 手表端前景限定蓝牙推送监听（Iter 4：无空转轮询、5s 超时看门狗、完整线程与 socket 清理）。 */
public class WatchPushService extends Service {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Object SDP_LOCK = new Object();
    private static final Object CLIENT_LOCK = new Object();
    private volatile int lastStartId = 0;
    private static volatile BluetoothServerSocket sharedServer;
    private volatile boolean running = false;
    private volatile Thread worker;
    private volatile BluetoothServerSocket server;
    private volatile BluetoothSocket activeClient;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!PhoneSyncClient.hasBtPermission(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        BluetoothAdapter check = PhoneSyncClient.getAdapter(this);
        if (check == null || !check.isEnabled()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        lastStartId = startId;
        final android.content.Context app = getApplicationContext();
        if (!running) {
            running = true;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    int fails = 0;
                    try {
                        while (running && !Thread.currentThread().isInterrupted()) {
                            BluetoothAdapter a = PhoneSyncClient.getAdapter(app);
                            if (!PhoneSyncClient.hasBtPermission(app) || a == null || !a.isEnabled()) {
                                stopSelf(lastStartId);
                                break;
                            }
                            try {
                                synchronized (SDP_LOCK) {
                                    if (!running) { break; }
                                    if (sharedServer != null) { try { sharedServer.close(); } catch (Exception ignored) {} sharedServer = null; }
                                    server = a.listenUsingInsecureRfcommWithServiceRecord("ZuoYeBangWatch", PhoneSyncClient.PUSH_UUID);
                                    sharedServer = server;
                                    fails = 0;
                                }
                                while (running && !Thread.currentThread().isInterrupted() && server != null) {
                                    BluetoothSocket sock = server.accept();
                                    synchronized (CLIENT_LOCK) {
                                        if (!running) {
                                            try { sock.close(); } catch (Exception ignored) {}
                                            break;
                                        }
                                        activeClient = sock;
                                    }
                                    ScheduledFuture<?> guard = null;
                                    boolean gotPush = false;
                                    try {
                                        guard = PhoneSyncClient.scheduleSocketClose(sock, 5000L);
                                        BluetoothDevice rem = sock.getRemoteDevice();
                                        byte[] in = PhoneSyncClient.readFrame(sock.getInputStream());
                                        if (WatchStore.applySnapshot(app, new String(in, UTF8), false)) {
                                            gotPush = true;
                                            if (rem != null) {
                                                WatchStore.setPhoneMac(app, rem.getAddress());
                                            }
                                            sock.getOutputStream().write(1);
                                            sock.getOutputStream().flush();
                                        }
                                    } catch (Exception ignored) {
                                    } finally {
                                        if (guard != null) { guard.cancel(false); }
                                        synchronized (CLIENT_LOCK) { activeClient = null; }
                                        try { sock.close(); } catch (Exception ignored) {}
                                    }
                                    if (gotPush) {
                                        PhoneSyncClient.flushPendingDoneAsync(app);
                                    }
                                }
                            } catch (SecurityException se) {
                                stopSelf(lastStartId);
                                break;
                            } catch (Throwable e) {
                                if (!running) { break; }
                                if (++fails >= 5) {
                                    stopSelf(lastStartId);
                                    break;
                                }
                                try { Thread.sleep(Math.min(30000L, 3000L * fails)); } catch (InterruptedException ie) { break; }
                            } finally {
                                closeServer();
                            }
                        }
                    } finally {
                        if (worker == Thread.currentThread()) {
                            running = false;
                            worker = null;
                        }
                    }
                }
            }, "watch-push-rx");
            t.setDaemon(true);
            worker = t;
            t.start();
        }
        return START_NOT_STICKY;
    }

    private void closeServer() {
        synchronized (SDP_LOCK) {
            BluetoothServerSocket s = server;
            server = null;
            if (s != null) {
                if (sharedServer == s) { sharedServer = null; }
                try { s.close(); } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        closeServer();
        BluetoothSocket c;
        synchronized (CLIENT_LOCK) {
            c = activeClient;
            activeClient = null;
        }
        if (c != null) { try { c.close(); } catch (Exception ignored) {} }
        Thread w = worker;
        worker = null;
        if (w != null) { w.interrupt(); }
        super.onDestroy();
    }
}