package io.github.rouxy.polar;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Concentrateur Bluetooth : garde les liaisons GATT (capteur Polar, montre, vélo) et met toutes les notifications
 * en mémoire avec leur heure. La page lit ce journal (drain) : elle peut être gelée écran éteint sans rien perdre.
 * Toutes les opérations passent par le thread principal, une à la fois par appareil.
 */
@SuppressLint("MissingPermission")
public class BleHub {
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    static final int MAX_EVENTS = 150000;
    static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Résultat d'une opération : appelé une seule fois. */
    interface Done { void ok(JSObject r); void fail(String msg); }

    static class Ev { long seq, t; String type, address, service, ch, value; }

    static final Object LOCK = new Object();
    static final ArrayList<Ev> EVENTS = new ArrayList<>();
    static long nextSeq = 1, firstSeq = 1;
    static final Map<String, Dev> DEVS = new HashMap<>();
    static Context app;
    static volatile int lastHr = -1;

    static void init(Context c) { app = c.getApplicationContext(); }

    private static long signalAt;

    static void emit(String type, String address, String service, String ch, byte[] v) {
        Ev e = new Ev(); e.t = System.currentTimeMillis(); e.type = type; e.address = address; e.service = service; e.ch = ch; e.value = v == null ? "" : hex(v);
        synchronized (LOCK) {
            e.seq = nextSeq++; EVENTS.add(e);
            if (EVENTS.size() > MAX_EVENTS) { int drop = EVENTS.size() - MAX_EVENTS; EVENTS.subList(0, drop).clear(); firstSeq = EVENTS.get(0).seq; }
        }
        if (e.t - signalAt > 900) { signalAt = e.t; NativeBlePlugin.signal(); } // page réveillée une fois par seconde au plus
    }

    /** PluginCall.getLong ne reconnaît pas les petits nombres (lus comme Integer) et rendait 0 : tout l'historique repartait vers la page à chaque appel. */
    static long numero(PluginCall call, String nom) { Object v = call.getData().opt(nom); return v instanceof Number ? ((Number) v).longValue() : 0L; }

    /** Au plus MAX_LOT événements par appel : après un long gel, la page rattrape son retard par morceaux. */
    static final int MAX_LOT = 3000;

