package io.github.rouxy.polar;

import android.content.Context;
import android.content.Intent;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Pont entre la page et le service natif (HrService) : la page démarre, arrête et lit l'état. */
@CapacitorPlugin(name = "NativeHr")
public class NativeHrPlugin extends Plugin {

    @PluginMethod
    public void start(PluginCall call) {
        String address = call.getString("address");
        if (address == null) { call.reject("adresse manquante"); return; }
        Context ctx = getContext();
        Intent i = new Intent(ctx, HrService.class).putExtra(HrService.EXTRA_ADDRESS, address);
        try { ContextCompat.startForegroundService(ctx, i); call.resolve(); }
        catch (Exception e) { call.reject("démarrage impossible : " + e.getMessage()); }
    }

    @PluginMethod
    public void stop(PluginCall call) {
        getContext().stopService(new Intent(getContext(), HrService.class));
        call.resolve();
    }

    @PluginMethod
    public void getState(PluginCall call) {
        JSObject o = new JSObject();
        o.put("running", HrService.running);
        o.put("connected", HrService.connected);
        o.put("startMs", HrService.startMs);
        o.put("lastMs", HrService.lastMs);
        o.put("maxGapMs", HrService.maxGapMs);
        o.put("hr", HrService.hr);
        o.put("drops", HrService.drops);
        o.put("error", HrService.lastError);
        synchronized (HrService.LOCK) { o.put("n", HrService.SAMPLES.size()); }
        call.resolve(o);
    }

    /** Mesures à partir de l'indice « from » : [[ms depuis le début, bpm], …] */
    @PluginMethod
    public void getSamples(PluginCall call) {
        int from = call.getInt("from", 0);
        JSArray arr = new JSArray();
        synchronized (HrService.LOCK) {
            for (int k = Math.max(0, from); k < HrService.SAMPLES.size(); k++) {
                long[] s = HrService.SAMPLES.get(k);
                JSArray p = new JSArray(); p.put(s[0]); p.put(s[1]); arr.put(p);
            }
        }
        JSObject o = new JSObject(); o.put("samples", arr); call.resolve(o);
    }
}
