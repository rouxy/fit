package io.github.rouxy.polar;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Service au premier plan : garde la liaison Bluetooth avec le capteur de FC et enregistre les mesures,
 * même quand la page (WebView) est gelée écran éteint. La page ne fait que lire l'état.
 */
@SuppressLint("MissingPermission")
public class HrService extends Service {
    static final String EXTRA_ADDRESS = "address";
    static final String CHANNEL = "polar_hr";
    static final int NOTIF_ID = 7;
    static final UUID HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    static final UUID HR_CHAR = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    // État partagé avec le plugin (lu par la page)
    static final Object LOCK = new Object();
    static final List<long[]> SAMPLES = new ArrayList<>(); // {millisecondes depuis le début, FC}
    static volatile boolean running = false, connected = false;
    static volatile long startMs = 0, lastMs = 0, maxGapMs = 0;
    static volatile int hr = -1, drops = 0;
    static volatile String lastError = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private BluetoothGatt gatt;
    private String address;
    private PowerManager.WakeLock wake;
    private FileOutputStream out;
    private long lastNotifMs = 0;
    private boolean stopping = false;

    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (stopping) return;
            long now = System.currentTimeMillis();
            // Connecté mais plus aucune mesure depuis 15 s : on relance la liaison
            if (connected && lastMs > 0 && now - lastMs > 15000) { lastError = "silence, reconnexion"; reconnect(); }
            handler.postDelayed(this, 5000);
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getStringExtra(EXTRA_ADDRESS) == null) { stopSelf(); return START_NOT_STICKY; }
        address = intent.getStringExtra(EXTRA_ADDRESS);
        createChannel();
        Notification n = buildNotification("Connexion au capteur…");
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIF_ID, n);
        synchronized (LOCK) { SAMPLES.clear(); }
        running = true; connected = false; stopping = false;
        startMs = System.currentTimeMillis(); lastMs = 0; maxGapMs = 0; hr = -1; drops = 0; lastError = "";
        try { PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE); wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "polar:hr"); wake.acquire(4 * 60 * 60 * 1000L); } catch (Exception e) { lastError = "wakelock : " + e.getMessage(); }
        try { out = new FileOutputStream(new File(getFilesDir(), "hr-session.csv"), false); out.write("t_ms,bpm\n".getBytes()); } catch (Exception e) { out = null; }
        connectGatt();
        handler.removeCallbacks(watchdog); handler.postDelayed(watchdog, 5000);
        return START_NOT_STICKY;
    }

    private void connectGatt() {
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm.getAdapter();
            BluetoothDevice dev = ad.getRemoteDevice(address);
            // autoConnect = true : le système reconnecte tout seul quand le capteur revient à portée
            gatt = dev.connectGatt(this, true, callback, BluetoothDevice.TRANSPORT_LE);
        } catch (Exception e) { lastError = "connexion : " + e.getMessage(); }
    }

    private void reconnect() {
        connected = false;
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception e) { /* déjà fermé */ }
        gatt = null;
        handler.postDelayed(() -> { if (!stopping) connectGatt(); }, 1500);
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected = true; lastError = "";
                g.discoverServices();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (connected) drops++;
                connected = false;
                if (stopping) return;
                lastError = "liaison perdue (statut " + status + ")";
                if (status != 0) handler.post(HrService.this::reconnect); // erreur : on repart de zéro ; sinon autoConnect reprend seul
            }
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            try {
                BluetoothGattCharacteristic c = g.getService(HR_SERVICE).getCharacteristic(HR_CHAR);
                g.setCharacteristicNotification(c, true);
                BluetoothGattDescriptor d = c.getDescriptor(CCCD);
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            } catch (Exception e) { lastError = "service FC introuvable : " + e.getMessage(); }
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue(); if (v == null || v.length < 2) return;
            int bpm = (v[0] & 1) != 0 && v.length >= 3 ? ((v[1] & 0xff) | ((v[2] & 0xff) << 8)) : (v[1] & 0xff);
            long now = System.currentTimeMillis();
            if (lastMs > 0) maxGapMs = Math.max(maxGapMs, now - lastMs);
            lastMs = now; hr = bpm;
            synchronized (LOCK) { SAMPLES.add(new long[]{now - startMs, bpm}); }
            try { if (out != null) out.write(((now - startMs) + "," + bpm + "\n").getBytes()); } catch (Exception e) { /* disque plein */ }
            if (now - lastNotifMs > 5000) {
                lastNotifMs = now;
                try { if (out != null) out.flush(); } catch (Exception e) { /* ok */ }
                long s = (now - startMs) / 1000;
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                nm.notify(NOTIF_ID, buildNotification("FC " + bpm + " bpm · " + String.format("%02d:%02d", s / 60, s % 60)));
            }
        }
    };

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Séance en cours", NotificationManager.IMPORTANCE_LOW);
        ch.enableVibration(false); ch.setSound(null, null);
        ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setContentTitle("Séance en cours").setContentText(text).setSmallIcon(R.drawable.ic_stat_icon).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(pi).build();
    }

    @Override public void onDestroy() {
        stopping = true; running = false; connected = false;
        handler.removeCallbacksAndMessages(null);
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception e) { /* ok */ }
        try { if (out != null) { out.flush(); out.close(); } } catch (Exception e) { /* ok */ }
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception e) { /* ok */ }
        super.onDestroy();
    }
}
