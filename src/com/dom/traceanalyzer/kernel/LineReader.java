package com.dom.traceanalyzer.kernel;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Reads a file a line at a time without making a String of each. The current line is buffer[start..end). */
final class LineReader implements Closeable {
    private final InputStream in;
    byte[] buffer = new byte[1 << 18];
    int start, end;
    /** Where the current line starts in the file. */
    long offset;
    private int next, filled;
    private long bufferOffset;

    LineReader(Path file) throws IOException {
        in = Files.newInputStream(file);
    }

    /** Moves to a byte in the file. Call before reading anything. */
    void skipTo(long position) throws IOException {
        in.skipNBytes(position);
        bufferOffset = position;
    }

    boolean next() throws IOException {
        int scan = next;
        while (true) {
            byte[] b = buffer;
            int limit = filled;
            while (scan < limit && b[scan] != '\n') scan++;
            if (scan < limit) {
                line(scan, scan + 1);
                return true;
            }
            int kept = filled - next;
            if (next > 0) {
                System.arraycopy(buffer, next, buffer, 0, kept);
                bufferOffset += next;
                next = 0;
                filled = kept;
            } else if (filled == buffer.length) buffer = Arrays.copyOf(buffer, buffer.length * 2);
            scan = kept;
            int read = in.read(buffer, filled, buffer.length - filled);
            if (read < 0) {
                if (kept == 0) return false;
                line(filled, filled);
                return true;
            }
            filled += read;
        }
    }

    private void line(int stop, int following) {
        start = next;
        offset = bufferOffset + next;
        end = stop > start && buffer[stop - 1] == '\r' ? stop - 1 : stop;
        next = following;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
