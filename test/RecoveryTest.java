package local.snaprelay;

public final class RecoveryTest {
    private static int checks;
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Recovery check " + (checks + 1));
        checks++;
    }

    public static void main(String[] args) {
        Recovery r = new Recovery();
        check(!r.start(true, false, true)); // no restart after Stop
        check(r.state() == Recovery.STOPPED);
        check(!r.start(true, true, false)); // revoked grant
        check(r.state() == Recovery.DENIED);
        check(!r.start(false, false, false));
        check(r.start(false, false, true));
        check(r.state() == Recovery.WAITING);

        int id = r.begin(0);
        check(r.current(id));
        check(r.confirm(id));
        check(r.state() == Recovery.FULL);
        check(!r.confirm(id));
        check(r.ended(id, 500, true, false) == 2000L);
        check(r.waiting(id));
        check(r.state() == Recovery.RETRYING);
        check(r.failures() == 1);

        r.stop();
        check(!r.current(id) && !r.waiting(id));
        check(!r.confirm(id));
        check(r.state() == Recovery.STOPPED);

        check(r.start(true, true, true)); // previously requested session only
        int restored = r.begin(0);
        check(!r.current(id) && r.current(restored));
        check(r.ended(id, 800, true, false) == -1 && r.current(restored));
        check(r.ended(restored, 900, true, true) == -1 && !r.waiting(restored));
        check(r.state() == Recovery.DENIED);

        // Silent self-only restriction pauses without wasting retries.
        check(r.start(false, false, true));
        id = r.begin(0);
        check(r.ended(id, 5000, true, false, true) == -1 && !r.waiting(id));
        check(r.state() == Recovery.LIMITED);

        // Transient EOFs never give up permanently; backoff escalates and caps at 5 min.
        check(r.start(false, false, true));
        long[] expected = {2000L, 5000L, 15000L, 30000L, 60000L, 120000L, 300000L, 300000L, 300000L};
        for (long delay : expected) {
            id = r.begin(0);
            check(r.ended(id, 600000, true, false) == delay); // unconfirmed idle pipe still escalates
            check(r.waiting(id));
        }

        // Confirmed healthy session (>= 60 s) resets backoff even without a key press.
        check(r.start(false, true, true));
        id = r.begin(1000);
        check(r.ended(id, 1100, true, false) == 2000L);
        id = r.begin(3100);
        check(r.ended(id, 3200, true, false) == 5000L);
        id = r.begin(8200);
        check(r.confirm(id));
        check(r.ended(id, 8200 + Recovery.HEALTHY_MS, true, false) == 2000L);
        check(r.failures() == 1);

        // Revoked permission stops retries immediately.
        id = r.begin(100000);
        check(r.ended(id, 100100, false, false) == -1 && !r.waiting(id));
        check(r.state() == Recovery.DENIED);

        // Explicit stop cancels retries.
        check(r.start(false, false, true));
        id = r.begin(0);
        r.stop();
        check(r.ended(id, 10, true, false) == -1 && !r.waiting(id));

        // Notification reconnect replaces active reader cleanly.
        check(r.start(false, false, true));
        int old = r.begin(0);
        check(r.start(true, true, true));
        int fresh = r.begin(10);
        check(!r.confirm(old) && r.confirm(fresh));
        check(r.ended(old, 20, true, false) == -1 && r.current(fresh));
        System.out.println("PASS: " + checks + " recovery, capped backoff, access, cancellation and stale reader checks");
    }
}
