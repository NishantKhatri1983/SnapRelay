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

/**
 * Runs in the dedicated headless {@code :listen} process so no Activity/HWUI/GPU memory
 * stays resident while listening in the background.
 */
public final class Listener extends Service {
    static final String WANTED = "listeningRequested";
    static final String CHANNEL_LISTEN = "listen";
    static final int NOTIF_ACTIVE = 200, NOTIF_REQUEST = 201, NOTIF_PAUSED = 202;

    // UI <-> :listen Messenger protocol (no polling when UI is closed).
    static final int MSG_SUBSCRIBE = 1;
    static final int MSG_UNSUBSCRIBE = 2;
    static final int MSG_RELOAD_PREFS = 3;
    static final int MSG_TRY_TORCH = 4;
    static final int MSG_STOP_TORCH = 5;
    static final int MSG_STATE = 10;

    static boolean active;
    static String status = "Stopped", result = "No gestures yet", mode = "Off";
    static int background, matches, markers;
    static int accessState = Recovery.STOPPED;

    private static final int END_EOF = 0, END_DENIED = 1, END_LIMITED = 2;
    private static final long BRIDGE_APPROVAL_RETRY_MS = 30000L;
    private static final long BRIDGE_WAIT_MIN_MS = 15000L;

    private static Listener instance;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Recovery recovery = new Recovery();
    private final Messenger uiEndpoint = new Messenger(new Handler(Looper.getMainLooper(), this::handleUiMessage));
    private Messenger uiClient;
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

    // Cached preferences in RAM so key presses never hit SharedPreferences on disk.
    private int g0, g1, g2, torchLevel = 2, torchSeconds = TorchTiming.DEFAULT;
    private boolean useBridgePref = true;

    private boolean handleUiMessage(Message msg) {
        switch (msg.what) {
            case MSG_SUBSCRIBE:
                uiClient = msg.replyTo;
                pushState();
                break;
            case MSG_UNSUBSCRIBE:
                if (msg.replyTo == null || uiClient == null
                        || msg.replyTo.getBinder().equals(uiClient.getBinder())) {
                    uiClient = null;
                }
                break;
            case MSG_RELOAD_PREFS: {
                Bundle b = msg.getData();
                if (b != null) {
                    g0 = b.getInt("g0", g0);
                    g1 = b.getInt("g1", g1);
                    g2 = b.getInt("g2", g2);
                    torchLevel = b.getInt(Torch.LEVEL, torchLevel);
                    torchSeconds = b.getInt(Torch.SECONDS, torchSeconds);
                    useBridgePref = b.getBoolean(DevModeBridge.PREF_USE_BRIDGE, useBridgePref);
                    if (torchSeconds == 0) Torch.stop();
                } else {
                    loadPrefs();
                }
                break;
            }
            case MSG_TRY_TORCH: {
                String out = Torch.toggle(getApplicationContext(), torchLevel, torchSeconds);
                result = out;
                notifyStateChanged();
                break;
            }
            case MSG_STOP_TORCH:
                Torch.stop();
                pushState();
                break;
        }
        return true;
    }

    private void loadPrefs() {
        SharedPreferences p = Actions.prefs(this);
        g0 = p.getInt("g0", Actions.defaultChoice(0));
        g1 = p.getInt("g1", Actions.defaultChoice(1));
        g2 = p.getInt("g2", Actions.defaultChoice(2));
        torchLevel = p.getInt(Torch.LEVEL, 2);
        torchSeconds = TorchTiming.seconds(p.getInt(Torch.SECONDS, TorchTiming.DEFAULT));
        useBridgePref = p.getBoolean(DevModeBridge.PREF_USE_BRIDGE, true);
    }

    private int cachedChoice(int gesture) {
        if (gesture == 1) return g1;
        if (gesture == 2) return g2;
        return g0;
    }

    private void pushState() {
        Messenger target = uiClient;
        if (target == null) return;
        Bundle b = new Bundle(8);
        b.putBoolean("active", active);
        b.putString("status", status);
        b.putString("result", result);
        b.putString("mode", mode);
        b.putInt("access", accessState);
        b.putInt("matches", matches);
        b.putInt("markers", markers);
        b.putInt("torch", Torch.remaining());
        Message m = Message.obtain(null, MSG_STATE);
        m.setData(b);
        try {
            target.send(m);
        } catch (RemoteException | RuntimeException dead) {
            uiClient = null;
        }
    }

