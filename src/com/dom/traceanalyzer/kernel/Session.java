package com.dom.traceanalyzer.kernel;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** One server process's trace: a file, or several when Oracle split it into segments. */
public final class Session {
    /** In the order they were written. */
    public final List<Path> files;
    public final List<Statement> statements = new ArrayList<>();
    public final Executions executions = new Executions();
    public final Timeline timeline = new Timeline();
    /** Waits that belong to the session and not to a statement. */
    public final Waits sessionWaits = new Waits();
    /** Things that make the numbers incomplete, in plain words. */
    public final List<String> warnings = new ArrayList<>();
    public String database = "", instance = "", host = "", sessionId = "", service = "", module = "", action = "", clientId = "", container = "";
    public long bytes, lines, commits, rollbacks, errors;
    /** Add to a trace clock value for microseconds since 1970 in the database's own time zone. */
    public long clockOffset;

    Session(List<Path> files) {
        this.files = List.copyOf(files);
    }

    public String name() {
        return files.get(files.size() - 1).getFileName().toString();
    }

    /** All statements together, nothing counted twice. */
    public Metrics total() {
        Metrics total = new Metrics();
        for (Statement statement : statements) total.add(statement.self());
        return total;
    }

    public Waits waits() {
        Waits all = new Waits();
        all.add(sessionWaits);
        for (Statement statement : statements) all.add(statement.waits);
        return all;
    }
}
