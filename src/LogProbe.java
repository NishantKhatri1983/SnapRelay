package local.snaprelay;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Pure-Java helpers for verifying log access without retaining other apps' log text. */
final class LogProbe {
    static final int PROBE_DENY_COUNT = 3;
    static final long PROBE_INTERVAL_MS = 1500;
    static final int PROBE_MAX_ATTEMPTS = 40;
    static final String TAG = "SnapRelay";

    private LogProbe() {}

    /**
     * Parses only the PID column from a {@code logcat -v threadtime,epoch,uid} line:
     * {@code <timestamp> <uid> <pid> <tid> <V|D|I|W|E|A|F> <tag>...}.
     * Returns {@code -1} for banners, error lines, or malformed rows.
     */
    static int parsePid(String line) {
        if (line == null || line.isEmpty()) return -1;
        int len = line.length();
        int i = 0;
        // Field 0: timestamp (must start with a digit, skips "--------- beginning of ...")
        while (i < len && line.charAt(i) <= ' ') i++;
        if (i >= len || line.charAt(i) < '0' || line.charAt(i) > '9') return -1;
        while (i < len && line.charAt(i) > ' ') i++;
        // Field 1: uid
        while (i < len && line.charAt(i) <= ' ') i++;
        if (i >= len) return -1;
        while (i < len && line.charAt(i) > ' ') i++;
        // Field 2: pid (digits only)
        while (i < len && line.charAt(i) <= ' ') i++;
        int pidStart = i;
        int pid = 0;
        while (i < len && line.charAt(i) > ' ') {
            char c = line.charAt(i);
            if (c < '0' || c > '9') return -1;
            pid = pid * 10 + (c - '0');
            if (pid > 100000000) return -1;
            i++;
        }
        if (i == pidStart || pid <= 0) return -1;
        // Field 3: tid (digits only)
        while (i < len && line.charAt(i) <= ' ') i++;
        int tidStart = i;
        while (i < len && line.charAt(i) > ' ') {
            char c = line.charAt(i);
            if (c < '0' || c > '9') return -1;
            i++;
        }
        if (i == tidStart) return -1;
        // Field 4: single priority letter [VDIWEAF]
        while (i < len && line.charAt(i) <= ' ') i++;
        if (i >= len) return -1;
        char level = line.charAt(i);
        if (level != 'V' && level != 'D' && level != 'I' && level != 'W'
                && level != 'E' && level != 'A' && level != 'F') return -1;
        if (i + 1 < len && line.charAt(i + 1) > ' ') return -1;
        return pid;
    }

    static String probeToken(int generation) {
        return "log-probe-" + generation;
    }

    static boolean isOwnProbe(String line, int myPid, String token) {
        return myPid > 0 && parsePid(line) == myPid && line != null && line.contains(token);
    }

    static boolean isPermissionDenied(String line) {
        if (line == null) return false;
        String lower = line.toLowerCase(Locale.US);
        return lower.contains("permission denied")
                || lower.contains("not permitted")
                || lower.contains("access denied");
    }

    static boolean isStreamError(String line) {
        if (line == null) return false;
        String lower = line.toLowerCase(Locale.US);
        return lower.contains("unexpected eof")
                || lower.contains("logcat read failure");
    }

    static String formatSince(long epochMs) {
        return new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date(epochMs));
    }
}
