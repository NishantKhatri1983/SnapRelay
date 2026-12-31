package local.snaprelay;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

/** Resumes a user-requested listening session after reboot or app update. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        if (!Actions.prefs(context).getBoolean(Listener.WANTED, false)) return;
        boolean canBridge = DevModeBridge.useBridge(context) && DevModeBridge.isTrustedProvider(context);
        boolean canLogs = context.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED;
        if (!canLogs && !canBridge) return;
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            context.startForegroundService(new Intent(context, Listener.class).setAction("BOOT"));
        } catch (RuntimeException blocked) {
            Listener.status = "Listening paused";
            Listener.result = "Tap to resume after restart";
            Listener.accessState = Recovery.LIMITED;
            Listener.notifyPaused(context, "Listening paused", "Tap to resume key detection");
        }
    }
}