    static JSObject drain(long from) {
        JSArray arr = new JSArray(); long next;
        synchronized (LOCK) {
            next = nextSeq;
            // la page a reçu tout ce qui précède « from » : on libère la mémoire (from hors limites = simple lecture du compteur)
            if (from > firstSeq && from <= nextSeq) { int k = 0; while (k < EVENTS.size() && EVENTS.get(k).seq < from) k++; if (k > 0) EVENTS.subList(0, k).clear(); firstSeq = from; }
            for (int i = 0; i < EVENTS.size(); i++) {
                Ev e = EVENTS.get(i); if (e.seq < from) continue;
                JSObject o = new JSObject();
                o.put("seq", e.seq); o.put("t", e.t); o.put("type", e.type); o.put("address", e.address);
                o.put("service", e.service); o.put("char", e.ch); o.put("value", e.value);
                arr.put(o);
                if (arr.length() >= MAX_LOT) { next = e.seq + 1; break; }
            }
        }
        JSObject r = new JSObject(); r.put("events", arr); r.put("next", next); return r;
    }

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(b.length * 2); for (byte x : b) s.append(String.format("%02x", x & 0xff)); return s.toString(); }
    static byte[] unhex(String h) { int n = h == null ? 0 : h.length() / 2; byte[] b = new byte[n]; for (int i = 0; i < n; i++) b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16); return b; }

    static int connectedCount() { int n = 0; synchronized (DEVS) { for (Dev d : DEVS.values()) if (d.ready) n++; } return n; }

    static Dev dev(String address) { synchronized (DEVS) { Dev d = DEVS.get(address); if (d == null) { d = new Dev(address); DEVS.put(address, d); } return d; } }

    static void stopAll() { synchronized (DEVS) { for (Dev d : DEVS.values()) d.close(true); DEVS.clear(); } }

    /** Une liaison avec un appareil. */
    static class Dev {
        final String address;
        BluetoothGatt gatt;
        boolean ready = false, wanted = false, everReady = false;
        final Set<String> subs = new HashSet<>();           // « service|caractéristique » à réabonner après une reconnexion
        final ArrayDeque<Op> queue = new ArrayDeque<>();
        Op current;
        Done connectDone;
        Runnable connectTimeout;

        Dev(String a) { address = a; }

        class Op { Runnable start; Done done; Runnable timeout; }

        void run(Runnable start, Done done) {
            Op o = new Op(); o.start = start; o.done = done;
            MAIN.post(() -> { queue.add(o); next(); });
        }
        void next() {
            if (current != null || queue.isEmpty()) return;
            if (!ready) { Op o = queue.poll(); if (o.done != null) o.done.fail("non connecté"); next(); return; }
            current = queue.poll(); final Op o = current;
            o.timeout = () -> { if (current == o) { current = null; if (o.done != null) o.done.fail("délai dépassé"); next(); } };
            MAIN.postDelayed(o.timeout, 10000);
            try { o.start.run(); } catch (Exception e) { finish(o, null, e.getMessage()); }
        }
        void finish(Op o, JSObject r, String err) {
            if (current != o) return;
            MAIN.removeCallbacks(o.timeout); current = null;
            if (o.done != null) { if (err == null) o.done.ok(r == null ? new JSObject() : r); else o.done.fail(err); }
            next();
        }
        void failAll(String why) {
            if (current != null) { MAIN.removeCallbacks(current.timeout); Op o = current; current = null; if (o.done != null) o.done.fail(why); }
            Op o; while ((o = queue.poll()) != null) if (o.done != null) o.done.fail(why);
        }

        // ---- connexion ----
        void connect(Done done) {
            MAIN.post(() -> {
                wanted = true;
                if (ready) { done.ok(new JSObject()); return; }
                if (connectDone != null) { Done prev = connectDone; connectDone = (new Done() {
                    public void ok(JSObject r) { prev.ok(r); done.ok(r); }
                    public void fail(String m) { prev.fail(m); done.fail(m); } }); return; }
                connectDone = done;
                connectTimeout = () -> { if (connectDone != null) { Done d = connectDone; connectDone = null; closeGatt(); d.fail("connexion trop longue"); } };
                MAIN.postDelayed(connectTimeout, 20000);
                open(false);
            });
        }
        void open(boolean auto) {
            closeGatt(); // jamais deux clients GATT en parallèle (reconnexion automatique + reconnexion demandée par la page)
            try {
                BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
                BluetoothAdapter ad = bm.getAdapter();
                BluetoothDevice d = ad.getRemoteDevice(address);
                gatt = d.connectGatt(app, auto, cb, BluetoothDevice.TRANSPORT_LE);
            } catch (Exception e) { settleConnect(e.getMessage()); }
        }
        void closeGatt() { try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception e) { /* déjà fermé */ } gatt = null; }
        void close(boolean user) {
            if (user) wanted = false;
            boolean was = ready; ready = false; failAll("déconnecté"); closeGatt();
            settleConnect("connexion annulée"); // sinon une nouvelle demande s'accrochait à l'ancienne et attendait son délai
            if (was) emit("disc", address, "", "", null);
        }
        void settleConnect(String err) {
            if (connectTimeout != null) { MAIN.removeCallbacks(connectTimeout); connectTimeout = null; }
            Done d = connectDone; connectDone = null; if (d == null) return;
            if (err == null) d.ok(new JSObject()); else d.fail(err);
        }

        final BluetoothGattCallback cb = new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
                MAIN.post(() -> {
                    if (gatt != null && g != gatt) { try { g.close(); } catch (Exception e) { /* ancien client */ } return; } // événement d'un ancien client
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        if (!g.requestMtu(517)) g.discoverServices();
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        boolean was = ready; ready = false; failAll("déconnecté");
                        if (was) emit("disc", address, "", "s" + status, null);
                        if (connectDone != null) { closeGatt(); settleConnect("connexion échouée (statut " + status + ")"); return; }
                        if (wanted && everReady) {
                            // liaison perdue en cours de séance : le système reconnecte tout seul quand le capteur revient
                            closeGatt(); MAIN.postDelayed(() -> { if (wanted && !ready && gatt == null) open(true); }, 1500);
                        } else if (!wanted) closeGatt();
                    }
                });
            }
            @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) { MAIN.post(g::discoverServices); }
            @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
                MAIN.post(() -> {
                    if (status != BluetoothGatt.GATT_SUCCESS) { closeGatt(); settleConnect("services introuvables (statut " + status + ")"); return; }
                    ready = true; everReady = true;
                    emit("conn", address, "", "", null);
                    // réabonnement automatique après une reconnexion, seulement si la page ne le fait pas elle-même (sinon doubles écritures)
                    if (connectDone == null) for (String k : new ArrayList<>(subs)) { String[] p = k.split("\\|"); subscribe(p[0], p[1], true, null); }
                    // un capteur qui vient de redémarrer a besoin d'un court répit avant les premières opérations
                    if (connectDone != null) MAIN.postDelayed(() -> settleConnect(null), 800); else settleConnect(null);
                    BleService.refresh();
                });
            }
            @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
                byte[] v = c.getValue(); if (v == null) return;
                String svc = c.getService().getUuid().toString(), ch = c.getUuid().toString();
                emit("notify", address, svc, ch, v);
                if (ch.startsWith("00002a37") && v.length >= 2) lastHr = ((v[0] & 1) != 0 && v.length >= 3) ? ((v[1] & 0xff) | ((v[2] & 0xff) << 8)) : (v[1] & 0xff);
            }
            @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
                byte[] v = c.getValue();
                MAIN.post(() -> { if (current == null) return; JSObject r = new JSObject(); r.put("value", v == null ? "" : hex(v)); finish(current, r, status == 0 ? null : "lecture refusée (statut " + status + ")"); });
            }
            @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
                MAIN.post(() -> { if (current != null) finish(current, null, status == 0 ? null : "écriture refusée (statut " + status + ")"); });
            }
            @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
                MAIN.post(() -> { if (current != null) finish(current, null, status == 0 ? null : "abonnement refusé (statut " + status + ")"); });
            }
        };

        BluetoothGattCharacteristic find(String svc, String ch) {
            if (gatt == null) return null;
            BluetoothGattService s = gatt.getService(UUID.fromString(svc)); if (s == null) return null;
            return s.getCharacteristic(UUID.fromString(ch));
        }

        JSObject discover() {
            JSArray services = new JSArray();
            if (gatt != null) for (BluetoothGattService s : gatt.getServices()) {
                JSArray chars = new JSArray();
                for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                    int p = c.getProperties(); JSObject pr = new JSObject();
                    pr.put("read", (p & BluetoothGattCharacteristic.PROPERTY_READ) != 0);
                    pr.put("write", (p & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0);
                    pr.put("writeWithoutResponse", (p & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0);
                    pr.put("notify", (p & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0);
                    pr.put("indicate", (p & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0);
                    JSObject o = new JSObject(); o.put("uuid", c.getUuid().toString()); o.put("properties", pr); chars.put(o);
                }
                JSObject so = new JSObject(); so.put("uuid", s.getUuid().toString()); so.put("characteristics", chars); services.put(so);
            }
            JSObject r = new JSObject(); r.put("services", services); return r;
        }

        void read(String svc, String ch, Done d) {
            run(() -> { BluetoothGattCharacteristic c = find(svc, ch); if (c == null || !gatt.readCharacteristic(c)) finish(current, null, "lecture impossible"); }, d);
        }
        void write(String svc, String ch, byte[] v, boolean response, Done d) {
            run(() -> {
                BluetoothGattCharacteristic c = find(svc, ch);
                if (c == null) { finish(current, null, "caractéristique introuvable"); return; }
                c.setWriteType(response ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                c.setValue(v);
                if (!gatt.writeCharacteristic(c)) finish(current, null, "écriture impossible");
            }, d);
        }
        void subscribe(String svc, String ch, boolean on, Done d) {
            if (on) subs.add(svc + "|" + ch); else subs.remove(svc + "|" + ch);
            run(() -> {
                BluetoothGattCharacteristic c = find(svc, ch);
                if (c == null) { finish(current, null, "caractéristique introuvable"); return; }
                gatt.setCharacteristicNotification(c, on);
                BluetoothGattDescriptor ds = c.getDescriptor(CCCD);
                if (ds == null) { finish(current, null, null); return; }
                boolean ind = (c.getProperties() & BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 && (c.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
                ds.setValue(!on ? BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE : ind ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                if (!gatt.writeDescriptor(ds)) finish(current, null, "abonnement impossible");
            }, d);
        }
    }
}
