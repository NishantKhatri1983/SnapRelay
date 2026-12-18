package local.snaprelay;

import android.app.Activity;
import android.os.*;
import android.view.WindowManager;

/** Optional ColorOS 17 contextual search. No private API exemptions or alternative assistant. */
public final class SearchActivity extends Activity {
    static long lastFocused;
    private long request;
    private boolean tried;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        request = getIntent().getLongExtra("request",0);
        if (state != null || expired() || Actions.locked(this)) { finish(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN,0,0);
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE,0,0);
        new Handler(getMainLooper()).postDelayed(() -> { if (!isFinishing()) finish(); }, 2000);
    }
    private boolean expired() {
        long age = SystemClock.elapsedRealtime()-request;
        return request <= 0 || age < 0 || age > 2000;
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || tried || isFinishing()) return;
        tried = true;
        if (expired() || Actions.locked(this)) { finish(); return; }
        lastFocused = request;
        try {
            Object manager = getSystemService("contextual_search");
            Class<?> cfg = Class.forName("android.app.contextualsearch.ContextualSearchConfig");
            Class<?> builder = Class.forName(cfg.getName()+"$Builder");
            Object request = builder.getMethod("build").invoke(builder.getConstructor().newInstance());
            manager.getClass().getMethod("startContextualSearch", Activity.class, cfg).invoke(manager, this, request);
        } catch (Exception | LinkageError e) {
            Actions.say(this,"Circle to Search unavailable here. Hold the navigation bar instead.");
        }
        finish();
    }
}
