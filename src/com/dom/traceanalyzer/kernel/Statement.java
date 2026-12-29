package com.dom.traceanalyzer.kernel;

import java.util.ArrayList;
import java.util.List;

/** One distinct piece of SQL or PL/SQL and everything the trace says about it. */
public final class Statement {
    /** Oracle's SQL ID where it's known, otherwise "hash:" and the hash value, or "cursor:" when the trace never showed the text. */
    public final String id;
    public final String sql;
    public final SqlType type;
    public final int userId;
    /** 0 when a client ran it, 1 or more when it ran inside something else. The lowest seen. */
    public int depth;

    /** By phase, leaving out any SQL run inside each call. These match tkprof, and add up across statements without counting anything twice. */
    public final Metrics parse = new Metrics(), execute = new Metrics(), fetch = new Metrics(), close = new Metrics();
    /** All phases, with the SQL run inside: what the caller waited for. Don't add these up across statements. */
    public final Metrics inclusive = new Metrics();
    public final Waits waits = new Waits();
    public final List<Plan> plans = new ArrayList<>();
    public long errors;
    /** Trace clock, microseconds. */
    public long firstSeen = Long.MAX_VALUE, lastSeen = Long.MIN_VALUE;

    Statement(String id, String sql, SqlType type, int userId, int depth) {
        this.id = id;
        this.sql = sql;
        this.type = type;
        this.userId = userId;
        this.depth = depth;
    }

    /** All phases together, leaving out SQL run inside. */
    public Metrics self() {
        return new Metrics().add(parse).add(execute).add(fetch).add(close);
    }

    /** Oracle's own housekeeping: run by SYS inside something else. */
    public boolean internal() {
        return depth > 0 && userId == 0;
    }

    void seen(long tim) {
        if (tim <= 0) return;
        if (tim < firstSeen) firstSeen = tim;
        if (tim > lastSeen) lastSeen = tim;
    }

    void addPlan(Plan plan) {
        for (Plan known : plans) {
            if (known.sameShape(plan)) {
                known.add(plan);
                return;
            }
        }
        plans.add(plan);
    }

    Statement emptyCopy() {
        return new Statement(id, sql, type, userId, depth);
    }

    void add(Statement other) {
        depth = Math.min(depth, other.depth);
        parse.add(other.parse);
        execute.add(other.execute);
        fetch.add(other.fetch);
        close.add(other.close);
        inclusive.add(other.inclusive);
        waits.add(other.waits);
        errors += other.errors;
        firstSeen = Math.min(firstSeen, other.firstSeen);
        lastSeen = Math.max(lastSeen, other.lastSeen);
        for (Plan plan : other.plans) addPlan(plan.copy());
    }
}
