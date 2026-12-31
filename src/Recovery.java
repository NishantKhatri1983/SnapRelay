package local.snaprelay;

/**
 * Main-thread only. Quiet hardware is normal; only a closed or restricted stream acts.
 * Transient stream failures retry with capped exponential backoff instead of giving up.
 */
final class Recovery {
    static final int STOPPED = 0, WAITING = 1, FULL = 2, LIMITED = 3, DENIED = 4, RETRYING = 5;
    static final long HEALTHY_MS = 60000L;
    private static final long[] DELAYS = {2000L, 5000L, 15000L, 30000L, 60000L, 120000L, 300000L};

    private int generation, failures, state;
    private long started;
    private boolean enabled, running, confirmed;

    int state() { return state; }
    int failures() { return failures; }

    boolean start(boolean systemRestart, boolean requested, boolean permission) {
        stop();
        enabled = permission && (!systemRestart || requested);
        failures = 0;
        if (!permission) state = DENIED;
        else if (enabled) state = WAITING;
        return enabled;
    }

    int begin(long now) {
        if (!enabled || running) throw new IllegalStateException();
        started = now;
        confirmed = false;
        running = true;
        state = WAITING;
        return ++generation;
    }

    boolean current(int id) { return running && enabled && generation == id; }

    boolean confirm(int id) {
        if (!current(id) || confirmed) return false;
        confirmed = true;
        state = FULL;
        return true;
    }

    boolean waiting(int id) { return enabled && !running && generation == id; }

    /**
     * Backwards-compatible overload: explicit denial pauses retries; transient EOF retries
     * indefinitely with capped backoff.
     */
    long ended(int id, long now, boolean permission, boolean denied) {
        return ended(id, now, permission, denied, false);
    }

    long ended(int id, long now, boolean permission, boolean denied, boolean limited) {
        if (!current(id)) return -1;
        running = false;
        if (confirmed && now - started >= HEALTHY_MS) failures = 0;
        if (!permission || denied) {
            pause(DENIED);
            return -1;
        }
        if (limited) {
            pause(LIMITED);
            return -1;
        }
        long delay = DELAYS[Math.min(failures, DELAYS.length - 1)];
        if (failures < DELAYS.length - 1) failures++;
        state = RETRYING;
        return delay;
    }

    private void pause(int reason) {
        enabled = false;
        running = false;
        confirmed = false;
        state = reason;
        generation++;
    }

    void stop() {
        enabled = running = confirmed = false;
        state = STOPPED;
        generation++;
    }
}
