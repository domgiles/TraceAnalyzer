package com.dom.traceanalyzer.collect;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;

/** Finds sessions, traces them and brings the files back. Every call may take a while, and only one is made at a time. */
public interface Collector extends AutoCloseable {
    /** @param plans a plan for every execution, not only the first */
    record Options(boolean binds, boolean plans) { }

    /** Something this needs to be able to do, and the grants still missing for it. */
    record Ability(String name, String how, List<String> missing) {
        public boolean allowed() { return missing.isEmpty(); }
    }
    /** Tracing that's already on. Service and client tracing stays on until somebody stops it. */
    record Leftover(String what, Target target) { }
    /** @param limit the most Oracle will write to one file, or empty when there's no limit or it isn't known */
    record Access(String version, List<Ability> abilities, List<Leftover> leftovers, String limit) {
        public boolean ready() { return abilities.stream().allMatch(Ability::allowed); }
    }
    /** @param gone how many of the sessions picked have disconnected */
    record Watch(List<Running> sessions, int gone) { }

    Access check() throws SQLException;
    /** Everyone connected, apart from this. */
    List<Running> sessions() throws SQLException;
    void start(Target target, Options options) throws SQLException;
    /** What the sessions being traced are doing now. */
    Watch watch() throws SQLException;
    /** Switches tracing off and checks that it is. Reconnects if it has to. */
    void stop() throws SQLException;
    /** Switches off tracing that somebody left on. */
    void switchOff(Leftover leftover) throws SQLException;
    /** Copies what was traced into a folder. The list is empty when nothing was recorded. */
    List<Path> fetch(Path folder, DoubleConsumer progress, BooleanSupplier cancelled) throws SQLException, IOException;
    /** Stops any tracing first. */
    @Override void close();
}
