package io.github.rouxy.polar;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/** Enregistre un fichier produit par la page (JSON de séance, GPX, sauvegarde…) dans Téléchargements : le téléchargement de la WebView ne gère pas les blobs. */
@CapacitorPlugin(name = "NativeFile")
public class NativeFilePlugin extends Plugin {

    @PluginMethod
    public void save(PluginCall call) {
        String name = call.getString("name"), data = call.getString("data"), mime = call.getString("mime");
        if (name == null || data == null) { call.reject("nom ou données manquants"); return; }
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (mime == null || mime.isEmpty()) mime = "application/octet-stream";
        try {
            byte[] bytes = Base64.decode(data, Base64.DEFAULT);
            JSObject out = new JSObject();
            if (Build.VERSION.SDK_INT >= 29) {
                ContentResolver cr = getContext().getContentResolver();
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PerformanceLab");
                v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri == null) { call.reject("création du fichier impossible"); return; }
                try (OutputStream os = cr.openOutputStream(uri)) {
                    if (os == null) throw new Exception("écriture impossible");
                    os.write(bytes);
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(uri, done, null, null);
                out.put("where", "Téléchargements/PerformanceLab");
            } else {
                File dir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) { call.reject("stockage indisponible"); return; }
                File f = new File(dir, name);
                try (FileOutputStream os = new FileOutputStream(f)) { os.write(bytes); }
                out.put("where", f.getParent());
            }
            out.put("name", name);
            call.resolve(out);
        } catch (Exception e) {
            call.reject("enregistrement impossible : " + e.getMessage());
        }
    }
}
