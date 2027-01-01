package io.github.rouxy.polar;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.Locale;

/** Lit une phrase courte avec la voix d'Android (la WebView n'a pas de synthèse vocale). Baisse la musique pendant l'annonce ; une nouvelle annonce remplace la précédente. */
@CapacitorPlugin(name = "NativeSpeech")
public class NativeSpeechPlugin extends Plugin {
    private TextToSpeech tts;
    private boolean ready = false, failed = false;
    private String pending = null;
    private int n = 0;
    private AudioManager am;
    private AudioFocusRequest focus;

    private final AudioAttributes attrs = new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();

    @Override
    public void load() {
        am = (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
        tts = new TextToSpeech(getContext().getApplicationContext(), status -> {
            synchronized (NativeSpeechPlugin.this) {
                if (status != TextToSpeech.SUCCESS || tts == null) { failed = true; return; }
                int lang = tts.setLanguage(Locale.FRANCE);
                if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) { failed = true; return; }
                tts.setAudioAttributes(attrs);
                tts.setSpeechRate(1.1f);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { }
                    @Override public void onDone(String id) { release(id); }
                    @Override public void onError(String id) { release(id); }
                });
                ready = true;
                if (pending != null) { say(pending); pending = null; }
            }
        });
    }

    @PluginMethod
    public void speak(PluginCall call) {
        String text = call.getString("text");
        if (text == null || text.trim().isEmpty()) { call.reject("texte manquant"); return; }
        if (text.length() > 300) text = text.substring(0, 300);
        synchronized (this) {
            if (failed) { call.reject("voix française indisponible"); return; }
            if (!ready) { pending = text; call.resolve(); return; }
            if (say(text)) call.resolve(); else call.reject("lecture impossible");
        }
    }

    private boolean say(String text) {
        if (Build.VERSION.SDK_INT >= 26 && am != null) {
            if (focus == null) focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build();
            am.requestAudioFocus(focus);
        }
        n++;
        return tts.speak(text, TextToSpeech.QUEUE_FLUSH, new Bundle(), String.valueOf(n)) == TextToSpeech.SUCCESS;
    }

    private synchronized void release(String id) {
        if (!String.valueOf(n).equals(id)) return; // une annonce plus récente est en cours
        if (Build.VERSION.SDK_INT >= 26 && am != null && focus != null) am.abandonAudioFocusRequest(focus);
    }

    @Override
    protected void handleOnDestroy() {
        synchronized (this) { ready = false; if (tts != null) { tts.stop(); tts.shutdown(); tts = null; } }
        super.handleOnDestroy();
    }
}
