package local.snaprelay;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.util.Log;
import java.io.*;

public final class Listener extends Service {
    static boolean active;
    static String status = "Stopped", result = "No gestures yet";
    static int background, matches, markers;
    static int accessState = Recovery.STOPPED;
    static final String WANTED = "listeningRequested";
    static final String CHANNEL_LISTEN = "listen";
    static final int NOTIF_ACTIVE = 200, NOTIF_REQUEST = 201, NOTIF_PAUSED = 202;

    private static final int END_EOF = 0, END_DENIED = 1, END_LIMITED = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Recovery recovery = new Recovery();
    private volatile Reader reader;
    private boolean closing;
    private boolean paused;
    private KeyStream keys;
    private long pendingSearch;
    private long pendingCapture;

    private boolean granted() {
        return checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED;
    }

    static String accessLabel() {
        switch (accessState) {
            case Recovery.FULL: return "Verified";
            case Recovery.WAITING: return "Checking";
            case Recovery.RETRYING: return "Reconnecting";
            case Recovery.LIMITED: return "Needs approval";
            case Recovery.DENIED: return "Blocked";
            default: return "Off";
        }
    }

    static void notifyPaused(Context c, String title, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_LISTEN, "Listening session", NotificationManager.IMPORTANCE_LOW));
        PendingIntent reconnect = PendingIntent.getActivity(c, 2,
                new Intent(c, ReconnectActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(NOTIF_PAUSED, new Notification.Builder(c, CHANNEL_LISTEN)
                .setSmallIcon(android.R.drawable.ic_menu_preferences)
                .setContentTitle("Snap Relay · " + title)
                .setContentText(text)
                .setContentIntent(reconnect)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build());
    }

    void watchCapture(long id) {
        pendingCapture = id;
        main.postDelayed(() -> {
            if (!closing && pendingCapture == id && ShotActivity.lastRequested != id) {
                result = "Capture dialog didn't open · check direct access";
            }
        }, 3000);
    }

    void watchLaunch(long id) {
        pendingSearch = id;
        // Android can silently decline startActivity. Show diagnostics in the app, never a tap-to-search prompt.
        main.postDelayed(() -> {
            if (!closing && pendingSearch == id && SearchActivity.lastFocused != id) {
                result = "Search didn't open · check Direct search";
            }
        }, 2500);
    }

    private final Runnable clock = () -> { keys.advance(System.currentTimeMillis()); schedule(); };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        boolean wanted = Actions.prefs(this).getBoolean(WANTED, false);
        boolean reconnect = "RECONNECT".equals(action);
        boolean boot = "BOOT".equals(action);
        boolean restored = boot || intent == null || (flags & START_FLAG_RETRY) != 0;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if ("STOP".equals(action)) {
            Actions.prefs(this).edit().putBoolean(WANTED, false).commit();
            closeReader();
            accessState = Recovery.STOPPED;
            nm.cancel(NOTIF_PAUSED);
            result = "Stopped by you";
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active && !reconnect) return START_STICKY;
        if (!recovery.start(restored || reconnect, wanted, granted())) {
            accessState = granted() ? Recovery.STOPPED : Recovery.DENIED;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!wanted) Actions.prefs(this).edit().putBoolean(WANTED, true).commit();
        closing = paused = false;
        active = true;
        accessState = Recovery.WAITING;
        status = restored ? "Resuming after restart" : "Checking log access";
        result = "Allow device log access if prompted";
        background = matches = markers = 0;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_LISTEN, "Listening session", NotificationManager.IMPORTANCE_LOW));
        nm.cancel(NOTIF_PAUSED);
        startForeground(NOTIF_ACTIVE, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        beginReader();
        return START_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // Keep the user-started foreground listener alive when the app card is swiped away.
        super.onTaskRemoved(rootIntent);
    }

    private void beginReader() {
        main.removeCallbacksAndMessages(null);
        pendingSearch = pendingCapture = 0;
        Reader old = reader;
        reader = null;
        if (old != null) old.cancel();
        keys = new KeyStream(this::onGesture);
        int gen = recovery.begin(SystemClock.elapsedRealtime());
        accessState = Recovery.WAITING;
        Reader next = new Reader(gen);
        reader = next;
        new Thread(next, "snap-events").start();
    }

    private void closeReader() {
        recovery.stop();
        closing = true;
        active = false;
        main.removeCallbacksAndMessages(null);
        Reader old = reader;
        reader = null;
        if (old != null) old.cancel();
    }

    private PendingIntent reconnectIntent() {
        return PendingIntent.getActivity(this, 2, new Intent(this, ReconnectActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification notification() {
        int f = PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), f);
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, Listener.class).setAction("STOP"), f);
        return new Notification.Builder(this, CHANNEL_LISTEN)
                .setSmallIcon(android.R.drawable.ic_menu_preferences)
                .setContentTitle("Snap Relay · " + status)
                .setContentText(result)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Reconnect", reconnectIntent()).build())
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    private void confirmAccess(int id, String why) {
        if (!recovery.confirm(id)) return;
        accessState = Recovery.FULL;
        status = "Listening · waiting for a press";
        result = why;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.cancel(NOTIF_PAUSED);
        nm.notify(NOTIF_ACTIVE, notification());
    }

    private void ended(int id, int reason) {
        if (!recovery.current(id)) return;
        reader = null;
        main.removeCallbacksAndMessages(null);
        NotificationManager nm = getSystemService(NotificationManager.class);
        boolean denied = reason == END_DENIED;
        boolean limited = reason == END_LIMITED;
        long wait = recovery.ended(id, SystemClock.elapsedRealtime(), granted(), denied, limited);
        accessState = recovery.state();
        if (wait < 0) {
            paused = true;
            if (!granted() || denied) {
                status = "Listening paused";
                result = granted() ? "Log access blocked · tap to reconnect" : "Log permission missing · open setup";
            } else {
                status = "Log access needs approval";
                result = "Tap to reconnect and allow device logs";
            }
            closeReader();
            // Keep recovery state accurate after closeReader() resets it.
            accessState = (!granted() || denied) ? Recovery.DENIED : Recovery.LIMITED;
            notifyPaused(this, status, result);
            stopSelf();
            return;
        }
        status = "Reconnecting";
        long secs = Math.max(1, wait / 1000);
        result = secs >= 60 ? "Retry in " + (secs / 60) + " min · or tap Reconnect"
                : "Retry in " + secs + " s · or tap Reconnect";
        nm.notify(NOTIF_ACTIVE, notification());
        if (recovery.failures() >= 3 && !MainActivity.visible) {
            notifyPaused(this, "Tap to reconnect", "Auto-retry active · tap if presses stop");
        }
        main.postDelayed(() -> {
            if (!recovery.waiting(id)) return;
            status = "Checking log access";
            result = "Retrying stream · tap Reconnect if needed";
            accessState = Recovery.WAITING;
            nm.notify(NOTIF_ACTIVE, notification());
            beginReader();
        }, wait);
    }

    private final class Reader implements Runnable {
        final int id;
        volatile java.lang.Process process;
        volatile boolean probed;

        Reader(int id) { this.id = id; }

        void cancel() {
            probed = true;
            java.lang.Process p = process;
            if (p != null) p.destroy();
        }

        @Override public void run() {
            int end = END_EOF;
            try {
                end = readSession();
            } catch (SecurityException e) {
                end = END_DENIED;
            } catch (IOException | RuntimeException ignored) {
                // Retry transient failures with capped backoff.
                end = END_EOF;
            } finally {
                destroyAndWait();
                final int resultEnd = end;
                main.post(() -> ended(id, resultEnd));
            }
        }

        private void destroyAndWait() {
            java.lang.Process p = process;
            process = null;
            if (p != null) {
                p.destroy();
                try { p.waitFor(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
        }

        /**
         * Phase 1: probe with an unfiltered stream checking only the PID column (no log text retained)
         * to distinguish real full access from Android's silent self-only restriction.
         * Phase 2: immediately close the probe and attach the strict UID=1000 key-tag filter.
         */
        private int readSession() throws IOException {
            int probeResult = probeAccess();
            if (probeResult != -1) return probeResult;
            if (reader != this) return END_EOF;
            main.post(() -> confirmAccess(id, "Log access verified"));
            return readFiltered();
        }

        /** Returns -1 when full access is verified, or an END_* constant otherwise. */
        private int probeAccess() throws IOException {
            final int myPid = android.os.Process.myPid();
            final String token = LogProbe.probeToken(id);
            ProcessBuilder pb = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "system",
                    "-v", "threadtime,epoch,uid", "-T", "1");
            java.lang.Process p = pb.redirectErrorStream(true).start();
            process = p;
            if (reader != this) return END_EOF;

            Thread emitter = new Thread(() -> {
                for (int i = 0; i < LogProbe.PROBE_MAX_ATTEMPTS && reader == this && !probed; i++) {
                    Log.i(LogProbe.TAG, token);
                    try { Thread.sleep(LogProbe.PROBE_INTERVAL_MS); }
                    catch (InterruptedException e) { return; }
                }
            }, "snap-probe-" + id);
            emitter.setDaemon(true);
            emitter.start();

            int ownProbes = 0;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String line; reader == this && (line = in.readLine()) != null;) {
                    if (LogProbe.isPermissionDenied(line)) return END_DENIED;
                    if (LogProbe.isStreamError(line)) return END_EOF;
                    int pid = LogProbe.parsePid(line);
                    if (pid > 0 && pid != myPid) {
                        // Do not inspect, store, or forward other apps' lines.
                        return -1;
                    }
                    if (LogProbe.isOwnProbe(line, myPid, token) && ++ownProbes >= LogProbe.PROBE_DENY_COUNT) {
                        return END_LIMITED;
                    }
                }
            } finally {
                probed = true;
                emitter.interrupt();
                destroyAndWait();
            }
            return END_EOF;
        }

        private int readFiltered() throws IOException {
            // The filter runs inside logcat. No general log buffer is copied into Java or written to disk.
            long start = System.currentTimeMillis();
            String since = LogProbe.formatSince(start);
            ProcessBuilder pb = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "system",
                    "-v", "threadtime,epoch,uid", "--uid=1000", "-T", since, "-e",
                    "KEYCODE_ACTION_BUTTON_CLICK|should not notify undefined keys in restrict listen mode",
                    "-s", "KEYLOG_PhoneWindowManagerExtImpl:V", "PhoneWindowManagerExtImpl:V", "KEYLOG_OplusKeyEventUtil:V");
            java.lang.Process p = pb.redirectErrorStream(true).start();
            process = p;
            if (reader != this) return END_EOF;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String line; reader == this && (line = in.readLine()) != null;) {
                    if (LogProbe.isPermissionDenied(line)) return END_DENIED;
                    if (LogProbe.isStreamError(line)) return END_EOF;
                    final String s = line;
                    if (s.contains("restrict listen mode")) {
                        main.post(() -> { if (recovery.current(id)) markers++; });
                    } else if (s.contains(KeyStream.KEY)) {
                        main.post(() -> { if (recovery.current(id)) event(s, start, id); });
                    }
                }
            }
            return END_EOF;
        }
    }

    private void event(String s, long start, int id) {
        matches++;
        int before = keys.edges;
        keys.accept(s, System.currentTimeMillis(), start);
        if (keys.edges != before) {
            status = keys.releases + " releases · " + background + " background gestures";
            confirmAccess(id, "Key signal received");
            schedule();
        }
    }

    private void schedule() {
        main.removeCallbacks(clock);
        if (keys.deadline() >= 0) main.postDelayed(clock, Math.max(1, keys.deadline() - System.currentTimeMillis() + 15));
    }

    private void onGesture(int g) {
        pendingSearch = pendingCapture = 0;
        if (!MainActivity.visible) background++;
        status = keys.releases + " releases · " + background + " background gestures";
        String outcome;
        try { outcome = Actions.run(this, Actions.choice(this, g)); }
        catch (RuntimeException e) { outcome = e.getClass().getSimpleName(); }
        result = Actions.GESTURES[g] + " · " + outcome;
        getSystemService(NotificationManager.class).notify(NOTIF_ACTIVE, notification());
    }

    @Override public void onDestroy() {
        closeReader();
        if (!paused) {
            status = "Stopped";
            accessState = Recovery.STOPPED;
        }
        getSystemService(NotificationManager.class).cancel(NOTIF_REQUEST);
        super.onDestroy();
    }
}
