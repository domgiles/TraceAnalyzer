package com.dom.traceanalyzer.kernel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The figures for one view of some traces: all the sessions or one of them, over all of the time or part of it.
 * For a period, a statement's figures are those of the executions that began in it. Nothing is counted twice either way.
 */
public final class Analysis {
    public enum Measure { ELAPSED, CPU, DISK, GETS }

    public static final class Row {
        /** Over the whole trace, for the sessions chosen. The figures below are for the period. */
        public final Statement statement;
        public long executions, elapsed, cpu, disk, gets, rows, errors;
        private final int[] ranks = new int[Measure.values().length];

        private Row(Statement statement) {
            this.statement = statement;
        }

        public long get(Measure measure) {
            return switch (measure) {
                case ELAPSED -> elapsed;
                case CPU -> cpu;
                case DISK -> disk;
                case GETS -> gets;
            };
        }

        /** Its place among all the statements, from 1. 0 if it used none. */
        public int rank(Measure measure) {
            return ranks[measure.ordinal()];
        }

        /** Average elapsed time of an execution. */
        public double each() {
            return elapsed / (double) Math.max(1, executions);
        }
    }

    /** Times are microseconds since 1970 in the database's time zone. */
    public record Period(long from, long to) {
        public long length() {
            return to - from;
        }
    }

    public interface Visitor {
        void execution(Session session, int index);
    }

    /** Something worth a look. The object is the table scanned; the code is an ORA- number. */
    public record Finding(Kind kind, Row row, String object, int code) {
        public enum Kind { FAILS, SCANS }
    }

    public final TraceSet traces;
    /** Null for all of them. */
    public final Session session;
    /** Null for all of the time. */
    public final Period period;
    /** From the first thing any session timed to the last. */
    public final Period span;
    public final List<Row> rows = new ArrayList<>();
    public final long executions, elapsed, cpu, waiting, errors, commits;

    public Analysis(TraceSet traces, Session session, Period period) {
        this.traces = traces;
        this.session = session;
        this.period = period;
        this.span = span(traces, session);

        Map<Statement, Row> known = new IdentityHashMap<>();
        if (period == null) {
            for (Statement statement : session == null ? traces.statements : session.statements) {
                Row row = new Row(statement);
                Metrics self = statement.self();
                row.executions = statement.execute.count;
                row.elapsed = self.elapsed;
                row.cpu = self.cpu;
                row.disk = self.disk;
                row.gets = self.logical();
                row.rows = self.rows;
                row.errors = statement.errors;
                rows.add(row);
            }
        } else {
            for (Session each : sessions()) {
                Executions all = each.executions;
                for (int i = 0; i < all.size(); i++) {
                    if (!within(each, i)) continue;
                    Row row = known.computeIfAbsent(statement(each, all.statement(i)), Row::new);
                    row.executions++;
                    row.elapsed += all.ownElapsed(i);
                    row.cpu += all.ownCpu(i);
                    row.disk += all.ownDisk(i);
                    row.gets += all.ownLogical(i);
                    row.rows += all.rows(i);
                    if (all.error(i) != 0) row.errors++;
                }
            }
            rows.addAll(known.values());
        }
        for (Measure measure : Measure.values()) {
            rows.sort(Comparator.comparingLong((Row row) -> row.get(measure)).reversed());
            for (int i = 0; i < rows.size() && rows.get(i).get(measure) > 0; i++) rows.get(i).ranks[measure.ordinal()] = i + 1;
        }
        rows.sort(Comparator.comparingLong((Row row) -> row.elapsed).reversed());

        executions = rows.stream().mapToLong(row -> row.executions).sum();
        elapsed = rows.stream().mapToLong(row -> row.elapsed).sum();
        cpu = rows.stream().mapToLong(row -> row.cpu).sum();
        errors = rows.stream().mapToLong(row -> row.errors).sum();
        commits = sessions().stream().mapToLong(each -> each.commits).sum();
        long waited = 0;
        for (Session each : sessions()) {
            if (period == null) waited += each.waits().busyTime();
            else for (WaitClass waitClass : WaitClass.values())
                if (waitClass != WaitClass.IDLE) waited += Math.round(each.timeline.slices(waitClass.ordinal(), period.from - each.clockOffset, period.to - each.clockOffset, 1)[0]);
        }
        waiting = waited;
    }

