package io.github.rouxy.polar;

import android.os.Bundle;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(NativeBlePlugin.class);
        registerPlugin(NativeFilePlugin.class);
        registerPlugin(NativeGpsPlugin.class);
        registerPlugin(NativeSpeechPlugin.class);
        super.onCreate(savedInstanceState);
        // Retour du téléphone (bouton ou geste) : la page décide (fenêtre ouverte, onglet précédent, accueil).
        // Sur l'accueil, l'application passe en arrière-plan sans être fermée : une séance ou un capteur reste actif.
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView w = getBridge() == null ? null : getBridge().getWebView();
                if (w == null) { moveTaskToBack(true); return; }
                w.evaluateJavascript("(function(){try{return window.perflabBack?(window.perflabBack()?'1':'0'):'x'}catch(e){return 'x'}})()", r -> {
                    if ("\"1\"".equals(r)) return;
                    if ("\"x\"".equals(r) && w.canGoBack()) w.goBack(); // page d'une version plus ancienne
                    else moveTaskToBack(true);
                });
            }
        });
    }
}
