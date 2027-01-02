package com.dom.traceanalyzer.collect;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Writes out the part of a trace file that came after a given line. A server process can write to the same file more than once, so there may
 * be an older trace at the front of it. What the older part says about the session, and when it was, is carried over.
 */
final class Extract {
    private static final String[] ABOUT = {"SESSION ID:", "CLIENT ID:", "SERVICE NAME:", "MODULE NAME:", "ACTION NAME:", "CONTAINER ID:"};
    private final Appendable out;
    private final long after;
    private final Map<String, String> about = new LinkedHashMap<>();
    private LocalDateTime stamp;
    /** The trace clock just after that stamp, or -1 until there's been one. */
    private long stampClock = -1;
    private boolean begun, dated, traced;

    /** @param after the last line to leave out, or 0 for everything */
    Extract(Appendable out, long after) {
        this.out = out;
        this.after = after;
    }

    void line(long number, String text) throws IOException {
        if (text == null) return;
        if (number <= after) {
            remember(text);
            return;
        }
        if (!begun) {
            begun = true;
            for (String each : about.values()) out.append(each).append(each.endsWith("\n") ? "" : "\n");
        }
        if (text.startsWith("*** ") && time(text) != null) dated = true;
        long clock = clock(text);
        if (clock > 0) {
            // The reader takes the time of day from a dated line just before the first record.
            if (!dated && stampClock > 0) out.append("*** ").append(stamp.plus(clock - stampClock, ChronoUnit.MICROS).toString()).append("\n");
            dated = true;
            traced = true;
        }
        out.append(text);
    }
    /** Whether there was any SQL trace in it. */
    boolean traced() {
        return traced;
    }

    private void remember(String text) {
        if (text.startsWith("*** ")) {
            for (String each : ABOUT) if (text.startsWith(each, 4)) about.put(each, text);
            LocalDateTime time = time(text);
            if (time != null) {
                stamp = time;
                stampClock = -1;
            }
        } else if (stamp != null && stampClock < 0) stampClock = clock(text);
    }
    /** "*** 2027-01-02T12:13:55.258465+00:00 (FREEPDB1(3))", or null if it's some other line. */
    private static LocalDateTime time(String text) {
        if (text.length() < 30 || !Character.isDigit(text.charAt(4))) return null;
        try {
            return LocalDateTime.parse(text.substring(4, 30).replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            return null;
        }
    }
    /** The trace clock in a record such as "WAIT #1: nam='x' ela=1 tim=123", or -1. */
    private static long clock(String text) {
        if (!(text.startsWith("WAIT #") || text.startsWith("EXEC #") || text.startsWith("FETCH #") || text.startsWith("PARSE #") || text.startsWith("PARSING IN CURSOR #")
            || text.startsWith("CLOSE #") || text.startsWith("XCTEND "))) return -1;
        int at = text.lastIndexOf("tim=");
        if (at < 0) return -1;
        long value = 0;
        for (int i = at + 4; i < text.length() && Character.isDigit(text.charAt(i)); i++) value = value * 10 + text.charAt(i) - '0';
        return value > 0 ? value : -1;
    }
}
