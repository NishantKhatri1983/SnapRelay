package local.snaprelay;

import android.content.Context;
import java.io.File;
import java.io.IOException;

/**
 * Atomic, zero-cache cross-process flag file for the user's listening request,
 * avoiding SharedPreferences staleness between the UI and :listen processes.
 */
final class WantedFlag {
    private static final String FILE = "listening.wanted";

    private WantedFlag() {}

    private static File file(Context c) {
        return new File(c.getNoBackupFilesDir(), FILE);
    }

    static boolean get(Context c) {
        File f = file(c);
        if (f.exists()) return true;
        // One-time migration from pre-0.3.6 SharedPreferences flag.
        if (Actions.prefs(c).getBoolean(Listener.WANTED, false)) {
            set(c, true);
            Actions.prefs(c).edit().remove(Listener.WANTED).apply();
            return true;
        }
        return false;
    }

    static void set(Context c, boolean wanted) {
        File f = file(c);
        if (wanted) {
            if (!f.exists()) {
                try { f.createNewFile(); } catch (IOException ignored) {}
            }
        } else {
            f.delete();
            Actions.prefs(c).edit().remove(Listener.WANTED).apply();
        }
    }
}
