package com.dom.traceanalyzer.collect;

/**
 * A session connected to the database.
 * @param activity its wait class, "CPU" or "Idle"
 * @param seconds  how long the call it's in has been going, or how long it's been idle
 * @param file     the name of the trace file it writes
 */
public record Running(int sid, int serial, String user, String program, String module, String machine, String service, String client,
                      String activity, String doing, long seconds, String sql, String file, boolean traced) {
    public String id() {
        return sid + ", " + serial;
    }
    public boolean idle() {
        return activity.equals("Idle");
    }
    /** Sessions alike in this are probably from the same connection pool. */
    public boolean like(Running other) {
        return user.equals(other.user) && program.equals(other.program) && service.equals(other.service);
    }
}