    private void notifyStateChanged() {
        if (active) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIF_ACTIVE, notification());
        }
        pushState();
    }

    static boolean isUiVisible() {
        Listener current = instance;
        return current != null && current.uiClient != null;
    }

    static boolean sendScreenshotIfBound(IntConsumer done) {
        Listener current = instance;
        if (current == null || current.bridge == null || !current.bridge.isReady()) return false;
        return current.bridge.sendScreenshot(done);
    }

    static void updateActionOutcome(String message) {
        result = message;
        Listener current = instance;
        if (current != null) current.notifyStateChanged();
    }

    private boolean granted() {
        return checkSelfPermission(android.Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean canUseBridge() {
        return !forceLocal && useBridgePref && DevModeBridge.isTrustedProvider(this);
    }

    static String accessLabel(int code) {
        switch (code) {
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
                pushState();
            }
        }, 3000);
    }

    void watchLaunch(long id) {
        pendingSearch = id;
        main.postDelayed(() -> {
            if (!closing && pendingSearch == id && SearchActivity.lastFocused != id) {
                result = "Search didn't open · check Direct search";
                pushState();
            }
        }, 2500);
    }

    private final Runnable clock = () -> { keys.advance(System.currentTimeMillis()); schedule(); };

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        loadPrefs();
    }

    @Override public IBinder onBind(Intent intent) { return uiEndpoint.getBinder(); }

    @Override public boolean onUnbind(Intent intent) {
        uiClient = null;
        return false;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        boolean wanted = WantedFlag.get(this);
        boolean reconnect = "RECONNECT".equals(action);
        boolean forceReconnect = "FORCE_RECONNECT".equals(action);
        boolean localOnly = "LOCAL".equals(action);
        boolean boot = "BOOT".equals(action);
        boolean restored = boot || intent == null || (flags & START_FLAG_RETRY) != 0;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if ("STOP".equals(action)) {
            WantedFlag.set(this, false);
            closeReader();
            accessState = Recovery.STOPPED;
            mode = "Off";
            nm.cancel(NOTIF_PAUSED);
            result = "Stopped by you";
            pushState();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (localOnly) forceLocal = true;
        else if (reconnect || forceReconnect) forceLocal = false;

        loadPrefs();
        boolean allowedNow = granted() || canUseBridge();
        if (active && !forceReconnect && !localOnly
                && (!reconnect || accessState == Recovery.FULL)) {
            pushState();
            return START_STICKY;
        }
        if (!recovery.start(restored || reconnect || forceReconnect || localOnly, wanted, allowedNow)) {
            accessState = allowedNow ? Recovery.STOPPED : Recovery.DENIED;
            mode = "Off";
            pushState();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!wanted) WantedFlag.set(this, true);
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
        // Keep the user-started headless foreground listener alive when the UI card is swiped away.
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
            // Only watch Wi-Fi while waiting/disconnected — unregister once READY to avoid wakeups.
            unregisterWifiWatch();
            mode = "Dev Mode Tiles";
            status = "Connecting to Dev Mode Tiles";
            result = "Starting shell key relay";
            notifyStateChanged();
            final long streamStart = System.currentTimeMillis();
            DevModeBridge.StreamClient client = new DevModeBridge.StreamClient(this, new DevModeBridge.StreamCallback() {
                @Override public void onReady() {
                    if (!recovery.current(gen)) return;
                    bridgeWaiting = false;
                    notifiedApproval = false;
                    unregisterWifiWatch();
                    confirmAccess(gen, "Dev Mode Tiles active (no log prompt)");
                }
                @Override public void onLine(String line) {
                    if (!recovery.current(gen)) return;
                    if (line.contains("restrict listen mode")) {
                        markers++;
                        pushState();
                    } else if (line.contains(KeyStream.KEY)) {
                        event(line, streamStart, gen);
                    }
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
        pushState();
        Reader next = new Reader(gen);
        reader = next;
        new Thread(next, "snap-events").start();
    }

    private void bridgeEnded(int id, int code) {
        if (!recovery.current(id)) return;
        bridge = null;
        main.removeCallbacksAndMessages(null);
        long wait = recovery.ended(id, SystemClock.elapsedRealtime(), true, false, false);
        bridgeWaiting = true;
        ensureWifiWatch();

        if (code == DevModeBridge.REPLY_DENIED) {
            accessState = Recovery.LIMITED;
            status = "Approval needed in Dev Mode Tiles";
            result = "Enable Snap Relay key detection in App bridge";
            wait = BRIDGE_APPROVAL_RETRY_MS;
            if (!notifiedApproval && uiClient == null) {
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
        notifyStateChanged();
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
        notifyStateChanged();
    }

    private void ended(int id, int reason) {
        if (!recovery.current(id)) return;
        reader = null;
        main.removeCallbacksAndMessages(null);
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
            pushState();
            notifyPaused(this, status, result);
            stopSelf();
            return;
        }
        status = "Reconnecting";
        long secs = Math.max(1, wait / 1000);
        result = secs >= 60 ? "Retry in " + (secs / 60) + " min · or tap Reconnect"
                : "Retry in " + secs + " s · or tap Reconnect";
        notifyStateChanged();
        if (recovery.failures() >= 3 && uiClient == null) {
            notifyPaused(this, "Tap to reconnect", "Auto-retry active · tap if presses stop");
        }
        main.postDelayed(() -> {
            if (!recovery.waiting(id)) return;
            status = "Checking log access";
            result = "Retrying stream · tap Reconnect if needed";
            accessState = Recovery.WAITING;
            notifyStateChanged();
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
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()), 4096)) {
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
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()), 2048)) {
                for (String line; reader == this && (line = in.readLine()) != null;) {
                    if (LogProbe.isPermissionDenied(line)) return END_DENIED;
                    if (LogProbe.isStreamError(line)) return END_EOF;
                    final String s = line;
                    if (s.contains("restrict listen mode")) {
                        main.post(() -> { if (recovery.current(id)) { markers++; pushState(); } });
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
            if (!recovery.confirm(id)) pushState();
            else confirmAccess(id, "Key signal received");
            schedule();
        }
    }

    private void schedule() {
        main.removeCallbacks(clock);
        if (keys.deadline() >= 0) main.postDelayed(clock, Math.max(1, keys.deadline() - System.currentTimeMillis() + 15));
    }

    private void onGesture(int g) {
        pendingSearch = pendingCapture = 0;
        if (uiClient == null) background++;
        status = keys.releases + " releases · " + background + " background gestures";
        String outcome;
        try { outcome = Actions.run(this, cachedChoice(g), torchLevel, torchSeconds, useBridgePref); }
        catch (RuntimeException e) { outcome = e.getClass().getSimpleName(); }
        result = Actions.GESTURES[g] + " · " + outcome;
        notifyStateChanged();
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
