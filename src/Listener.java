package local.snaprelay;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.*;
import android.util.Log;
import java.io.*;
import java.util.function.IntConsumer;

public final class Listener extends Service {
    static boolean active;
    static String status = "Stopped", result = "No gestures yet";
    static String mode = "Off";
    static int background, matches, markers;
    static int accessState = Recovery.STOPPED;
    static final String WANTED = "listeningRequested";
    static final String CHANNEL_LISTEN = "listen";
    static final int NOTIF_ACTIVE = 200, NOTIF_REQUEST = 201, NOTIF_PAUSED = 202;

    private static final int END_EOF = 0, END_DENIED = 1, END_LIMITED = 2;
    private static final long BRIDGE_APPROVAL_RETRY_MS = 30000L;
    private static final long BRIDGE_WAIT_MIN_MS = 15000L;

    private static Listener instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Recovery recovery = new Recovery();
    private volatile Reader reader;
    private DevModeBridge.StreamClient bridge;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private boolean closing;
    private boolean paused;
    private boolean forceLocal;
    private boolean bridgeWaiting;
    private boolean notifiedApproval;
    private KeyStream keys;
    private long pendingSearch;
    private long pendingCapture;

    static boolean sendScreenshotIfBound(IntConsumer done) {
        Listener current = instance;
        if (current == null || current.bridge == null || !current.bridge.isReady()) return false;
        return current.bridge.sendScreenshot(done);
    }

