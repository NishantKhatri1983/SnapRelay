package local.snaprelay;

/** Durations are in elapsed realtime, not the wall clock. */
final class TorchTiming {
    static final int DEFAULT = 15, MAX = 60;
    static int seconds(int n) { return Math.max(0, Math.min(n, MAX)); }
    static int level(int n, int max) { return Math.max(1, Math.min(n, max)); }
    private long deadline;
    void start(long now, int seconds) { deadline = now + seconds(seconds)*1000L; }
    long remaining(long now) { return Math.max(0,deadline-now); }
    int displaySeconds(long now) { return (int)((remaining(now)+999)/1000); }
}
