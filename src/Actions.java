package local.snaprelay;

import android.app.*;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.widget.Toast;

final class Actions {
    static final String[] GESTURES = {"Single press", "Double press", "Hold & release"};
    static final String[] LABELS = {"Flashlight", "Screenshot", "Circle to Search", "Do nothing"};
    static final String CH = "requests";
    // Recommended default layout: single=Flashlight, double=Circle to Search, hold=Do nothing.
    // Works with ColorOS Snap Key set to Nothing (no side popup, use 3-finger swipe for screenshots)
    // or Screenshot (native hold screenshot, no duplicate action).
    static int defaultChoice(int gesture) {
        if (gesture == 1) return 2;
        if (gesture == 2) return 3;
        return 0;
    }
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("actions", 0); }
    static int choice(Context c, int gesture) { return prefs(c).getInt("g"+gesture, defaultChoice(gesture)); }
    static boolean locked(Context c) {
        return c.getSystemService(KeyguardManager.class).isKeyguardLocked() || !c.getSystemService(PowerManager.class).isInteractive();
    }
    static void say(Context c, String msg) { Toast.makeText(c, msg, Toast.LENGTH_SHORT).show(); }
    static String run(Context c, int what) {
        return run(c, what, -1, -1, DevModeBridge.useBridge(c));
    }
    static String run(Context c, int what, int torchLevel, int torchSeconds, boolean useBridge) {
        if (what == 3) return "No action";
        if (what == 0) {
            Context app = c.getApplicationContext();
            return torchSeconds >= 0 && torchLevel >= 1
                    ? Torch.toggle(app, torchLevel, torchSeconds)
                    : Torch.toggle(app);
        }
        if (locked(c)) return "Skipped while locked";
        if (what == 2) {
            long request = SystemClock.elapsedRealtime();
            Intent search = new Intent(c,SearchActivity.class)
                    .putExtra("request",request)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            try {
                c.startActivity(search);
            } catch (RuntimeException denied) {
                return "Search blocked · check Direct search";
            }
            if (c instanceof Listener) ((Listener)c).watchLaunch(request);
            return "Search requested";
        }
        if (what != 1 || !ShotActivity.unlocked(c)) return "Screenshot skipped";
        if (useBridge && DevModeBridge.isTrustedProvider(c)) {
            Context app = c.getApplicationContext();
            DevModeBridge.requestScreenshot(app, code -> {
                if (code == DevModeBridge.REPLY_OK) {
                    Listener.updateActionOutcome("Native screenshot taken");
                } else {
                    String msg = "Screenshot: " + DevModeBridge.describe(code);
                    Listener.updateActionOutcome(msg);
                    say(app, msg);
                }
            });
            return "Native screenshot requested";
        }
        Intent i = new Intent(c, ShotActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        boolean foreground = c instanceof Activity || Listener.isUiVisible();
        if (foreground || Settings.canDrawOverlays(c)) {
            long request=SystemClock.elapsedRealtime();
            try {
                c.startActivity(i.putExtra("directRequest",request));
                if (c instanceof Listener) ((Listener)c).watchCapture(request);
                return "Screenshot consent requested";
            } catch (RuntimeException blocked) {
                return "Screenshot blocked · check direct access";
            }
        }
        // Only the no-access background path needs a user tap to launch the activity.
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH,"Tap to finish an action",NotificationManager.IMPORTANCE_HIGH));
        if (!nm.areNotificationsEnabled() || nm.getNotificationChannel(CH).getImportance()==0) return "Notifications disabled";
        Notification n = new Notification.Builder(c, CH).setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Screenshot").setContentText("Tap to request a single screenshot")
                .setTimeoutAfter(12000).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(PendingIntent.getActivity(c, what, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).build();
        nm.notify(201,n);
        return "Tap notification · "+LABELS[what];
    }
}
