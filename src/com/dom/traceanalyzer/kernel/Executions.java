package com.dom.traceanalyzer.kernel;

import java.util.Arrays;

/**
 * Every execution in a session, in the order they started. Held in columns because a large trace has millions:
 * about 120 bytes each and no object per row.
 * An execution is the EXEC call, the parse before it and the fetches after it. Figures include SQL run inside, except the "own" ones,
 * which leave it out so they can be added up.
 */
public final class Executions {
    private int size;
    private int[] statement = new int[256], fetches = new int[256], error = new int[256];
    private byte[] depth = new byte[256], file = new byte[256];
    private long[] start = new long[256], end = new long[256], cpu = new long[256], elapsed = new long[256], disk = new long[256],
            logical = new long[256], rows = new long[256], waited = new long[256], offset = new long[256],
            ownCpu = new long[256], ownElapsed = new long[256], ownDisk = new long[256], ownLogical = new long[256];

    int begin(int statementIndex, int recursionDepth, int fileIndex, long fileOffset, long startTim) {
        if (size == statement.length) grow();
        statement[size] = statementIndex;
        depth[size] = (byte) Math.min(recursionDepth, Byte.MAX_VALUE);
        file[size] = (byte) fileIndex;
        offset[size] = fileOffset;
        start[size] = end[size] = startTim;
        return size++;
    }

    private void grow() {
        int length = size * 2;
        statement = Arrays.copyOf(statement, length);
        fetches = Arrays.copyOf(fetches, length);
        error = Arrays.copyOf(error, length);
        depth = Arrays.copyOf(depth, length);
        file = Arrays.copyOf(file, length);
        start = Arrays.copyOf(start, length);
        end = Arrays.copyOf(end, length);
        cpu = Arrays.copyOf(cpu, length);
        elapsed = Arrays.copyOf(elapsed, length);
        disk = Arrays.copyOf(disk, length);
        logical = Arrays.copyOf(logical, length);
        rows = Arrays.copyOf(rows, length);
        waited = Arrays.copyOf(waited, length);
        offset = Arrays.copyOf(offset, length);
        ownCpu = Arrays.copyOf(ownCpu, length);
        ownElapsed = Arrays.copyOf(ownElapsed, length);
        ownDisk = Arrays.copyOf(ownDisk, length);
        ownLogical = Arrays.copyOf(ownLogical, length);
    }

    void addCall(int row, long tim, long c, long e, long p, long gets, long r) {
        cpu[row] += c;
        elapsed[row] += e;
        disk[row] += p;
        logical[row] += gets;
        rows[row] += r;
        if (tim > end[row]) end[row] = tim;
    }

    void addOwn(int row, long c, long e, long p, long gets) {
        ownCpu[row] += c;
        ownElapsed[row] += e;
        ownDisk[row] += p;
        ownLogical[row] += gets;
    }

    void addFetch(int row) {
        fetches[row]++;
    }

    void addWait(int row, long time) {
        waited[row] += time;
    }

    void setError(int row, int code) {
        error[row] = code;
    }

    public int size() { return size; }
    /** Index into {@link Session#statements}. */
    public int statement(int row) { return statement[row]; }
    public int depth(int row) { return depth[row]; }
    /** Trace clock, microseconds. */
    public long start(int row) { return start[row]; }
    public long end(int row) { return end[row]; }
    public long cpu(int row) { return cpu[row]; }
    public long elapsed(int row) { return elapsed[row]; }
    public long disk(int row) { return disk[row]; }
    public long logical(int row) { return logical[row]; }
    public long rows(int row) { return rows[row]; }
    public long ownCpu(int row) { return ownCpu[row]; }
    public long ownElapsed(int row) { return ownElapsed[row]; }
    public long ownDisk(int row) { return ownDisk[row]; }
    public long ownLogical(int row) { return ownLogical[row]; }
    public int fetches(int row) { return fetches[row]; }
    /** Microseconds waited, leaving out idle time. */
    public long waited(int row) { return waited[row]; }
    /** ORA- number, or 0. */
    public int error(int row) { return error[row]; }
    /** Which of {@link Session#files} it's in, and the byte its first line starts at. */
    public int file(int row) { return file[row] & 0xFF; }
    public long offset(int row) { return offset[row]; }
}
