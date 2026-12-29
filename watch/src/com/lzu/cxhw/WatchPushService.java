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
        if (!running) {
            running = true;
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        while (running && !Thread.currentThread().isInterrupted()) {
                            BluetoothAdapter a = PhoneSyncClient.getAdapter(WatchPushService.this);
                            if (!PhoneSyncClient.hasBtPermission(WatchPushService.this) || a == null || !a.isEnabled()) {
                                stopSelf();
                                break;
                            }
                            try {
                                synchronized (SDP_LOCK) {
                                    if (sharedServer != null) { try { sharedServer.close(); } catch (Exception ignored) {} sharedServer = null; }
                                    server = a.listenUsingInsecureRfcommWithServiceRecord("ZuoYeBangWatch", PhoneSyncClient.PUSH_UUID);
                                    sharedServer = server;
                                }
                                while (running && server != null) {
                                    BluetoothSocket sock = server.accept();
                                    activeClient = sock;
                                    ScheduledFuture<?> guard = null;
                                    boolean gotPush = false;
                                    try {
                                        guard = PhoneSyncClient.scheduleSocketClose(sock, 5000L);
                                        BluetoothDevice rem = sock.getRemoteDevice();
                                        byte[] in = PhoneSyncClient.readFrame(sock.getInputStream());
                                        if (WatchStore.applySnapshot(WatchPushService.this, new String(in, UTF8), true)) {
                                            gotPush = true;
                                            if (rem != null) {
                                                WatchStore.setPhoneMac(WatchPushService.this, rem.getAddress());
                                            }
                                            sock.getOutputStream().write(1);
                                            sock.getOutputStream().flush();
                                        }
                                    } catch (Exception ignored) {
                                    } finally {
                                        if (guard != null) { guard.cancel(false); }
                                        activeClient = null;
                                        try { sock.close(); } catch (Exception ignored) {}
                                    }
                                    if (gotPush) {
                                        PhoneSyncClient.flushPendingDoneAsync(WatchPushService.this);
                                    }
                                }
                            } catch (SecurityException se) {
                                stopSelf();
                                break;
                            } catch (Throwable e) {
                                if (!running) { break; }
                                try { Thread.sleep(3000L); } catch (InterruptedException ie) { break; }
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
        BluetoothSocket c = activeClient;
        activeClient = null;
        if (c != null) { try { c.close(); } catch (Exception ignored) {} }
        Thread w = worker;
        worker = null;
        if (w != null) { w.interrupt(); }
        super.onDestroy();
    }
}