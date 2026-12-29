package com.dom.traceanalyzer.ui;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Moments, in microseconds since 1970 in the database's own time zone, and the marks along a time axis. */
final class Clock {
    private static final long SECOND = 1_000_000, MINUTE = 60 * SECOND, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
    private static final long[] STEPS = {1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10_000, 20_000, 50_000, 100_000, 200_000, 500_000,
        SECOND, 2 * SECOND, 5 * SECOND, 10 * SECOND, 15 * SECOND, 30 * SECOND, MINUTE, 2 * MINUTE, 5 * MINUTE, 10 * MINUTE, 15 * MINUTE, 30 * MINUTE,
        HOUR, 2 * HOUR, 3 * HOUR, 6 * HOUR, 12 * HOUR, DAY, 2 * DAY, 7 * DAY, 30 * DAY, 91 * DAY, 365 * DAY, 730 * DAY, 1826 * DAY, 3652 * DAY};
    private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("HH:mm:ss"), MILLIS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS"),
        MICROS = DateTimeFormatter.ofPattern("ss.SSSSSS"), DATED = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.UK), DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK);

    private Clock() { }

    private static LocalDateTime at(long micros) {
        return LocalDateTime.ofEpochSecond(Math.floorDiv(micros, SECOND), (int) Math.floorMod(micros, SECOND) * 1000, ZoneOffset.UTC);
    }

    static String date(long micros) {
        return at(micros).format(DATE);
    }

    static String exact(long micros) {
        return at(micros).format(MILLIS);
    }

    /** As much of the moment as matters when looking at this much time. */
    static String say(long micros, long length) {
        return at(micros).format(length >= 2 * DAY ? DATED : length >= 5 * SECOND ? SECONDS : length >= 20_000 ? MILLIS : MICROS);
    }

    record Mark(long at, String label) { }

    /** Round moments, no more than this many. */
    static List<Mark> marks(long from, long to, int most) {
        long step = STEPS[STEPS.length - 1];
        for (long each : STEPS) if ((to - from) / each < Math.max(1, most)) { step = each; break; }
        DateTimeFormatter face = step >= DAY ? DATE : step >= MINUTE && to - from >= DAY ? DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.UK)
            : step >= SECOND ? SECONDS : step >= 1000 ? MILLIS : MICROS;
        List<Mark> marks = new ArrayList<>();
        for (long at = Math.floorDiv(from + step - 1, step) * step; at <= to; at += step) marks.add(new Mark(at, at(at).format(face)));
        return marks;
    }
}
