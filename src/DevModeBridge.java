package local.snaprelay;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.UserHandle;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/**
 * Signed, pinned client for Dev Mode Tiles (com.nishant.devmode.SnapRelayBridge).
 * Verifies the provider's exact certificate SHA-256 before binding and sends only
 * fixed action codes (201 screenshot, 202 start stream, 203 stop stream).
 */
final class DevModeBridge {
    static final String PROVIDER_PKG = "com.nishant.devmode";
    static final String PROVIDER_CLS = "com.nishant.devmode.SnapRelayBridge";
    static final String ACTION = "com.nishant.devmode.SNAP_RELAY_BRIDGE";
    static final String SIGNER_SHA256 = "31b11be948fdf9af7e948c43fe4e04314ecba823c4546872583aeb85c65da8ec";
    static final String PREF_USE_BRIDGE = "useDevModeBridge";

    static final int MSG_SCREENSHOT = 201;
    static final int MSG_STREAM_START = 202;
    static final int MSG_STREAM_STOP = 203;

    static final int REPLY_OK = 2;
    static final int REPLY_DISABLED = 3;
    static final int REPLY_PAIR = 4;
    static final int REPLY_PORT = 5;
    static final int REPLY_BUSY = 6;
    static final int REPLY_FAILED = 7;
    static final int REPLY_TIMEOUT = 8;
    static final int REPLY_DENIED = 9;
    static final int REPLY_STREAM_READY = 210;
    static final int REPLY_KEY_LINE = 211;
    static final int REPLY_STREAM_STOPPED = 212;

    private static final long REQUEST_TIMEOUT_MS = 22000L;

    private DevModeBridge() {}

    static boolean useBridge(Context c) {
        return Actions.prefs(c).getBoolean(PREF_USE_BRIDGE, true);
    }

    static void setUseBridge(Context c, boolean enabled) {
        Actions.prefs(c).edit().putBoolean(PREF_USE_BRIDGE, enabled).apply();
    }

    static Intent bridgeIntent() {
        return new Intent(ACTION).setComponent(new ComponentName(PROVIDER_PKG, PROVIDER_CLS));
    }

