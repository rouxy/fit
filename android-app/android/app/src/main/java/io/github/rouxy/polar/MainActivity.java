package io.github.rouxy.polar;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(NativeHrPlugin.class);
        registerPlugin(NativeBlePlugin.class);
        registerPlugin(NativeFilePlugin.class);
        registerPlugin(NativeGpsPlugin.class);
        super.onCreate(savedInstanceState);
    }
}
