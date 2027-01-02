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
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;

import java.util.ArrayList;

/**
 * Service de localisation au premier plan : le GPS continue écran verrouillé.
 * Chaque point est gardé en mémoire avec son heure ; la page les relit (drain) dans l'ordre, comme pour le Bluetooth.
 */
@SuppressLint("MissingPermission")
public class GpsService extends Service {
    static final String CHANNEL = "polar_gps";
    static final int ID = 9, MAX = 40000;
    static final Object LOCK = new Object();
    static final ArrayList<JSObject> FIX = new ArrayList<>();
    static long nextSeq = 1, firstSeq = 1;
    static volatile boolean running;
    static volatile long lastFixMs;
    /** Pourquoi le service s'est arrêté sans que la page le demande (« notification », « demarrage ») ; vide sinon. */
    static volatile String stopped = "";
    static final String STOP = "io.github.rouxy.polar.GPS_STOP";
    static GpsService inst;
    /** Consigne envoyée par la page, affichée dans la notification. */
    static volatile String info = "";
    static volatile boolean off;
    private static java.util.concurrent.ExecutorService alti;
    private long wakeAt;

    private LocationManager lm;
    private PowerManager.WakeLock wake;
    private long startMs;

    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location l) { off = false; mer(l); }
        @Override public void onProviderEnabled(String p) { off = false; refresh(); }
        @Override public void onProviderDisabled(String p) { off = true; refresh(); NativeGpsPlugin.signal(); }
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    /** Altitude au niveau de la mer (Android 14 et plus) ; le calcul lit un fichier, donc hors du fil principal, dans l'ordre des positions. */
    private void mer(final Location l) {
        if (Build.VERSION.SDK_INT < 34) { add(l); return; }
        if (alti == null) alti = java.util.concurrent.Executors.newSingleThreadExecutor();
        final Context c = getApplicationContext();
        alti.execute(() -> { try { if (l.hasAltitude() && !l.hasMslAltitude()) new android.location.altitude.AltitudeConverter().addMslAltitudeToLocation(c, l); } catch (Exception e) { /* altitude GPS gardée */ } BleHub.MAIN.post(() -> add(l)); });
    }

    static long first() { synchronized (LOCK) { return FIX.isEmpty() ? nextSeq : FIX.get(0).optLong("seq", nextSeq); } }

    static void add(Location l) {
        try {
            JSObject o = new JSObject();
            o.put("t", l.getTime() > 0 ? l.getTime() : System.currentTimeMillis());
            o.put("lat", l.getLatitude()); o.put("lon", l.getLongitude());
            o.put("alt", Build.VERSION.SDK_INT >= 34 && l.hasMslAltitude() ? (Object) l.getMslAltitudeMeters() : l.hasAltitude() ? (Object) l.getAltitude() : JSObject.NULL);
            o.put("acc", l.hasAccuracy() ? (double) l.getAccuracy() : JSObject.NULL);
            o.put("spd", l.hasSpeed() ? (double) l.getSpeed() : JSObject.NULL);
            o.put("brg", l.hasBearing() ? (double) l.getBearing() : JSObject.NULL);
            synchronized (LOCK) {
                o.put("seq", nextSeq); nextSeq++; FIX.add(o);
                if (FIX.size() > MAX) { int drop = FIX.size() - MAX; FIX.subList(0, drop).clear(); firstSeq = FIX.get(0).optLong("seq", firstSeq); }
            }
            lastFixMs = System.currentTimeMillis(); NativeGpsPlugin.signal();
        } catch (Exception e) { /* point ignoré */ }
    }

    /** Points de numéro >= from, et prochain numéro à demander. */
    static JSObject drain(long from) {
        JSArray a = new JSArray(); long next;
        synchronized (LOCK) {
            next = nextSeq;
            // la page a reçu tout ce qui précède « from » : on libère la mémoire (from hors limites = simple lecture du compteur)
            if (from > firstSeq && from <= nextSeq) { int k = 0; while (k < FIX.size() && FIX.get(k).optLong("seq", 0) < from) k++; if (k > 0) FIX.subList(0, k).clear(); firstSeq = from; }
            for (JSObject o : FIX) if (o.optLong("seq", 0) >= from) a.put(o);
        }
        JSObject r = new JSObject(); r.put("fixes", a); r.put("next", next); r.put("running", running); r.put("stopped", stopped); r.put("off", off);
        return r;
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && STOP.equals(i.getAction())) { stopped = "notification"; stopSelf(); return START_NOT_STICKY; }
        if (inst == null) startMs = System.currentTimeMillis();
        inst = this;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "GPS en cours", NotificationManager.IMPORTANCE_LOW);
            ch.enableVibration(false); ch.setSound(null, null);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
        Notification n = build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION); else startForeground(ID, n);
        } catch (Exception e) { stopped = "demarrage"; stopSelf(); return START_NOT_STICKY; }
        try { if (wake == null) { wake = ((PowerManager) getSystemService(Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "polar:gps"); wake.setReferenceCounted(false); wake.acquire(3 * 60 * 60 * 1000L); wakeAt = System.currentTimeMillis(); } } catch (Exception e) { /* sans verrou */ }
        try {
            lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper());
            running = true;
        } catch (Exception e) { running = false; stopped = "demarrage"; stopSelf(); return START_NOT_STICKY; }
        BleHub.MAIN.removeCallbacks(tick); BleHub.MAIN.postDelayed(tick, 5000);
        return START_NOT_STICKY;
    }

    private final Runnable tick = new Runnable() { @Override public void run() { garder(); refresh(); BleHub.MAIN.postDelayed(this, 5000); } };

    /** Verrou processeur renouvelé toutes les heures : pas de limite de durée pour une longue sortie, et libéré seul si le service est oublié. */
    private void garder() { try { if (wake != null && System.currentTimeMillis() - wakeAt > 60 * 60 * 1000L) { wake.acquire(3 * 60 * 60 * 1000L); wakeAt = System.currentTimeMillis(); } } catch (Exception e) { /* sans verrou */ } }

    private Notification build() {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 2, new Intent(this, GpsService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        long s = (System.currentTimeMillis() - startMs) / 1000;
        long age = lastFixMs > 0 ? (System.currentTimeMillis() - lastFixMs) / 1000 : -1;
        String text = off ? "GPS coupé dans les réglages du téléphone" : info != null && !info.isEmpty() && age >= 0 && age <= 15 ? info : (age < 0 ? "Recherche des satellites" : age > 15 ? "Signal perdu depuis " + age + " s" : "GPS actif") + " · " + String.format("%02d:%02d", s / 60, s % 60);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        return b.setContentTitle("GPS en cours").setContentText(text).setSmallIcon(R.drawable.ic_stat_icon).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(pi)
            .addAction(new Notification.Action.Builder(null, "Arrêter le GPS", stop).build()).build();
    }

    static void refresh() {
        GpsService s = inst; if (s == null) return;
        try { ((NotificationManager) s.getSystemService(Context.NOTIFICATION_SERVICE)).notify(ID, s.build()); } catch (Exception e) { /* ok */ }
    }

    /** Appli balayée : la page n'existe plus pour enregistrer, le GPS ne doit pas continuer seul. */
    @Override public void onTaskRemoved(Intent rootIntent) { stopSelf(); super.onTaskRemoved(rootIntent); }

    @Override public void onDestroy() {
        BleHub.MAIN.removeCallbacks(tick);
        try { if (lm != null) lm.removeUpdates(listener); } catch (Exception e) { /* ok */ }
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception e) { /* ok */ }
        running = false; inst = null; info = ""; super.onDestroy();
    }
}
