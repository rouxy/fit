package io.github.rouxy.polar;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Service au premier plan : garde le processus et le Bluetooth actifs pendant une séance. */
@SuppressLint("MissingPermission")
public class BleService extends Service {
    static final String CHANNEL = "polar_ble";
    static final int ID = 8;
    static BleService inst;
    private PowerManager.WakeLock wake;
    private long startMs;

    private long wakeAt;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (inst == null) startMs = System.currentTimeMillis(); // la durée ne repart pas à zéro à chaque nouvel appareil
        inst = this;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Séance en cours", NotificationManager.IMPORTANCE_LOW);
            ch.enableVibration(false); ch.setSound(null, null);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        Notification n = build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE); else startForeground(ID, n);
        } catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
        try { if (wake == null) { wake = ((PowerManager) getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "polar:ble"); wake.setReferenceCounted(false); wake.acquire(3 * 60 * 60 * 1000L); wakeAt = System.currentTimeMillis(); } } catch (Exception e) { /* sans verrou */ }
        BleHub.MAIN.removeCallbacks(tick); BleHub.MAIN.postDelayed(tick, 5000);
        return START_NOT_STICKY;
    }

    private final Runnable tick = new Runnable() { @Override public void run() { try { if (wake != null && System.currentTimeMillis() - wakeAt > 60 * 60 * 1000L) { wake.acquire(3 * 60 * 60 * 1000L); wakeAt = System.currentTimeMillis(); } } catch (Exception e) { /* sans verrou */ } refresh(); BleHub.MAIN.postDelayed(this, 5000); } };

    private Notification build() {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        long s = (System.currentTimeMillis() - startMs) / 1000; int n = BleHub.connectedCount(); int hr = BleHub.lastHr;
        String text = (hr > 0 ? "FC " + hr + " bpm · " : "") + n + " appareil" + (n > 1 ? "s" : "") + " connecté" + (n > 1 ? "s" : "") + " · " + String.format("%02d:%02d", s / 60, s % 60);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setContentTitle("Séance en cours").setContentText(text).setSmallIcon(R.drawable.ic_stat_icon).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(pi).build();
    }

    static void refresh() {
        BleService s = inst; if (s == null) return;
        try { ((NotificationManager) s.getSystemService(Context.NOTIFICATION_SERVICE)).notify(ID, s.build()); } catch (Exception e) { /* ok */ }
    }

    @Override public void onTaskRemoved(Intent rootIntent) { try { BleHub.stopAll(); } catch (Exception e) { /* rien */ } stopSelf(); super.onTaskRemoved(rootIntent); }

    @Override public void onDestroy() {
        BleHub.MAIN.removeCallbacks(tick);
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception e) { /* ok */ }
        inst = null; super.onDestroy();
    }
}
