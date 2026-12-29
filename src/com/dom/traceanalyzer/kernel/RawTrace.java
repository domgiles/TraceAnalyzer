package com.dom.traceanalyzer.kernel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Goes back to the file for the detail of one execution, so none of it has to be held in memory. */
public final class RawTrace {
    /** A bind value as the trace shows it, without its quotes; null for NULL or a value the trace doesn't give. */
    public record Bind(int position, String value) { }

    private RawTrace() { }

    /** The trace from the start of an execution, at most this many lines. */
    public static List<String> lines(Session session, int execution, int most) throws IOException {
        List<String> lines = new ArrayList<>();
        try (LineReader in = open(session, execution)) {
            while (lines.size() < most && in.next()) lines.add(new String(in.buffer, in.start, in.end - in.start, StandardCharsets.UTF_8));
        }
        return lines;
    }

    /** The bind values an execution used. Empty if it had none, or binds weren't traced. */
    public static List<Bind> binds(Session session, int execution) throws IOException {
        List<Bind> binds = new ArrayList<>();
        // Binds come after the parse, if there was one, and before the EXEC. Without a parse they come before the offset we have.
        try (LineReader in = new LineReader(session.files.get(session.executions.file(execution)))) {
            long offset = session.executions.offset(execution);
            in.skipTo(Math.max(0, offset - (1 << 18)));
            String cursor = null;
            List<String> block = new ArrayList<>();
            boolean inBlock = false;
            List<List<String>> blocks = new ArrayList<>();
            List<String> owners = new ArrayList<>();
            while (in.next()) {
                String line = new String(in.buffer, in.start, in.end - in.start, StandardCharsets.UTF_8);
                if (line.startsWith("BINDS #")) {
                    block = new ArrayList<>();
                    blocks.add(block);
                    owners.add(line.substring(7).replace(":", "").strip());
                    inBlock = true;
                } else if (inBlock && (line.startsWith("EXEC #") || line.startsWith("WAIT #") || line.startsWith("PARS") || line.startsWith("=====")
                        || line.startsWith("FETCH #") || line.startsWith("CLOSE #") || line.startsWith("STAT #"))) inBlock = false;
                else if (inBlock) block.add(line);
                if (in.offset >= offset && line.startsWith("EXEC #")) {
                    String number = line.substring(6, line.indexOf(':'));
                    if (cursor == null) {
                        // The first record at the offset is this execution's own parse or EXEC.
                        cursor = number;
                    }
                    if (!number.equals(cursor)) continue;
                    int at = owners.lastIndexOf(number);
                    return at < 0 ? binds : read(blocks.get(at));
                }
                if (in.offset == offset && line.startsWith("PARSE #")) cursor = line.substring(7, line.indexOf(':'));
            }
        }
        return binds;
    }

    private static List<Bind> read(List<String> block) {
        List<Bind> binds = new ArrayList<>();
        int position = -1;
        StringBuilder value = null;
        for (String line : block) {
            String text = line.strip();
            if (text.startsWith("Bind#")) {
                if (position >= 0) binds.add(bind(position, value));
                position = Integer.parseInt(text.substring(5).strip());
                value = null;
            } else if (position >= 0 && value == null && text.startsWith("value=")) value = new StringBuilder(text.substring(6));
            else if (value != null) value.append('\n').append(line);
        }
        if (position >= 0) binds.add(bind(position, value));
        return binds;
    }

    private static Bind bind(int position, StringBuilder value) {
        if (value == null) return new Bind(position, null);
        String text = value.toString().stripTrailing();
        if (text.startsWith("\"")) text = text.substring(1, text.endsWith("\"") && text.length() > 1 ? text.length() - 1 : text.length());
        return new Bind(position, text);
    }

    private static LineReader open(Session session, int execution) throws IOException {
        LineReader in = new LineReader(session.files.get(session.executions.file(execution)));
        in.skipTo(session.executions.offset(execution));
        return in;
    }
}
