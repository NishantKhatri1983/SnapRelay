package local.snaprelay;

/** Main-thread only. Quiet hardware is normal; only a closed stream schedules work. */
final class Recovery {
    private static final long[] DELAYS = {3000, 15000, 60000};
    private int generation, failures;
    private long started;
    private boolean enabled, running, confirmed;

    boolean start(boolean systemRestart, boolean requested, boolean permission) {
        stop();
        enabled = permission && (!systemRestart || requested);
        failures = 0;
        return enabled;
    }
    int begin(long now) {
        if (!enabled || running) throw new IllegalStateException();
        started=now;
        confirmed=false;
        running=true;
        return ++generation;
    }
    boolean current(int id) { return running && enabled && generation==id; }
    boolean confirm(int id) {
        if (!current(id) || confirmed) return false;
        confirmed=true;
        return true;
    }
    boolean waiting(int id) { return enabled && !running && generation==id; }
    long ended(int id, long now, boolean permission, boolean denied) {
        if (!current(id)) return -1;
        running=false;
        if (confirmed && now-started>=120000) failures=0;
        if (!permission || denied || failures>=DELAYS.length) { stop(); return -1; }
        return DELAYS[failures++];
    }
    void stop() { enabled=running=confirmed=false; generation++; }
}
