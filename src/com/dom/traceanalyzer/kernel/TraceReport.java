package com.dom.traceanalyzer.kernel;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/** Prints what the kernel makes of some trace files: TraceReport file-or-directory... */
public final class TraceReport {
    private TraceReport() { }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: TraceReport <trace file or directory>...");
            System.exit(2);
        }
        long start = System.nanoTime();
        TraceSet traces = TraceSet.load(Stream.of(args).map(Path::of).toList());
        print(traces, (System.nanoTime() - start) / 1e9, System.out);
    }

    static void print(TraceSet traces, double seconds, PrintStream out) {
        long bytes = 0, lines = 0, executions = 0;
        for (Session session : traces.sessions) {
            bytes += session.bytes;
            lines += session.lines;
            executions += session.executions.size();
        }
        line(out, "%d sessions, %,d statements, %,d executions; %.1f MB, %,d lines read in %.2f s", traces.sessions.size(), traces.statements.size(),
                executions, bytes / 1048576.0, lines, seconds);
        if (!traces.ignored.isEmpty()) line(out, "%d files held no SQL trace", traces.ignored.size());
        out.println();
        line(out, "%-26s %9s %10s %10s %10s %11s %10s %10s", "Session", "Calls", "CPU s", "Elapsed s", "Disk", "Gets", "Rows", "Waited s");
        for (Session session : traces.sessions) {
            Metrics total = session.total();
            line(out, "%-26s %,9d %10.2f %10.2f %,10d %,11d %,10d %10.2f", session.name(), total.count, total.cpu / 1e6, total.elapsed / 1e6, total.disk,
                    total.logical(), total.rows, session.waits().busyTime() / 1e6);
            for (String warning : session.warnings) out.println("    " + warning);
        }
        out.println();
        line(out, "%-15s %-9s %9s %10s %10s %10s %11s %10s  %s", "SQL ID", "Type", "Execs", "CPU s", "Elapsed s", "Disk", "Gets", "Rows", "SQL");
        for (Statement statement : traces.statements.subList(0, Math.min(15, traces.statements.size()))) {
            Metrics self = statement.self();
            String sql = statement.sql.isEmpty() ? "(opened before tracing began)" : statement.sql.replaceAll("\\s+", " ").strip();
            line(out, "%-15s %-9s %,9d %10.3f %10.3f %,10d %,11d %,10d  %s", statement.id, statement.type, statement.execute.count, self.cpu / 1e6, self.elapsed / 1e6,
                    self.disk, self.logical(), self.rows, sql.length() > 70 ? sql.substring(0, 70) : sql);
        }
        out.println();
        List<Waits.Total> waits = traces.waits().list();
        line(out, "%-34s %-14s %10s %10s %10s", "Event", "Class", "Waits", "Total s", "Longest s");
        for (Waits.Total wait : waits.subList(0, Math.min(15, waits.size())))
            line(out, "%-34s %-14s %,10d %10.3f %10.3f", wait.event().name, wait.event().waitClass.label, wait.count(), wait.time() / 1e6, wait.longest() / 1e6);
    }

    private static void line(PrintStream out, String format, Object... values) {
        out.println(String.format(Locale.ROOT, format, values));
    }
}
