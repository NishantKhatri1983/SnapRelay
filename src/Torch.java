package local.snaprelay;

import android.content.Context;
import android.hardware.camera2.*;
import android.os.*;

/** One main-thread owner for both physical key presses and the in-app preview. */
final class Torch extends CameraManager.TorchCallback {
    static final String SECONDS="torchSeconds", LEVEL="torchLevel";
    static final class Hardware {
        final String id;
        final int max, normal;
        Hardware(String id, Integer max, Integer normal) {
            this.id=id;
            this.max=max==null ? 1 : Math.max(1,max);
            this.normal=TorchTiming.level(normal==null ? 1 : normal,this.max);
        }
        int selected(Context c) { return TorchTiming.level(Actions.prefs(c).getInt(LEVEL,normal),max); }
    }
    static int seconds(Context c) {
        return TorchTiming.seconds(Actions.prefs(c).getInt(SECONDS,TorchTiming.DEFAULT));
    }
    private static Hardware cached;
    static Hardware hardware(Context c) {
        if (cached != null) return cached;
        CameraManager mgr=c.getSystemService(CameraManager.class);
        try {
            for (String id:mgr.getCameraIdList()) {
                CameraCharacteristics info=mgr.getCameraCharacteristics(id);
                if (Boolean.TRUE.equals(info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)) &&
                        Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(info.get(CameraCharacteristics.LENS_FACING))) {
                    cached=new Hardware(id,info.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL),
                            info.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL));
                    return cached;
                }
            }
        } catch (CameraAccessException | RuntimeException ignored) {}
        return null;
    }

    private static Torch current;
    private final Context app;
    private final CameraManager manager;
    private final Hardware hardware;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final TorchTiming timer=new TorchTiming();
    private PowerManager.WakeLock lock;
    private boolean waiting=true, owned;
    private int retries;

    static int remaining() {
        return current==null || !current.owned ? 0 : current.timer.displaySeconds(SystemClock.elapsedRealtime());
    }
    static void stop() { if (current!=null) current.switchOff(); }
    static String toggle(Context c, int level, int duration) {
        if (current!=null) { stop(); return "Flashlight off requested"; }
        if (duration==0) return "Flashlight disabled · 0 s";
        Hardware hw=hardware(c);
        if (hw==null) return "Flashlight unavailable";
        Torch session=new Torch(c,hw,TorchTiming.level(level,hw.max),TorchTiming.seconds(duration));
        current=session;
        try {
            session.manager.registerTorchCallback(session,session.handler);
            session.handler.postDelayed(()->{
                if (current==session && session.waiting) session.fail("Flashlight did not respond");
            },1500);
        } catch (RuntimeException ex) { session.fail("Flashlight unavailable"); return "Flashlight unavailable"; }
        return "Flashlight toggle requested";
    }
    static String toggle(Context c) {
        Hardware hw=hardware(c);
        return toggle(c, hw==null ? 1 : hw.selected(c), seconds(c));
    }
    private final int targetLevel, targetSeconds;
    private Torch(Context c,Hardware hw,int level,int duration) {
        app=c; hardware=hw; manager=c.getSystemService(CameraManager.class);
        targetLevel=level; targetSeconds=duration;
    }
    @Override public void onTorchModeChanged(String id, boolean on) {
        if (current!=this || !hardware.id.equals(id)) return;
        if (!waiting) {
            // Quick Settings or another app switched off our light. Never let this
            // session's delayed callback switch off a later, unrelated activation.
            if (!on) clear();
            return;
        }
        waiting=false;
        int duration=targetSeconds;
        if (duration==0) { clear(); return; }
        try {
            if (on) { manager.setTorchMode(id,false); clear(); return; }
            lock=app.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"SnapRelay:TorchTimer");
            lock.acquire(duration*1000L+5000);
            if (hardware.max>1) manager.turnOnTorchWithStrengthLevel(id,targetLevel);
            else manager.setTorchMode(id,true);
            owned=true;
            timer.start(SystemClock.elapsedRealtime(),duration);
            handler.postDelayed(this::expire,duration*1000L);
        } catch (CameraAccessException | RuntimeException ex) { fail("Flashlight unavailable: "+ex.getClass().getSimpleName()); }
    }
    @Override public void onTorchModeUnavailable(String id) {
        if (current!=this || !hardware.id.equals(id)) return;
        if (waiting) fail("Flashlight busy"); else clear();
    }
    private void expire() {
        if (current!=this) return;
        long ms=timer.remaining(SystemClock.elapsedRealtime());
        if (ms>0) handler.postDelayed(this::expire,ms); else switchOff();
    }
    private void switchOff() {
        if (current!=this) return;
        handler.removeCallbacksAndMessages(null);
        if (owned) try { manager.setTorchMode(hardware.id,false); }
        catch (CameraAccessException | RuntimeException ex) {
            if (++retries<=3) { handler.postDelayed(this::switchOff,300); return; }
            Actions.say(app,"Check flashlight in Quick Settings · couldn't switch it off");
        }
        clear();
    }
    private void fail(String reason) { clear(); Actions.say(app,reason); }
    private void clear() {
        if (current!=this) return;
        current=null;
        handler.removeCallbacksAndMessages(null);
        if (lock!=null && lock.isHeld()) lock.release();
        manager.unregisterTorchCallback(this);
    }
}
