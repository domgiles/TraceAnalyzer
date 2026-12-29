package com.dom.traceanalyzer.kernel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Wait totals by event. */
public final class Waits {
    /** Times are microseconds. */
    public record Total(WaitEvent event, long count, long time, long longest) { }

    private static final int FIELDS = 3;
    private long[] totals = new long[0];

    void add(WaitEvent event, long time) {
        add(event.id, 1, time, time);
    }

    private void add(int id, long count, long time, long longest) {
        int at = id * FIELDS;
        if (at >= totals.length) totals = Arrays.copyOf(totals, Math.max(at + FIELDS, totals.length * 2));
        totals[at] += count;
        totals[at + 1] += time;
        totals[at + 2] = Math.max(totals[at + 2], longest);
    }

    void add(Waits other) {
        for (int at = 0; at < other.totals.length; at += FIELDS)
            if (other.totals[at] > 0) add(at / FIELDS, other.totals[at], other.totals[at + 1], other.totals[at + 2]);
    }

    /** The events waited on, longest total first. */
    public List<Total> list() {
        List<Total> result = new ArrayList<>();
        for (int at = 0; at < totals.length; at += FIELDS)
            if (totals[at] > 0) result.add(new Total(WaitEvent.withId(at / FIELDS), totals[at], totals[at + 1], totals[at + 2]));
        result.sort((a, b) -> Long.compare(b.time(), a.time()));
        return result;
    }

    public long time(WaitClass waitClass) {
        long time = 0;
        for (int at = 0; at < totals.length; at += FIELDS)
            if (totals[at] > 0 && WaitEvent.withId(at / FIELDS).waitClass == waitClass) time += totals[at + 1];
        return time;
    }

    /** Everything except idle time. */
    public long busyTime() {
        long time = 0;
        for (int at = 0; at < totals.length; at += FIELDS)
            if (totals[at] > 0 && WaitEvent.withId(at / FIELDS).waitClass != WaitClass.IDLE) time += totals[at + 1];
        return time;
    }
}
