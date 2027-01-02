package io.github.rouxy.polar;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.location.LocationManager;

import androidx.core.content.ContextCompat;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

/** GPS natif : démarre le service de localisation (écran verrouillé) et rend les points reçus. */
@CapacitorPlugin(name = "NativeGps", permissions = {
    @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION })
})
public class NativeGpsPlugin extends Plugin {
    static volatile NativeGpsPlugin inst;

    @Override public void load() { inst = this; }

    /** Réveille la page à chaque position : ses minuteries sont ralenties écran verrouillé. */
    static void signal() { NativeGpsPlugin p = inst; if (p != null) try { p.notifyListeners("fix", new JSObject()); } catch (Exception e) { /* page absente */ } }

    /** Ligne utile affichée dans la notification. */
    @PluginMethod
    public void info(PluginCall call) { GpsService.info = call.getString("text", ""); GpsService.refresh(); call.resolve(); }


    @PluginMethod
    public void start(PluginCall call) {
        if (getPermissionState("location") != PermissionState.GRANTED) { requestPermissionForAlias("location", call, "afterPermission"); return; }
        launch(call);
    }

    @PermissionCallback
    private void afterPermission(PluginCall call) {
        if (getPermissionState("location") == PermissionState.GRANTED) launch(call); else call.reject("permission");
    }

    private void launch(PluginCall call) {
        Context ctx = getContext();
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null || !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { call.reject("gps-desactive"); return; }
            GpsService.stopped = ""; long first = GpsService.first();
            ContextCompat.startForegroundService(ctx, new Intent(ctx, GpsService.class));
            JSObject r = GpsService.drain(Long.MAX_VALUE); // seul « next » nous intéresse
            r.put("first", first); // positions déjà reçues et pas encore lues (page rechargée en pleine séance)
            call.resolve(r);
        } catch (Exception e) { call.reject("démarrage impossible : " + e.getMessage()); }
    }

    @PluginMethod
    public void stop(PluginCall call) {
        getContext().stopService(new Intent(getContext(), GpsService.class));
        call.resolve();
    }

    @PluginMethod
    public void drain(PluginCall call) {
        call.resolve(GpsService.drain(BleHub.numero(call, "from")));
    }
}