    public List<Session> sessions() {
        return session == null ? traces.sessions : List.of(session);
    }

    /** The period, or all of the time when there isn't one. */
    public Period shown() {
        return period == null ? span : period;
    }

    private Statement statement(Session from, int index) {
        return session == null ? traces.combined(from, index) : from.statements.get(index);
    }

    private boolean within(Session from, int execution) {
        if (period == null) return true;
        long start = from.executions.start(execution) + from.clockOffset;
        return start >= period.from && start < period.to;
    }

    /** Every execution of a statement that began in the period. */
    public void executions(Row row, Visitor visitor) {
        for (Session each : sessions()) {
            boolean[] wanted = new boolean[each.statements.size()];
            boolean any = false;
            for (int i = 0; i < wanted.length; i++) any |= wanted[i] = statement(each, i) == row.statement;
            if (!any) continue;
            for (int i = 0; i < each.executions.size(); i++)
                if (wanted[each.executions.statement(i)] && within(each, i)) visitor.execution(each, i);
        }
    }

    /**
     * All the sessions share a time axis, and one session keeps it so it can be compared with the rest.
     * If it would be a sliver of that, as when traces from different days are open together, it has its own.
     */
    static Period span(TraceSet traces, Session session) {
        Period all = span(traces.sessions);
        if (session == null) return all;
        Period own = span(List.of(session));
        return own.length() * 20 < all.length() ? own : all;
    }

    private static Period span(List<Session> sessions) {
        long from = Long.MAX_VALUE, to = Long.MIN_VALUE;
        for (Session each : sessions) {
            long start = each.timeline.start(), end = each.timeline.end();
            if (end == 0) { // Nothing took long enough to measure, but things still happened.
                start = each.statements.stream().mapToLong(statement -> statement.firstSeen).min().orElse(Long.MAX_VALUE);
                end = each.statements.stream().mapToLong(statement -> statement.lastSeen).max().orElse(Long.MIN_VALUE);
                if (start > end) continue;
            }
            from = Math.min(from, start + each.clockOffset);
            to = Math.max(to, end + each.clockOffset);
        }
        return from > to ? new Period(0, 1) : new Period(from, Math.max(to, from + 1));
    }

    /** At most a few, the most costly first. Oracle's own SQL is left out, as nobody can change it. */
    public List<Finding> findings(int most) {
        List<Finding> found = new ArrayList<>();
        rows.stream().filter(row -> !row.statement.internal() && row.executions > 0 && row.errors >= 5 && row.errors * 2 >= row.executions)
                .max(Comparator.comparingLong(row -> row.errors)).ifPresent(row -> found.add(new Finding(Finding.Kind.FAILS, row, null, commonError(row))));
        for (Row row : rows) {
            if (found.size() >= most) break;
            if (row.statement.internal() || row.executions < 5 || row.gets < 200 * row.executions || row.rows > 5 * row.executions) continue;
            String table = scanned(row.statement);
            if (table != null) found.add(new Finding(Finding.Kind.SCANS, row, table, 0));
        }
        return found;
    }

    private static String scanned(Statement statement) {
        for (Plan plan : statement.plans)
            for (Plan.Step step : plan.steps) {
                int at = step.operation.indexOf(" FULL ");
                if (step.operation.startsWith("TABLE ACCESS") && at > 0) return step.operation.substring(at + 6).strip();
            }
        return null;
    }

    private int commonError(Row row) {
        Map<Integer, Integer> counts = new HashMap<>();
        executions(row, (from, i) -> {
            if (from.executions.error(i) != 0) counts.merge(from.executions.error(i), 1, Integer::sum);
        });
        return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(0);
    }
}
