package local.snaprelay;

public final class LogProbeTest {
    private static int checks;
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("LogProbe check " + (checks + 1));
        checks++;
    }

    public static void main(String[] args) {
        // Synthetic threadtime,epoch,uid lines (no captured device content).
        check(LogProbe.parsePid("1700000000.123  1000  1234  5678 D KEYLOG_PhoneWindowManagerExtImpl: msg") == 1234);
        check(LogProbe.parsePid(" 1700000000.123456  system  42  99 I Foo : bar") == 42);
        check(LogProbe.parsePid("1700000000.000 u0_a250 9876 9876 I SnapRelay: log-probe-3") == 9876);
        check(LogProbe.parsePid("1700000000.000 root 1 1 W init: warn") == 1);
        check(LogProbe.parsePid("1700000000.000 1000 500 501 E Tag: err") == 500);
        check(LogProbe.parsePid("1700000000.000 1000 500 501 V Tag: verbose") == 500);
        check(LogProbe.parsePid("1700000000.000 1000 500 501 F Tag: fatal") == 500);
        check(LogProbe.parsePid("1700000000.000 1000 500 501 A Tag: assert") == 500);

        // Banners, errors, and malformed headers must return -1.
        check(LogProbe.parsePid("--------- beginning of main") == -1);
        check(LogProbe.parsePid("") == -1);
        check(LogProbe.parsePid(null) == -1);
        check(LogProbe.parsePid("logcat: read failure") == -1);
        check(LogProbe.parsePid("1700000000.000 1000 abc 501 D Tag: msg") == -1);
        check(LogProbe.parsePid("1700000000.000 1000 0 501 D Tag: msg") == -1);
        check(LogProbe.parsePid("1700000000.000 1000 500 501 X Tag: msg") == -1);
        check(LogProbe.parsePid("1700000000.000 1000 500") == -1);

        // Own probe matching checks PID and token.
        String token = LogProbe.probeToken(7);
        check(token.equals("log-probe-7"));
        check(LogProbe.isOwnProbe("1700000000.000 u0_a250 9876 9876 I SnapRelay: " + token, 9876, token));
        check(!LogProbe.isOwnProbe("1700000000.000 u0_a250 9876 9876 I SnapRelay: log-probe-8", 9876, token));
        check(!LogProbe.isOwnProbe("1700000000.000 u0_a999 4321 4321 I SnapRelay: " + token, 9876, token));

        // Explicit denials vs transient stream errors.
        check(LogProbe.isPermissionDenied("Permission denied"));
        check(LogProbe.isPermissionDenied("logcat: Operation not permitted"));
        check(LogProbe.isPermissionDenied("Access Denied"));
        check(!LogProbe.isPermissionDenied("read: unexpected EOF!"));
        check(LogProbe.isStreamError("read: unexpected EOF!"));
        check(LogProbe.isStreamError("Logcat read failure"));
        check(!LogProbe.isStreamError("1700000000.000 1000 500 501 D Tag: ok"));

        // Timestamp formatting for logcat -T.
        String since = LogProbe.formatSince(1700000000123L);
        check(since.matches("\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}"));

        System.out.println("PASS: " + checks + " log probe, PID parser, denial and error checks");
    }
}
