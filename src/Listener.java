package local.snaprelay;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import java.io.*;
import java.util.concurrent.atomic.AtomicReference;

public final class Listener extends Service {
    static boolean active;
    static String status = "Stopped", result = "No gestures yet";
    static int background, matches, markers;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<java.lang.Process> process = new AtomicReference<>();
    private volatile boolean closing;
    private KeyStream keys;
    private long pendingSearch;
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
        if (intent == null || "STOP".equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (active) return START_NOT_STICKY;
        active = true;
        status = "Waiting for a system key event";
        result = "No gestures yet";
        background = matches = markers = 0;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("listen","Listening session",NotificationManager.IMPORTANCE_LOW));
        startForeground(200, notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        keys = new KeyStream(this::onGesture);
        new Thread(this::read,"snap-events").start();
        return START_NOT_STICKY;
    }
    private Notification notification() {
        int f = PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),f);
        PendingIntent stop = PendingIntent.getService(this,0,new Intent(this,Listener.class).setAction("STOP"),f);
        return new Notification.Builder(this,"listen").setSmallIcon(android.R.drawable.ic_menu_preferences)
            .setContentTitle("Snap Relay · "+status).setContentText(result).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true).addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build();
    }
    private void read() {
        try {
            // The filter runs inside logcat. No general log buffer is copied into Java or written to disk.
            ProcessBuilder pb = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "system",
                "-v", "threadtime,epoch,uid", "--uid=1000", "-T", "1", "-e",
                "KEYCODE_ACTION_BUTTON_CLICK|should not notify undefined keys in restrict listen mode",
                "-s", "KEYLOG_PhoneWindowManagerExtImpl:V", "PhoneWindowManagerExtImpl:V", "KEYLOG_OplusKeyEventUtil:V");
            long start = System.currentTimeMillis();
            java.lang.Process p = pb.redirectErrorStream(true).start();
            process.set(p);
            if (closing) { p.destroy(); return; }
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String line; !closing && (line=in.readLine())!=null;) {
                    String s = line;
                    if (s.contains("restrict listen mode")) {
                        main.post(() -> { if (!closing) markers++; });
                    } else if (s.contains(KeyStream.KEY)) {
                        main.post(() -> { if (!closing) event(s,start); });
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
        } finally {
            java.lang.Process p = process.getAndSet(null);
            if (p != null) p.destroy();
            main.post(() -> { if (!closing) { result="Log stream ended. Restart with the app open."; stopSelf(); } });
        }
    }
    private void event(String s,long start) {
        matches++;
        int before = keys.edges;
        keys.accept(s,System.currentTimeMillis(),start);
        if (keys.edges != before) {
            status = keys.releases+" releases · "+background+" background gestures";
            schedule();
        }
    }
    private void schedule() {
        main.removeCallbacks(clock);
        if (keys.deadline() >= 0) main.postDelayed(clock,Math.max(1,keys.deadline()-System.currentTimeMillis()+15));
    }
    private void onGesture(int g) {
        pendingSearch = 0;
        if (!MainActivity.visible) background++;
        status = keys.releases+" releases · "+background+" background gestures";
        String outcome;
        try { outcome = Actions.run(this, Actions.choice(this,g)); }
        catch (RuntimeException e) { outcome = e.getClass().getSimpleName(); }
        result = Actions.GESTURES[g]+" · "+outcome;
        getSystemService(NotificationManager.class).notify(200,notification());
    }
    @Override public void onDestroy() {
        closing = true;
        active = false;
        status = "Stopped";
        main.removeCallbacksAndMessages(null);
        java.lang.Process p = process.getAndSet(null);
        if (p!=null) p.destroy();
        getSystemService(NotificationManager.class).cancel(201);
        super.onDestroy();
    }
}
