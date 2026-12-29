package com.dom.traceanalyzer.kernel;

/** Running totals for a set of database calls. Times are microseconds, I/O is blocks. */
public final class Metrics {
    public long count, cpu, elapsed, disk, query, current, rows, misses;

    void add(long cpu, long elapsed, long disk, long query, long current, long rows) {
        count++;
        this.cpu += cpu;
        this.elapsed += elapsed;
        this.disk += disk;
        this.query += query;
        this.current += current;
        this.rows += rows;
    }

    public Metrics add(Metrics other) {
        count += other.count;
        cpu += other.cpu;
        elapsed += other.elapsed;
        disk += other.disk;
        query += other.query;
        current += other.current;
        rows += other.rows;
        misses += other.misses;
        return this;
    }

    /** Consistent plus current gets. */
    public long logical() {
        return query + current;
    }
}
