package io.github.rouxy.polar;

import android.content.Intent;
import android.view.WindowManager;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Pont Bluetooth générique pour la page : connexion, lecture, écriture, abonnements, journal d'événements. */
@CapacitorPlugin(name = "NativeBle")
public class NativeBlePlugin extends Plugin {
    static volatile NativeBlePlugin actif;

    @Override public void load() { actif = this; }

    /** Réveille la page : ses minuteries sont ralenties écran verrouillé. */
    static void signal() { NativeBlePlugin p = actif; if (p != null) try { p.notifyListeners("ev", new JSObject()); } catch (Exception e) { /* page absente */ } }


    private BleHub.Done wrap(PluginCall call) {
        return new BleHub.Done() {
            @Override public void ok(JSObject r) { call.resolve(r); }
            @Override public void fail(String m) { call.reject(m == null ? "erreur" : m); }
        };
    }
    private boolean need(PluginCall call, String... keys) {
        for (String k : keys) if (call.getString(k) == null) { call.reject("paramètre manquant : " + k); return false; }
        return true;
    }

    @PluginMethod
    public void connect(PluginCall call) {
        if (!need(call, "address")) return;
        BleHub.init(getContext());
        try { ContextCompat.startForegroundService(getContext(), new Intent(getContext(), BleService.class)); } catch (Exception e) { /* la liaison marche quand même, sans service */ }
        BleHub.dev(call.getString("address")).connect(wrap(call));
    }

    @PluginMethod
    public void disconnect(PluginCall call) {
        if (!need(call, "address")) return;
        String a = call.getString("address");
        BleHub.MAIN.post(() -> {
            BleHub.Dev d; synchronized (BleHub.DEVS) { d = BleHub.DEVS.get(a); }
            if (d != null) d.close(true);
            if (BleHub.connectedCount() == 0) getContext().stopService(new Intent(getContext(), BleService.class));
            call.resolve();
        });
    }

    @PluginMethod
    public void discover(PluginCall call) {
        if (!need(call, "address")) return;
        BleHub.MAIN.post(() -> call.resolve(BleHub.dev(call.getString("address")).discover()));
    }

    @PluginMethod
    public void read(PluginCall call) {
        if (!need(call, "address", "service", "char")) return;
        BleHub.dev(call.getString("address")).read(call.getString("service"), call.getString("char"), wrap(call));
    }

    @PluginMethod
    public void write(PluginCall call) {
        if (!need(call, "address", "service", "char")) return;
        boolean resp = call.getBoolean("response", true);
        BleHub.dev(call.getString("address")).write(call.getString("service"), call.getString("char"), BleHub.unhex(call.getString("value", "")), resp, wrap(call));
    }

    @PluginMethod
    public void subscribe(PluginCall call) {
        if (!need(call, "address", "service", "char")) return;
        BleHub.dev(call.getString("address")).subscribe(call.getString("service"), call.getString("char"), call.getBoolean("on", true), wrap(call));
    }

    @PluginMethod
    public void drain(PluginCall call) {
        call.resolve(BleHub.drain(BleHub.numero(call, "from")));
    }

    @PluginMethod
    public void keepScreenOn(PluginCall call) {
        boolean on = call.getBoolean("on", true);
        getActivity().runOnUiThread(() -> {
            if (on) getActivity().getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else getActivity().getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
        call.resolve();
    }
}
