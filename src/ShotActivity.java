package local.snaprelay;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.os.PowerManager;
import android.widget.Toast;

public final class ShotActivity extends Activity {
    private static final int CONSENT = 1;

    static boolean unlocked(Context context) {
        KeyguardManager guard = context.getSystemService(KeyguardManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return guard != null && power != null && power.isInteractive()
                && !guard.isKeyguardLocked() && !guard.isDeviceLocked();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        if (!unlocked(this)) {
            finish();
            return;
        }
        // A recreated activity is already waiting for the system's answer.
        if (state != null) return;
        try {
            MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
            startActivityForResult(manager.createScreenCaptureIntent(), CONSENT);
        } catch (RuntimeException unavailable) {
            Toast.makeText(this, "Screen capture unavailable", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CONSENT) return;
        try {
            if (result == RESULT_OK && data != null && unlocked(this)) {
                startForegroundService(new Intent(this, ShotService.class)
                        .putExtra(ShotService.CONSENT_DATA, data));
            }
        } catch (RuntimeException denied) {
            Toast.makeText(this, "Could not start screenshot", Toast.LENGTH_SHORT).show();
        } finally {
            finish();
        }
    }
}
