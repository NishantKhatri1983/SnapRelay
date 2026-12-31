package local.snaprelay;

import java.util.regex.*;

/**
 * Consumes only named, system-originated releases. Never infer key identity from noise.
 * Uses a zero-regex manual field scan to minimize allocations on the hot path.
 */
final class KeyStream {
    static final long WINDOW = 350, HOLD = 650;
    static final String KEY = "KEYCODE_ACTION_BUTTON_CLICK";
    private static final Pattern HEADER = Pattern.compile(
        "^\\s*(\\d{10})\\.(\\d{3})\\d*\\s+(?:1000|system)\\s+\\d+\\s+\\d+\\s+[VDIWEAF]\\s+" +
        "(?:KEYLOG_)?PhoneWindowManagerExtImpl\\s*:\\s*.*?overrideInterceptKeyBeforeQueueing:\\s*KeyEvent\\s*\\{([^\\}]*)\\}");
    interface Sink { void fire(int gesture); }
    private final Sink sink;
    private long lastDownId = -1, lastRelease = -1, heldFrom = -1, singleDue = -1;
    int edges, releases;
    KeyStream(Sink sink) { this.sink = sink; }

    void accept(String line, long now, long start) {
        if (line == null || !line.contains(KEY)) return;
        Matcher match = HEADER.matcher(line);
        if (!match.find()) return;
        try {
            long time = parseDigits(line, match.start(1), match.end(1)) * 1000L
                    + parseDigits(line, match.start(2), match.end(2));
            if (time < start || now - time > 2500 || time > now + 200) return;

            int bodyStart = match.start(3);
            int bodyEnd = match.end(3);
            int action = 0; // 1=DOWN, 2=UP
            boolean keyOk = false;
            long down = -1, event = -1, scan = -1, repeat = 0, flags = 0;

            int i = bodyStart;
            while (i < bodyEnd) {
                while (i < bodyEnd && (line.charAt(i) <= ' ' || line.charAt(i) == ',')) i++;
                int kStart = i;
                while (i < bodyEnd && line.charAt(i) != '=' && line.charAt(i) != ',' && line.charAt(i) > ' ') i++;
                int kEnd = i;
                while (i < bodyEnd && line.charAt(i) <= ' ') i++;
                if (i >= bodyEnd || line.charAt(i) != '=') {
                    while (i < bodyEnd && line.charAt(i) != ',') i++;
                    continue;
                }
                i++; // skip '='
                while (i < bodyEnd && line.charAt(i) <= ' ') i++;
                int vStart = i;
                while (i < bodyEnd && line.charAt(i) != ',' && line.charAt(i) > ' ') i++;
                int vEnd = i;
                int kLen = kEnd - kStart;
                int vLen = vEnd - vStart;
                if (vLen <= 0) continue;

                if (kLen == 6 && line.regionMatches(kStart, "action", 0, 6)) {
                    if (vLen == 11 && line.regionMatches(vStart, "ACTION_DOWN", 0, 11)) action = 1;
                    else if (vLen == 9 && line.regionMatches(vStart, "ACTION_UP", 0, 9)) action = 2;
                } else if (kLen == 7 && line.regionMatches(kStart, "keyCode", 0, 7)) {
                    keyOk = vLen == KEY.length() && line.regionMatches(vStart, KEY, 0, vLen);
                } else if (kLen == 8 && line.regionMatches(kStart, "scanCode", 0, 8)) {
                    scan = parseDigits(line, vStart, vEnd);
                } else if (kLen == 8 && line.regionMatches(kStart, "downTime", 0, 8)) {
                    down = parseDigits(line, vStart, vEnd);
                } else if (kLen == 9 && line.regionMatches(kStart, "eventTime", 0, 9)) {
                    event = parseDigits(line, vStart, vEnd);
                } else if (kLen == 11 && line.regionMatches(kStart, "repeatCount", 0, 11)) {
                    repeat = parseDigits(line, vStart, vEnd);
                } else if (kLen == 5 && line.regionMatches(kStart, "flags", 0, 5)) {
                    flags = parseHexOrDec(line, vStart, vEnd);
                }
            }

            if (!keyOk || scan != 735 || down <= 0 || time < lastRelease) return;
            if (action == 1) {
                if (repeat != 0 || down == lastDownId || heldFrom >= 0 && time - heldFrom < 12) return;
                advance(time);
                heldFrom = time;
                edges++;
                return;
            }
            if (action != 2 || down == lastDownId || event < down || time - lastRelease < 25) return;
            lastDownId = down;
            lastRelease = time;
            edges++;
            if ((flags & 0x20) != 0) { heldFrom = singleDue = -1; return; }
            releases++;
            // ColorOS KeyEvent.toString uses nanoseconds; some releases use milliseconds.
            long delta = event - down;
            long duration = delta >= 1000000 ? delta / 1000000 : delta;
            if (heldFrom >= 0 && time >= heldFrom && time - heldFrom <= 15000) duration = time - heldFrom;
            heldFrom = -1;
            if (duration < 0 || duration > 15000) { singleDue = -1; return; }
            if (duration >= HOLD) { singleDue = -1; sink.fire(2); }
            else if (singleDue >= 0 && time - duration <= singleDue) { singleDue = -1; sink.fire(1); }
            else { advance(time); singleDue = time + WINDOW; }
        } catch (NumberFormatException ignored) { /* malformed event */ }
    }

    private static long parseDigits(String s, int start, int end) {
        if (start >= end) throw new NumberFormatException();
        long val = 0;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') throw new NumberFormatException();
            val = val * 10 + (c - '0');
        }
        return val;
    }

    private static long parseHexOrDec(String s, int start, int end) {
        if (end - start > 2 && s.charAt(start) == '0' && (s.charAt(start + 1) == 'x' || s.charAt(start + 1) == 'X')) {
            long val = 0;
            for (int i = start + 2; i < end; i++) {
                char c = s.charAt(i);
                int d;
                if (c >= '0' && c <= '9') d = c - '0';
                else if (c >= 'a' && c <= 'f') d = 10 + (c - 'a');
                else if (c >= 'A' && c <= 'F') d = 10 + (c - 'A');
                else throw new NumberFormatException();
                val = (val << 4) | d;
            }
            return val;
        }
        return parseDigits(s, start, end);
    }

    void advance(long now) {
        if (heldFrom >= 0 && now - heldFrom > 15000) { heldFrom = singleDue = -1; }
        if (singleDue >= 0 && now >= singleDue && heldFrom < 0) {
            long due = singleDue;
            singleDue = -1;
            if (now - due < 2500) sink.fire(0);
        }
    }

    long deadline() { return heldFrom >= 0 ? heldFrom + 15001 : singleDue; }
}
