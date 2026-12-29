package com.dom.traceanalyzer.kernel;

import java.util.Set;

/**
 * Oracle's wait classes. A trace names events but not their class, so this holds the common ones;
 * anything unrecognised is OTHER. IDLE time is the client's or a deliberate sleep, not database time.
 */
public enum WaitClass {
    USER_IO("User I/O"), SYSTEM_IO("System I/O"), COMMIT("Commit"), CONCURRENCY("Concurrency"), APPLICATION("Application"),
    CONFIGURATION("Configuration"), CLUSTER("Cluster"), NETWORK("Network"), SCHEDULER("Scheduler"), OTHER("Other"), IDLE("Idle");

    public final String label;

    WaitClass(String label) {
        this.label = label;
    }

    private static final Set<String> IDLE_EVENTS = Set.of("SQL*Net message from client", "PL/SQL lock timer", "pipe get", "jobq slave wait",
            "single-task message", "class slave wait", "PX Deq: Execution Msg", "PX Deq: Table Q Normal", "PX Deq: Execute Reply",
            "PX Deq: Parse Reply", "PX Deq: Join ACK", "PX Deq Credit: need buffer", "PX Deq Credit: send blkd", "PX Idle Wait");
    private static final Set<String> USER_IO_EVENTS = Set.of("read by other session", "local write wait", "Disk file operations I/O",
            "Datapump dump file I/O", "cell single block physical read", "cell multiblock physical read", "cell smart table scan",
            "cell smart index scan", "cell list of blocks physical read");
    private static final Set<String> CONCURRENCY_EVENTS = Set.of("buffer busy waits", "enq: TX - index contention", "os thread startup",
            "library cache lock", "library cache pin", "library cache load lock", "row cache lock", "row cache mutex", "row cache read",
            "latch: shared pool", "latch: cache buffers chains", "latch: library cache", "latch: In memory undo latch", "latch: row cache objects");
    private static final Set<String> APPLICATION_EVENTS = Set.of("enq: TX - row lock contention", "enq: TM - contention", "enq: UL - contention",
            "enq: KO - fast object checkpoint", "enq: RO - fast object reuse", "SQL*Net break/reset to client", "SQL*Net break/reset to dblink",
            "Wait for Table Lock");
    private static final Set<String> CONFIGURATION_EVENTS = Set.of("free buffer waits", "write complete waits", "log buffer space",
            "enq: HW - contention", "enq: SQ - contention", "enq: ST - contention", "enq: TX - allocate ITL entry", "sequence cache replenishment");

    static WaitClass of(String event) {
        if (IDLE_EVENTS.contains(event)) return IDLE;
        if (event.equals("log file sync") || event.equals("nologging standby txn commit")) return COMMIT;
        if (USER_IO_EVENTS.contains(event) || event.startsWith("db file s") || event.startsWith("db file parallel read") || event.startsWith("direct path"))
            return USER_IO;
        if (CONCURRENCY_EVENTS.contains(event) || event.startsWith("cursor:") || event.startsWith("library cache:")) return CONCURRENCY;
        if (APPLICATION_EVENTS.contains(event)) return APPLICATION;
        if (CONFIGURATION_EVENTS.contains(event) || event.startsWith("log file switch")) return CONFIGURATION;
        if (event.startsWith("SQL*Net") || event.startsWith("ARCH ") || event.startsWith("LNS ")) return NETWORK;
        if (event.startsWith("gc ")) return CLUSTER;
        if (event.startsWith("resmgr:")) return SCHEDULER;
        if (event.startsWith("control file") || event.startsWith("log file") || event.startsWith("db file") || event.startsWith("RMAN backup")
                || event.startsWith("Log archive I/O") || event.startsWith("kfk:")) return SYSTEM_IO;
        return OTHER;
    }
}
