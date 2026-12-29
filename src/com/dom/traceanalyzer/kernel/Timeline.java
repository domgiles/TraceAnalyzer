package com.dom.traceanalyzer.kernel;

/**
 * Where time went, moment by moment: CPU and each wait class in equal slices from the first record to the last.
 * The length isn't known until the end of a file, so slices start a millisecond wide and pair up whenever they run out.
 */
public final class Timeline {
    public static final int CPU = WaitClass.values().length;
    public static final int SERIES = CPU + 1;
    static final int SLICES = 1024;

    private long origin = -1, width = 1000, last;
    private final double[][] time = new double[SERIES][SLICES];

    /** Spreads an amount of time evenly over the period it was used in. */
    void add(int series, long from, long to, long amount) {
        if (amount <= 0 || to <= 0) return;
        if (origin < 0) origin = Math.max(0, from);
        if (to < origin) return;
        from = Math.max(from, origin);
        while (to - origin >= width * SLICES) widen();
        last = Math.max(last, to);
        int first = (int) ((from - origin) / width), end = (int) ((to - origin) / width);
        if (first == end) {
            time[series][first] += amount;
            return;
        }
        double rate = amount / (double) (to - from);
        for (int slice = first; slice <= end; slice++) {
            long begins = origin + slice * width;
            time[series][slice] += rate * (Math.min(to, begins + width) - Math.max(from, begins));
        }
    }

    private void widen() {
        for (double[] series : time) {
            for (int i = 0; i < SLICES / 2; i++) series[i] = series[2 * i] + series[2 * i + 1];
            java.util.Arrays.fill(series, SLICES / 2, SLICES, 0);
        }
        width *= 2;
    }

    /** Trace clock, microseconds. Both 0 when nothing was timed. */
    public long start() { return Math.max(0, origin); }
    public long end() { return last; }

    /** Microseconds per slice for one series (a WaitClass ordinal, or CPU), over any period cut into any number of slices. */
    public double[] slices(int series, long from, long to, int count) {
        double[] result = new double[count];
        if (origin < 0 || to <= from) return result;
        double size = (to - from) / (double) count;
        for (int i = 0; i < SLICES; i++) {
            double amount = time[series][i];
            if (amount == 0) continue;
            double begins = origin + (double) i * width - from, ends = begins + width;
            int first = (int) Math.max(0, Math.floor(begins / size)), stop = (int) Math.min(count - 1, Math.floor(ends / size));
            for (int slice = first; slice <= stop; slice++) {
                double overlap = Math.min(ends, (slice + 1) * size) - Math.max(begins, slice * size);
                if (overlap > 0) result[slice] += amount * overlap / width;
            }
        }
        return result;
    }
}
