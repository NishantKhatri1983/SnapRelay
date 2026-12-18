package local.snaprelay;

import java.util.regex.*;

/** Consumes only named, system-originated releases. Never infer key identity from noise. */
final class KeyStream {
    static final long WINDOW = 350, HOLD = 650;
    static final String KEY = "KEYCODE_ACTION_BUTTON_CLICK";
    private static final Pattern HEADER = Pattern.compile(
        "^\\s*(\\d{10})\\.(\\d{3})\\d*\\s+(?:1000|system)\\s+\\d+\\s+\\d+\\s+[VDIWEAF]\\s+" +
        "(?:KEYLOG_)?PhoneWindowManagerExtImpl\\s*:\\s*.*?overrideInterceptKeyBeforeQueueing:\\s*KeyEvent\\s*\\{([^\\}]*)\\}");
    private static final Pattern FIELD = Pattern.compile("(?:^|,)\\s*(\\w+)\\s*=\\s*([^,\\s]+)");
    interface Sink { void fire(int gesture); }
    private final Sink sink;
    private long lastDownId = -1, lastRelease = -1, heldFrom = -1, singleDue = -1;
    int edges, releases;
    KeyStream(Sink sink) { this.sink = sink; }

    void accept(String line, long now, long start) {
        Matcher match = HEADER.matcher(line);
        if (!match.find()) return;
        try {
            long time = Long.parseLong(match.group(1))*1000 + Long.parseLong(match.group(2));
            if (time < start || now - time > 2500 || time > now + 200) return;
            Matcher fields = FIELD.matcher(match.group(3));
            String action = "", key = "";
            long down = -1, event = -1, scan = -1, repeat = 0, flags = 0;
            while (fields.find()) {
                String value = fields.group(2);
                switch (fields.group(1)) {
                    case "action": action = value; break;
                    case "keyCode": key = value; break;
                    case "scanCode": scan = Long.parseLong(value); break;
                    case "downTime": down = Long.parseLong(value); break;
                    case "eventTime": event = Long.parseLong(value); break;
                    case "repeatCount": repeat = Long.parseLong(value); break;
                    case "flags": flags = Long.decode(value); break;
                }
            }
            if (!KEY.equals(key) || scan != 735 || down <= 0 || time < lastRelease) return;
            if (action.equals("ACTION_DOWN")) {
                if (repeat != 0 || down == lastDownId || heldFrom >= 0 && time-heldFrom < 12) return;
                advance(time);
                heldFrom = time;
                edges++;
                return;
            }
            if (!action.equals("ACTION_UP") || down == lastDownId || event < down || time-lastRelease < 25) return;
            lastDownId = down;
            lastRelease = time;
            edges++;
            if ((flags & 0x20) != 0) { heldFrom = singleDue = -1; return; }
            releases++;
            // ColorOS KeyEvent.toString uses nanoseconds; some releases use milliseconds.
            long delta = event-down;
            long duration = delta >= 1000000 ? delta / 1000000 : delta;
            if (heldFrom >= 0 && time >= heldFrom && time-heldFrom <= 15000) duration = time-heldFrom;
            heldFrom = -1;
            if (duration < 0 || duration > 15000) { singleDue = -1; return; }
            if (duration >= HOLD) { singleDue = -1; sink.fire(2); }
            else if (singleDue >= 0 && time-duration <= singleDue) { singleDue = -1; sink.fire(1); }
            else { advance(time); singleDue = time+WINDOW; }
        } catch (NumberFormatException ignored) { /* malformed event */ }
    }
    void advance(long now) {
        if (heldFrom >= 0 && now-heldFrom > 15000) { heldFrom = singleDue = -1; }
        if (singleDue >= 0 && now >= singleDue && heldFrom < 0) {
            long due = singleDue;
            singleDue = -1;
            if (now-due < 2500) sink.fire(0);
        }
    }
    long deadline() { return heldFrom >= 0 ? heldFrom+15001 : singleDue; }
}
