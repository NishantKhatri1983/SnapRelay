package local.snaprelay;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;

/** Lightweight translucent notification trampoline; never inflates a second MainActivity. */
public final class ReconnectActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        boolean canListen = checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED
                || (DevModeBridge.useBridge(this) && DevModeBridge.isTrustedProvider(this));
        boolean hasNotify = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        if (WantedFlag.get(this) && canListen && hasNotify) {
            try {
                startForegroundService(new Intent(this, Listener.class).setAction("RECONNECT"));
            } catch (RuntimeException e) {
                Actions.say(this, "Tap Start to reconnect");
            }
        }
        try {
            startActivity(new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (RuntimeException ignored) {}
        finish();
    }
}