    static void updateActionOutcome(String message) {
        result = message;
        Listener current = instance;
        if (current != null && active) {
            NotificationManager nm = current.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIF_ACTIVE, current.notification());
        }
    }

    private boolean granted() {
        return checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canUseBridge() {
        return !forceLocal && DevModeBridge.useBridge(this) && DevModeBridge.isTrustedProvider(this);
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

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        boolean wanted = Actions.prefs(this).getBoolean(WANTED, false);
        boolean reconnect = "RECONNECT".equals(action);
        boolean localOnly = "LOCAL".equals(action);
        boolean boot = "BOOT".equals(action);
        boolean restored = boot || intent == null || (flags & START_FLAG_RETRY) != 0;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if ("STOP".equals(action)) {
            Actions.prefs(this).edit().putBoolean(WANTED, false).commit();
            closeReader();
            accessState = Recovery.STOPPED;
            mode = "Off";
            nm.cancel(NOTIF_PAUSED);
            result = "Stopped by you";
            stopSelf();
            return START_NOT_STICKY;
        }
        if (localOnly) forceLocal = true;
        else if (reconnect) forceLocal = false;

        boolean allowedNow = granted() || canUseBridge();
        if (active && !reconnect && !localOnly) return START_STICKY;
        if (!recovery.start(restored || reconnect || localOnly, wanted, allowedNow)) {
            accessState = allowedNow ? Recovery.STOPPED : Recovery.DENIED;
            mode = "Off";
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!wanted) Actions.prefs(this).edit().putBoolean(WANTED, true).commit();
        closing = paused = bridgeWaiting = notifiedApproval = false;
        active = true;
        accessState = Recovery.WAITING;
        status = restored ? "Resuming after restart" : "Connecting";
        result = canUseBridge() ? "Connecting to Dev Mode Tiles" : "Allow device log access if prompted";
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
        stopStreams();
        keys = new KeyStream(this::onGesture);
        int gen = recovery.begin(SystemClock.elapsedRealtime());
        accessState = Recovery.WAITING;
        bridgeWaiting = false;

        if (canUseBridge()) {
            ensureWifiWatch();
            mode = "Dev Mode Tiles";
            status = "Connecting to Dev Mode Tiles";
            result = "Starting shell key relay";
            getSystemService(NotificationManager.class).notify(NOTIF_ACTIVE, notification());
            final long streamStart = System.currentTimeMillis();
            DevModeBridge.StreamClient client = new DevModeBridge.StreamClient(this, new DevModeBridge.StreamCallback() {
                @Override public void onReady() {
                    if (!recovery.current(gen)) return;
                    bridgeWaiting = false;
                    notifiedApproval = false;
                    confirmAccess(gen, "Dev Mode Tiles active (no log prompt)");
                }
                @Override public void onLine(String line) {
                    if (!recovery.current(gen)) return;
                    if (line.contains("restrict listen mode")) markers++;
                    else if (line.contains(KeyStream.KEY)) event(line, streamStart, gen);
                }
                @Override public void onEnded(int code) {
                    bridgeEnded(gen, code);
                }
            });
            bridge = client;
            client.start();
            return;
        }

        unregisterWifiWatch();
        mode = "Local logcat";
        Reader next = new Reader(gen);
        reader = next;
        new Thread(next, "snap-events").start();
    }

    private void bridgeEnded(int id, int code) {
        if (!recovery.current(id)) return;
        bridge = null;
        main.removeCallbacksAndMessages(null);
        NotificationManager nm = getSystemService(NotificationManager.class);
        long wait = recovery.ended(id, SystemClock.elapsedRealtime(), true, false, false);
        bridgeWaiting = true;

        if (code == DevModeBridge.REPLY_DENIED) {
            accessState = Recovery.LIMITED;
            status = "Approval needed in Dev Mode Tiles";
            result = "Enable Snap Relay key detection in App bridge";
            wait = BRIDGE_APPROVAL_RETRY_MS;
            if (!notifiedApproval && !MainActivity.visible) {
                notifiedApproval = true;
                notifyPaused(this, status, result);
            }
        } else if (code == DevModeBridge.REPLY_DISABLED
                || code == DevModeBridge.REPLY_PORT
                || code == DevModeBridge.REPLY_PAIR) {
            accessState = Recovery.RETRYING;
            status = "Waiting for Wireless debugging";
            result = DevModeBridge.describe(code) + " · auto-resumes on Wi-Fi";
            wait = Math.max(wait, BRIDGE_WAIT_MIN_MS);
        } else {
            accessState = Recovery.RETRYING;
            status = "Reconnecting bridge";
            long secs = Math.max(1, wait / 1000);
            result = DevModeBridge.describe(code) + " · retry in "
                    + (secs >= 60 ? (secs / 60) + " min" : secs + " s");
        }
        nm.notify(NOTIF_ACTIVE, notification());
        main.postDelayed(() -> {
            if (!recovery.waiting(id) || closing) return;
            beginReader();
        }, wait);
    }

    private void ensureWifiWatch() {
        if (wifiCallback != null) return;
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) return;
        wifiCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                main.post(() -> {
                    if (closing || !active || !bridgeWaiting || !canUseBridge()) return;
                    bridgeWaiting = false;
                    beginReader();
                });
            }
        };
        try {
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCallback);
        } catch (RuntimeException ignored) {
            wifiCallback = null;
        }
    }

    private void unregisterWifiWatch() {
        if (wifiCallback == null) return;
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm != null) {
            try { cm.unregisterNetworkCallback(wifiCallback); } catch (RuntimeException ignored) {}
        }
        wifiCallback = null;
    }

    private void stopStreams() {
        DevModeBridge.StreamClient oldBridge = bridge;
        bridge = null;
        if (oldBridge != null) oldBridge.stop();
        Reader oldReader = reader;
        reader = null;
        if (oldReader != null) oldReader.cancel();
    }

    private void closeReader() {
        recovery.stop();
        closing = true;
        active = false;
        bridgeWaiting = false;
        main.removeCallbacksAndMessages(null);
        unregisterWifiWatch();
        stopStreams();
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
        status = canUseBridge() ? "Listening · Dev Mode Tiles" : "Listening · waiting for a press";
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
            accessState = (!granted() || denied) ? Recovery.DENIED : Recovery.LIMITED;
            mode = "Off";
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

        private int readSession() throws IOException {
            int probeResult = probeAccess();
            if (probeResult != -1) return probeResult;
            if (reader != this) return END_EOF;
            main.post(() -> confirmAccess(id, "Log access verified"));
            return readFiltered();
        }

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
                    if (pid > 0 && pid != myPid) return -1;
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
        if (instance == this) instance = null;
        if (!paused) {
            status = "Stopped";
            accessState = Recovery.STOPPED;
            mode = "Off";
        }
        getSystemService(NotificationManager.class).cancel(NOTIF_REQUEST);
        super.onDestroy();
    }
}
