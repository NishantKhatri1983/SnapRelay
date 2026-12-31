package local.snaprelay;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;

public class MainActivity extends Activity {
    private static final int INK = 0xff123832, SUB = 0xff45655d, GREEN = 0xff0d6c50, PALE = 0xffdef3e7;
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout page;
    private TextView status, detail, counts, bridgeState, torchState;
    private Button toggle, reconnect, useLocal, bridgeToggle, bridgeOpen, access, battery;

    // Last state pushed from the headless :listen process (zero polling while idle).
    private boolean listenerActive;
    private String listenerStatus = "Stopped", listenerResult = "No gestures yet", listenerMode = "Off";
    private int listenerAccess = Recovery.STOPPED, listenerMatches, torchLeft;

    private Messenger serviceMessenger;
    private boolean bound;
    private final Messenger uiMessenger = new Messenger(new Handler(Looper.getMainLooper(), msg -> {
        if (msg.what == Listener.MSG_STATE) {
            Bundle b = msg.getData();
            if (b != null) {
                listenerActive = b.getBoolean("active");
                listenerStatus = b.getString("status", "Stopped");
                listenerResult = b.getString("result", "No gestures yet");
                listenerMode = b.getString("mode", "Off");
                listenerAccess = b.getInt("access", Recovery.STOPPED);
                listenerMatches = b.getInt("matches", 0);
                torchLeft = Math.max(b.getInt("torch", 0), Torch.remaining());
                renderState();
                scheduleTorchTick();
            }
        }
        return true;
    }));

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            serviceMessenger = new Messenger(service);
            sendToListener(Listener.MSG_SUBSCRIBE, null);
            pushPrefsToListener();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            serviceMessenger = null;
            listenerActive = false;
            listenerMode = "Off";
            listenerAccess = Recovery.STOPPED;
            renderState();
        }
    };

    private final Runnable torchTick = new Runnable() {
        @Override public void run() {
            int local = Torch.remaining();
            if (torchLeft > 0) torchLeft--;
            int shown = Math.max(torchLeft, local);
            torchState.setText(shown > 0 ? "Off in " + shown + " s" : "");
            if (shown > 0) h.postDelayed(this, 1000);
        }
    };

    private void scheduleTorchTick() {
        h.removeCallbacks(torchTick);
        int shown = Math.max(torchLeft, Torch.remaining());
        torchState.setText(shown > 0 ? "Off in " + shown + " s" : "");
        if (shown > 0) h.postDelayed(torchTick, 1000);
    }

    private void sendToListener(int what, Bundle data) {
        Messenger target = serviceMessenger;
        if (target == null) return;
        Message m = Message.obtain(null, what);
        m.replyTo = uiMessenger;
        if (data != null) m.setData(data);
        try {
            target.send(m);
        } catch (RemoteException | RuntimeException ignored) {
            serviceMessenger = null;
        }
    }

    private void pushPrefsToListener() {
        SharedPreferences p = Actions.prefs(this);
        Bundle b = new Bundle(6);
        b.putInt("g0", p.getInt("g0", Actions.defaultChoice(0)));
        b.putInt("g1", p.getInt("g1", Actions.defaultChoice(1)));
        b.putInt("g2", p.getInt("g2", Actions.defaultChoice(2)));
        b.putInt(Torch.LEVEL, p.getInt(Torch.LEVEL, 2));
        b.putInt(Torch.SECONDS, Torch.seconds(this));
        b.putBoolean(DevModeBridge.PREF_USE_BRIDGE, DevModeBridge.useBridge(this));
        sendToListener(Listener.MSG_RELOAD_PREFS, b);
    }

    private int dp(int x) { return Math.round(getResources().getDisplayMetrics().density * x); }
    private GradientDrawable bg(int color, int radius) {
        GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(radius)); g.setColor(color); return g;
    }
    private LinearLayout box(LinearLayout parent, boolean row, int color) {
        LinearLayout b = new LinearLayout(this); b.setOrientation(row ? 0 : 1); b.setGravity(Gravity.CENTER_VERTICAL);
        b.setBackground(bg(color, 20)); b.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.topMargin = dp(10); parent.addView(b, p); return b;
    }
    private TextView text(LinearLayout parent, String content, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(content); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD); t.setPadding(0, dp(4), 0, dp(4)); parent.addView(t); return t;
    }
    private Button button(LinearLayout parent, String title, boolean primary) {
        Button b = new Button(this); b.setAllCaps(false); b.setText(title); b.setTextSize(15);
        b.setTextColor(primary ? Color.WHITE : GREEN); b.setBackground(bg(primary ? GREEN : PALE, 24));
        b.setMinHeight(dp(48)); b.setMinWidth(dp(68)); b.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(primary ? -1 : -2, -2); p.topMargin = dp(6); parent.addView(b, p); return b;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView root = new ScrollView(this); root.setBackgroundColor(0xfff3f6f2);
        root.setOnApplyWindowInsetsListener((v, w) -> {
            Insets s = w.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(s.left, s.top, s.right, s.bottom); return w;
        });
        page = new LinearLayout(this); page.setOrientation(1); page.setPadding(dp(20), dp(18), dp(20), dp(32));
        root.addView(page); setContentView(root);
        text(page, "OPPO   /   SNAP KEY", 12, GREEN, true);
        text(page, "Snap Relay", 34, INK, true);
        LinearLayout panel = box(page, false, INK);
        status = text(panel, "", 18, 0xffb4f7ce, true); detail = text(panel, "", 15, Color.WHITE, false);
        counts = text(panel, "", 13, 0xffc6d9d3, false);
        toggle = button(page, "Start listening", true);
        toggle.setOnClickListener(v -> {
            if (listenerActive) {
                startService(new Intent(this, Listener.class).setAction("STOP"));
                listenerActive = false;
                listenerStatus = "Stopped";
                listenerResult = "Stopped by you";
                listenerMode = "Off";
                listenerAccess = Recovery.STOPPED;
                renderState();
            } else if (!canListen()) setup();
            else if (!grant(Manifest.permission.POST_NOTIFICATIONS)) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 10);
            else start("START");
        });
        reconnect = button(page, "Reconnect now", false);
        reconnect.setVisibility(View.GONE);
        reconnect.setOnClickListener(v -> {
            if (!canListen()) setup();
            else if (!grant(Manifest.permission.POST_NOTIFICATIONS)) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 10);
            else start("FORCE_RECONNECT");
        });
        useLocal = button(page, "Switch to local logcat", false);
        useLocal.setVisibility(View.GONE);
        useLocal.setOnClickListener(v -> {
            if (!grant(Manifest.permission.READ_LOGS)) setup();
            else if (!grant(Manifest.permission.POST_NOTIFICATIONS)) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 10);
            else start("LOCAL");
        });
        text(page, "Listener runs in a tiny headless process (zero GPU memory). Uses Dev Mode Tiles on Wi-Fi or local READ_LOGS as fallback. Stop ends all retries.", 14, SUB, false);
        LinearLayout bridgeCard = box(page, false, PALE);
        text(bridgeCard, "Dev Mode Tiles bridge", 17, INK, true);
        bridgeState = text(bridgeCard, "", 14, INK, false);
        bridgeToggle = button(bridgeCard, "Use Dev Mode Tiles", false);
        bridgeToggle.setBackground(bg(Color.WHITE, 24));
        bridgeToggle.setOnClickListener(v -> {
            boolean next = !DevModeBridge.useBridge(this);
            DevModeBridge.setUseBridge(this, next);
            renderBridge();
            pushPrefsToListener();
            if (listenerActive) start(next ? "FORCE_RECONNECT" : "LOCAL");
        });
        bridgeOpen = button(bridgeCard, "Open Dev Mode Tiles → App bridge", false);
        bridgeOpen.setBackground(bg(Color.WHITE, 24));
        bridgeOpen.setOnClickListener(v -> {
            Intent launch = getPackageManager().getLaunchIntentForPackage(DevModeBridge.PROVIDER_PKG);
            if (launch != null) startActivity(launch);
            else Actions.say(this, "Dev Mode Tiles not installed");
        });
        text(page, "\nGestures", 21, INK, true);
        for (int n = 0; n < 3; n++) mapping(n);
        text(page, "Single waits 350 ms. Hold for 650 ms, then release. Only the flashlight can run while locked.", 14, SUB, false);
        flashlightSettings();
        LinearLayout info = box(page, false, PALE);
        text(info, "Direct search & screenshots", 17, INK, true);
        text(info, "With Dev Mode Tiles enabled, Screenshot triggers a native ColorOS capture with no consent dialog. Otherwise Android asks for approval each time. Display over other apps lets Snap Relay open search directly.", 14, INK, false);
        access = button(info, "Direct access", false);
        access.setBackground(bg(Color.WHITE, 24));
        access.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); }
            catch (RuntimeException e) { Actions.say(this, "Open Special app access → Display over other apps → Snap Relay"); }
        });
        LinearLayout bgCard = box(page, false, Color.WHITE);
        text(bgCard, "Background reliability", 17, INK, true);
        text(bgCard, "ColorOS may kill listeners that aren’t exempt from battery optimization. Allow background activity and lock Snap Relay in Recents to prevent drops.", 14, SUB, false);
        battery = button(bgCard, "Check battery setting", false);
        battery.setOnClickListener(v -> {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (RuntimeException e) {
                try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
                catch (RuntimeException ignored) { Actions.say(this, "Open App info → Battery usage → Allow background activity"); }
            }
        });
        text(page, "Native screenshots & side popup", 17, INK, true);
        text(page, "Recommended (no side popup): set ColorOS Snap Key to Nothing, keep Single on Flashlight, Double on Circle to Search, and Hold on Screenshot (via Dev Mode Tiles) or Do nothing (use 3-finger swipe).", 14, SUB, false);
        text(page, "No accessibility service. Log access is broad; only filtered key events are processed. No log history is saved.", 14, SUB, false);
        button(page, "Setup & privacy", false).setOnClickListener(v -> setup());
    }

    private void flashlightSettings() {
        LinearLayout card = box(page, false, Color.WHITE);
        LinearLayout title = new LinearLayout(this); title.setGravity(Gravity.CENTER_VERTICAL); card.addView(title, new LinearLayout.LayoutParams(-1, -2));
        TextView heading = text(title, "Flashlight", 21, INK, true);
        heading.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        torchState = text(title, "", 15, GREEN, true);
        Torch.Hardware hw = Torch.hardware(this);
        if (hw != null && hw.max > 1) {
            slider(card, "Brightness", Torch.LEVEL, 1, hw.max, hw.selected(this));
        } else text(card, hw == null ? "Flashlight currently unavailable" : "Fixed brightness on this device", 14, SUB, false);
        slider(card, "Auto-off", Torch.SECONDS, 0, TorchTiming.MAX, Torch.seconds(this));
        text(card, "0 s disables the light. Press again to switch it off early. Changes apply on the next use.", 14, SUB, false);
    }

    private void slider(LinearLayout card, String title, String key, int min, int max, int initial) {
        boolean seconds = Torch.SECONDS.equals(key);
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        TextView label = text(header, title, 16, INK, true);
        label.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = text(header, "", 16, GREEN, true);
        LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        Button minus = button(row, "−", false); minus.setContentDescription("Decrease " + title);
        SeekBar bar = new SeekBar(this); bar.setMax(max - min); bar.setProgress(initial - min);
        bar.setContentDescription(title); bar.setKeyProgressIncrement(1);
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(GREEN));
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(GREEN));
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(48), 1));
        Button plus = button(row, "+", false); plus.setContentDescription("Increase " + title);
        for (Button b : new Button[]{minus, plus}) {
            b.setTextSize(21); b.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
        Runnable render = () -> {
            int n = bar.getProgress() + min;
            String caption = seconds ? (n == 0 ? "0 s · Disabled" : n + " s") : "Level " + n + " of " + max;
            value.setText(caption); bar.setStateDescription(caption);
            minus.setEnabled(n > min); plus.setEnabled(n < max);
            minus.setAlpha(n > min ? 1f : 0.4f); plus.setAlpha(n < max ? 1f : 0.4f);
        };
        render.run();
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
            public void onProgressChanged(SeekBar b, int progress, boolean user) {
                Actions.prefs(MainActivity.this).edit().putInt(key, min + progress).apply();
                if (seconds && progress == 0) {
                    Torch.stop();
                    sendToListener(Listener.MSG_STOP_TORCH, null);
                }
                pushPrefsToListener();
                render.run();
            }
        });
        minus.setOnClickListener(v -> bar.incrementProgressBy(-1));
        plus.setOnClickListener(v -> bar.incrementProgressBy(1));
    }

    private void mapping(int n) {
        LinearLayout b = box(page, true, Color.WHITE), col = new LinearLayout(this); col.setOrientation(1);
        b.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        text(col, Actions.GESTURES[n] + "  ›", 14, SUB, false);
        TextView label = text(col, Actions.LABELS[Actions.choice(this, n)], 18, INK, true);
        col.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle(Actions.GESTURES[n])
                .setSingleChoiceItems(Actions.LABELS, Actions.choice(this, n), (d, what) -> {
                    Actions.prefs(this).edit().putInt("g" + n, what).apply();
                    label.setText(Actions.LABELS[what]);
                    pushPrefsToListener();
                    d.dismiss();
                }).setNegativeButton("Cancel", null).show());
        Button tryIt = button(b, "Try", false); tryIt.setContentDescription("Try " + Actions.GESTURES[n]);
        tryIt.setOnClickListener(v -> {
            int a = Actions.choice(this, n);
            if (a == 0 && serviceMessenger != null) {
                sendToListener(Listener.MSG_TRY_TORCH, null);
                h.postDelayed(this::scheduleTorchTick, 250);
                return;
            }
            String out = Actions.run(this, a);
            if (a == 0) scheduleTorchTick();
            if (a == 3 || out.startsWith("No ") || out.contains("unavailable")) Actions.say(this, out);
        });
    }

    private void setup() {
        new AlertDialog.Builder(this).setTitle("Start a listening session")
                .setMessage("1. For no right-side popup, choose Nothing in ColorOS Snap Key settings.\n\n2. Enable Snap Relay key detection and Native screenshot in Dev Mode Tiles → App bridge (Wi-Fi), or grant READ_LOGS once via ADB:\n\nadb shell pm grant local.snaprelay android.permission.READ_LOGS\n\n3. Tap Start listening. Stop ends all retries. Uninstalling removes preferences.")
                .setPositiveButton("Close", null).show();
    }

    private boolean grant(String p) { return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }
    private boolean canListen() {
        return grant(Manifest.permission.READ_LOGS)
                || (DevModeBridge.useBridge(this) && DevModeBridge.isTrustedProvider(this));
    }

    private void renderBridge() {
        boolean trusted = DevModeBridge.isTrustedProvider(this);
        boolean enabled = DevModeBridge.useBridge(this);
        if (!trusted) {
            bridgeState.setText("Not installed or signer mismatch. Using local READ_LOGS only.");
            bridgeToggle.setVisibility(View.GONE);
            bridgeOpen.setVisibility(View.GONE);
        } else {
            bridgeState.setText(enabled
                    ? "Verified & enabled. Allow Snap Relay key detection and native screenshot inside Dev Mode Tiles → App bridge."
                    : "Installed & verified, currently turned off.");
            bridgeToggle.setVisibility(View.VISIBLE);
            bridgeToggle.setText(enabled ? "Bridge: ON · Tap to turn off" : "Bridge: OFF · Tap to turn on");
            bridgeOpen.setVisibility(View.VISIBLE);
        }
    }

    private void renderState() {
        boolean allowed = canListen();
        status.setText(allowed ? listenerStatus : "Setup needed");
        detail.setText(allowed ? listenerResult : "Grant READ_LOGS or install Dev Mode Tiles.");
        counts.setText("Mode: " + listenerMode + "  •  Access: " + Listener.accessLabel(listenerAccess) + "  •  Records: " + listenerMatches);
        toggle.setText(listenerActive ? "Stop listening" : allowed ? "Start listening" : "View setup");
        reconnect.setVisibility(allowed && listenerActive ? View.VISIBLE : View.GONE);
        useLocal.setVisibility(grant(Manifest.permission.READ_LOGS) && listenerActive
                && "Dev Mode Tiles".equals(listenerMode) ? View.VISIBLE : View.GONE);
    }

    private void start(String action) {
        try {
            startForegroundService(new Intent(this, Listener.class).setAction(action));
            bindListener();
        } catch (RuntimeException e) {
            Actions.say(this, "Start blocked: " + e.getClass().getSimpleName());
        }
    }

    private void bindListener() {
        if (bound) return;
        try {
            // flags=0: attach only when :listen is running; never keep an unwanted service alive.
            bound = bindService(new Intent(this, Listener.class), conn, 0);
        } catch (RuntimeException ignored) {
            bound = false;
        }
    }

    private void unbindListener() {
        if (serviceMessenger != null) {
            sendToListener(Listener.MSG_UNSUBSCRIBE, null);
            serviceMessenger = null;
        }
        if (bound) {
            bound = false;
            try { unbindService(conn); } catch (RuntimeException ignored) {}
        }
    }

    @Override public void onRequestPermissionsResult(int id, String[] perms, int[] results) {
        super.onRequestPermissionsResult(id, perms, results);
        if (id == 10 && grant(Manifest.permission.POST_NOTIFICATIONS)) start("START");
        else Actions.say(this, "Turn on notifications to see and stop the session.");
    }

    @Override public void onResume() {
        super.onResume();
        access.setText(Settings.canDrawOverlays(this) ? "Access allowed · Manage" : "Access off · Open settings");
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        battery.setText(exempt ? "Battery unrestricted · Manage" : "Battery restricted · Open settings");
        renderBridge();
        renderState();
        bindListener();
        if (WantedFlag.get(this) && canListen() && grant(Manifest.permission.POST_NOTIFICATIONS)) {
            h.postDelayed(ensureStarted, 250);
        }
        scheduleTorchTick();
    }

    private final Runnable ensureStarted = () -> {
        if (!isFinishing() && serviceMessenger == null && !listenerActive
                && WantedFlag.get(this) && canListen() && grant(Manifest.permission.POST_NOTIFICATIONS)) {
            start("RECONNECT");
        }
    };

    @Override public void onPause() {
        h.removeCallbacks(ensureStarted);
        h.removeCallbacks(torchTick);
        unbindListener();
        super.onPause();
    }
}