    static boolean isTrustedProvider(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            PackageInfo info = pm.getPackageInfo(PROVIDER_PKG, PackageManager.GET_SIGNING_CERTIFICATES);
            if (info.applicationInfo == null || info.sharedUserId != null) return false;
            int uid = info.applicationInfo.uid;
            if (!UserHandle.getUserHandleForUid(uid).equals(Process.myUserHandle())) return false;
            String[] pkgs = pm.getPackagesForUid(uid);
            if (pkgs == null || pkgs.length != 1 || !PROVIDER_PKG.equals(pkgs[0])) return false;
            if (info.signingInfo == null || info.signingInfo.hasMultipleSigners()) return false;
            if (info.signingInfo.getApkContentsSigners().length != 1) return false;
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(info.signingInfo.getApkContentsSigners()[0].toByteArray());
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return SIGNER_SHA256.equals(hex.toString());
        } catch (Exception unavailable) {
            return false;
        }
    }

    static String describe(int code) {
        switch (code) {
            case REPLY_OK: return "Completed";
            case REPLY_DISABLED: return "Wireless debugging off";
            case REPLY_PAIR: return "Pairing needed in Dev Mode Tiles";
            case REPLY_PORT: return "No Wi-Fi debugging port";
            case REPLY_BUSY: return "Bridge busy";
            case REPLY_TIMEOUT: return "Bridge timed out";
            case REPLY_DENIED: return "Enable Snap Relay in Dev Mode Tiles → App bridge";
            case REPLY_STREAM_READY: return "Streaming";
            case REPLY_STREAM_STOPPED: return "Stream stopped";
            default: return "Bridge request failed";
        }
    }

    static void requestScreenshot(Context c, IntConsumer callback) {
        Context app = c.getApplicationContext();
        if (!isTrustedProvider(app)) {
            callback.accept(REPLY_DENIED);
            return;
        }
        // Reuse the active stream binding when available so we never unbind SnapRelayBridge.
        if (Listener.sendScreenshotIfBound(callback)) return;
        new OneShotRequest(app, MSG_SCREENSHOT, callback).start();
    }

    private static final class OneShotRequest implements ServiceConnection {
        private final Context app;
        private final int what;
        private final IntConsumer callback;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final AtomicBoolean done = new AtomicBoolean();
        private final Runnable timer = () -> finish(REPLY_TIMEOUT);
        private final Messenger reply = new Messenger(new Handler(Looper.getMainLooper(), msg -> {
            finish(msg.what);
            return true;
        }));
        private boolean bound;

        OneShotRequest(Context app, int what, IntConsumer callback) {
            this.app = app;
            this.what = what;
            this.callback = callback;
        }

        void start() {
            main.postDelayed(timer, REQUEST_TIMEOUT_MS);
            try {
                bound = app.bindService(bridgeIntent(), this, Context.BIND_AUTO_CREATE);
            } catch (RuntimeException denied) {
                bound = false;
            }
            if (!bound) finish(REPLY_FAILED);
        }

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            if (done.get()) return;
            try {
                Message msg = Message.obtain(null, what);
                msg.replyTo = reply;
                new Messenger(service).send(msg);
            } catch (RemoteException | RuntimeException failure) {
                finish(REPLY_FAILED);
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) { finish(REPLY_FAILED); }
        @Override public void onBindingDied(ComponentName name) { finish(REPLY_FAILED); }
        @Override public void onNullBinding(ComponentName name) { finish(REPLY_FAILED); }

        private void finish(int code) {
            if (!done.compareAndSet(false, true)) return;
            main.removeCallbacks(timer);
            if (bound) {
                bound = false;
                try { app.unbindService(this); } catch (RuntimeException ignored) {}
            }
            callback.accept(code);
        }
    }

    interface StreamCallback {
        void onReady();
        void onLine(String line);
        void onEnded(int code);
    }

    /** Long-lived bound client for Dev Mode Tiles' filtered :snapstream key relay. */
    static final class StreamClient implements ServiceConnection {
        private final Context app;
        private final StreamCallback callback;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final Runnable startTimeout = () -> end(REPLY_TIMEOUT);
        private Messenger remote;
        private boolean bound;
        private boolean ready;
        private boolean closed;

        private final Messenger reply;

        StreamClient(Context context, StreamCallback callback) {
            this.app = context.getApplicationContext();
            this.callback = callback;
            this.reply = new Messenger(new Handler(Looper.getMainLooper(), msg -> {
                if (closed) return true;
                switch (msg.what) {
                    case REPLY_STREAM_READY:
                        ready = true;
                        main.removeCallbacks(startTimeout);
                        this.callback.onReady();
                        break;
                    case REPLY_KEY_LINE:
                        Bundle data = msg.getData();
                        String line = data == null ? null : data.getString("line");
                        if (line != null && !line.isEmpty()) this.callback.onLine(line);
                        break;
                    case REPLY_STREAM_STOPPED:
                        end(REPLY_STREAM_STOPPED);
                        break;
                    default:
                        end(msg.what);
                        break;
                }
                return true;
            }));
        }

        boolean start() {
            if (!isTrustedProvider(app)) {
                end(REPLY_DENIED);
                return false;
            }
            main.postDelayed(startTimeout, REQUEST_TIMEOUT_MS);
            try {
                bound = app.bindService(bridgeIntent(), this, Context.BIND_AUTO_CREATE);
            } catch (RuntimeException denied) {
                bound = false;
            }
            if (!bound) {
                end(REPLY_FAILED);
                return false;
            }
            return true;
        }

        boolean isReady() { return ready && !closed && remote != null; }

        boolean sendScreenshot(IntConsumer done) {
            Messenger target = remote;
            if (closed || target == null) return false;
            final AtomicBoolean finished = new AtomicBoolean();
            final Runnable timeout = () -> {
                if (finished.compareAndSet(false, true)) done.accept(REPLY_TIMEOUT);
            };
            Messenger shotReply = new Messenger(new Handler(Looper.getMainLooper(), msg -> {
                if (finished.compareAndSet(false, true)) {
                    main.removeCallbacks(timeout);
                    done.accept(msg.what);
                }
                return true;
            }));
            main.postDelayed(timeout, REQUEST_TIMEOUT_MS);
            try {
                Message msg = Message.obtain(null, MSG_SCREENSHOT);
                msg.replyTo = shotReply;
                target.send(msg);
                return true;
            } catch (RemoteException | RuntimeException failure) {
                main.removeCallbacks(timeout);
                return false;
            }
        }

        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            if (closed) return;
            remote = new Messenger(service);
            try {
                Message msg = Message.obtain(null, MSG_STREAM_START);
                msg.replyTo = reply;
                remote.send(msg);
            } catch (RemoteException | RuntimeException failure) {
                end(REPLY_FAILED);
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) { end(REPLY_FAILED); }
        @Override public void onBindingDied(ComponentName name) { end(REPLY_FAILED); }
        @Override public void onNullBinding(ComponentName name) { end(REPLY_FAILED); }

        void stop() {
            if (closed) return;
            closed = true;
            ready = false;
            main.removeCallbacksAndMessages(null);
            Messenger target = remote;
            remote = null;
            if (target != null) {
                try {
                    Message msg = Message.obtain(null, MSG_STREAM_STOP);
                    msg.replyTo = reply;
                    target.send(msg);
                } catch (RemoteException | RuntimeException ignored) {}
            }
            if (bound) {
                bound = false;
                try { app.unbindService(this); } catch (RuntimeException ignored) {}
            }
        }

        private void end(int code) {
            if (closed) return;
            closed = true;
            ready = false;
            main.removeCallbacksAndMessages(null);
            remote = null;
            if (bound) {
                bound = false;
                try { app.unbindService(this); } catch (RuntimeException ignored) {}
            }
            callback.onEnded(code);
        }
    }
}
