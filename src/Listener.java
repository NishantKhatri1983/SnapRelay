package local.snaprelay;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.content.pm.PackageManager;
import android.os.*;
import java.io.*;

public final class Listener extends Service {
    static boolean active;
    static String status = "Stopped", result = "No gestures yet";
    static int background, matches, markers;
    private final Handler main = new Handler(Looper.getMainLooper());
    static final String WANTED="listeningRequested";
    private final Recovery recovery=new Recovery();
    private volatile Reader reader;
    private boolean closing;
    private boolean paused;
    private boolean granted() {
        return checkSelfPermission(android.Manifest.permission.READ_LOGS)==PackageManager.PERMISSION_GRANTED;
    }
    private KeyStream keys;
    private long pendingSearch;
    private long pendingCapture;
    void watchCapture(long id) {
        pendingCapture=id;
        main.postDelayed(() -> {
            if (!closing && pendingCapture==id && ShotActivity.lastRequested!=id) {
                result="Capture dialog didn't open · check direct access";
            }
        },3000);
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
        String action=intent==null ? null : intent.getAction();
        boolean wanted=Actions.prefs(this).getBoolean(WANTED,false);
        boolean reconnect="RECONNECT".equals(action);
        boolean restored=intent==null || (flags & START_FLAG_RETRY)!=0;
        NotificationManager nm=getSystemService(NotificationManager.class);
        if ("STOP".equals(action)) {
            Actions.prefs(this).edit().putBoolean(WANTED,false).commit();
            closeReader();
            nm.cancel(202);
            result="Stopped by you";
            stopSelf();
            return START_NOT_STICKY;
        }
        if (active && !reconnect) return START_STICKY;
        if (!recovery.start(restored || reconnect,wanted,granted())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!wanted) Actions.prefs(this).edit().putBoolean(WANTED,true).commit();
        closing=paused=false;
        active = true;
        status = restored ? "Android restarted the listener" : "Waiting for a key press";
        result = "If unresponsive, tap Reconnect";
        background = matches = markers = 0;
        nm.createNotificationChannel(new NotificationChannel("listen","Listening session",NotificationManager.IMPORTANCE_LOW));
        nm.cancel(202);
        startForeground(200, notification(),ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        beginReader();
        return START_STICKY;
    }
    private void beginReader() {
        main.removeCallbacksAndMessages(null);
        pendingSearch=pendingCapture=0;
        Reader old=reader;
        reader=null;
        if (old!=null) old.cancel();
        keys = new KeyStream(this::onGesture);
        Reader next=new Reader(recovery.begin(SystemClock.elapsedRealtime()));
        reader=next;
        new Thread(next,"snap-events").start();
    }
    private void closeReader() {
        recovery.stop();
        closing=true;
        active=false;
        main.removeCallbacksAndMessages(null);
        Reader old=reader;
        reader=null;
        if (old!=null) old.cancel();
    }
    private PendingIntent reconnectIntent() {
        return PendingIntent.getActivity(this,2,new Intent(this,ReconnectActivity.class),PendingIntent.FLAG_IMMUTABLE);
    }
    private Notification notification() {
        int f = PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),f);
        PendingIntent stop = PendingIntent.getService(this,0,new Intent(this,Listener.class).setAction("STOP"),f);
        return new Notification.Builder(this,"listen").setSmallIcon(android.R.drawable.ic_menu_preferences)
            .setContentTitle("Snap Relay · "+status).setContentText(result).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"Reconnect",reconnectIntent()).build())
            .addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build();
    }
    private void ended(int id,boolean denied) {
        if (!recovery.current(id)) return;
        reader=null;
        main.removeCallbacksAndMessages(null);
        NotificationManager nm=getSystemService(NotificationManager.class);
        long wait=recovery.ended(id,SystemClock.elapsedRealtime(),granted(),denied);
        if (wait<0) {
            paused=true;
            status="Listening paused";
            result=granted() ? "Tap to reconnect and check log access" : "Log permission missing · open setup";
            closeReader();
            nm.notify(202,new Notification.Builder(this,"listen").setSmallIcon(android.R.drawable.ic_menu_preferences)
                .setContentTitle("Snap Relay · "+status).setContentText(result).setContentIntent(reconnectIntent())
                .setAutoCancel(true).setOnlyAlertOnce(true).build());
            stopSelf();
            return;
        }
        status="Reader interrupted";
        result="Retry in "+(wait/1000)+" s · or tap Reconnect";
        nm.notify(200,notification());
        main.postDelayed(()->{
            if (!recovery.waiting(id)) return;
            status="Retrying · waiting for a press";
            result="If unresponsive, tap Reconnect";
            nm.notify(200,notification());
            beginReader();
        },wait);
    }
    private final class Reader implements Runnable {
        final int id;
        volatile java.lang.Process process;
        Reader(int id) { this.id=id; }
        void cancel() { java.lang.Process p=process; if (p!=null) p.destroy(); }
        @Override public void run() {
            boolean denied=false;
            try { denied=readStream(); }
            catch (SecurityException e) { denied=true; }
            catch (IOException | RuntimeException ignored) { /* retry transient failures */ }
            finally {
                cancel();
                final boolean refused=denied;
                main.post(() -> ended(id,refused));
            }
        }
        private boolean readStream() throws IOException {
            // The filter runs inside logcat. No general log buffer is copied into Java or written to disk.
            ProcessBuilder pb = new ProcessBuilder("/system/bin/logcat", "-b", "main", "-b", "system",
                "-v", "threadtime,epoch,uid", "--uid=1000", "-T", "1", "-e",
                "KEYCODE_ACTION_BUTTON_CLICK|should not notify undefined keys in restrict listen mode",
                "-s", "KEYLOG_PhoneWindowManagerExtImpl:V", "PhoneWindowManagerExtImpl:V", "KEYLOG_OplusKeyEventUtil:V");
            long start = System.currentTimeMillis();
            java.lang.Process p = pb.redirectErrorStream(true).start();
            process=p;
            if (reader!=this) return false;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String line; reader==this && (line=in.readLine())!=null;) {
                    String s = line;
                    if (s.contains("Permission denied") || s.contains("not permitted") || s.contains("access denied")) {
                        return true;
                    }
                    if (s.contains("restrict listen mode")) {
                        main.post(() -> { if (recovery.current(id)) markers++; });
                    } else if (s.contains(KeyStream.KEY)) {
                        main.post(() -> { if (recovery.current(id)) event(s,start,id); });
                    }
                }
            }
            return false;
        }
    }
    private void event(String s,long start,int id) {
        matches++;
        int before = keys.edges;
        keys.accept(s,System.currentTimeMillis(),start);
        if (keys.edges != before) {
            status = keys.releases+" releases · "+background+" background gestures";
            if (recovery.confirm(id)) {
                result="Key signal received";
                getSystemService(NotificationManager.class).notify(200,notification());
            }
            schedule();
        }
    }
    private void schedule() {
        main.removeCallbacks(clock);
        if (keys.deadline() >= 0) main.postDelayed(clock,Math.max(1,keys.deadline()-System.currentTimeMillis()+15));
    }
    private void onGesture(int g) {
        pendingSearch = pendingCapture = 0;
        if (!MainActivity.visible) background++;
        status = keys.releases+" releases · "+background+" background gestures";
        String outcome;
        try { outcome = Actions.run(this, Actions.choice(this,g)); }
        catch (RuntimeException e) { outcome = e.getClass().getSimpleName(); }
        result = Actions.GESTURES[g]+" · "+outcome;
        getSystemService(NotificationManager.class).notify(200,notification());
    }
    @Override public void onDestroy() {
        closeReader();
        if (!paused) status = "Stopped";
        getSystemService(NotificationManager.class).cancel(201);
        super.onDestroy();
    }
}
