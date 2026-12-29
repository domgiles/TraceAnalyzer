package com.dom.traceanalyzer.kernel;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * Reads one session's extended SQL trace (event 10046) in a single pass, straight from bytes.
 * <p>
 * The records that matter, all naming the cursor they belong to:
 * PARSING IN CURSOR gives a cursor its SQL; PARSE, EXEC, FETCH and CLOSE are database calls and are written when they
 * finish; WAIT is time spent waiting; STAT is one step of a plan. Many cursors are open at once and their records
 * interleave, and a cursor number is given to new SQL once it's free.
 * <p>
 * A call's figures include any SQL run inside it (dep= one higher), which has already been written by then.
 */
final class SessionParser {
    private static final byte[] PARSING = ascii("PARSING IN CURSOR #"), END_OF_STMT = ascii("END OF STMT"),
            PARSE = ascii("PARSE #"), EXEC = ascii("EXEC #"), FETCH = ascii("FETCH #"), CLOSE = ascii("CLOSE #"), WAIT = ascii("WAIT #"),
            STAT = ascii("STAT #"), XCTEND = ascii("XCTEND "), ERROR = ascii("ERROR #"), PARSE_ERROR = ascii("PARSE ERROR #"), STARS = ascii("*** "),
            NAM = ascii("nam='"), ELA = ascii("' ela="), TIM = ascii("tim="), OP = ascii("op='"), SQLID = ascii("sqlid='"),
            CLIENT_WAIT = ascii("SQL*Net message from client");
    /** What we keep of a call for the call it ran inside: when it ended and what it used. */
    private static final int CHILD_FIELDS = 6;

    private static final class Cursor {
        int statement;
        int execution = -1;
        /** A parse waiting for the execution it's for. */
        long parseCpu, parseElapsed, parseDisk, parseGets, parseOffset = -1;
        /** CPU, elapsed, disk and gets, without SQL run inside. */
        long[] parseOwn;
        int parseFile;
        Plan plan;
    }

    private static final class Children {
        long[] calls = new long[CHILD_FIELDS * 16];
        int length;
    }

    private final Session session;
    private final Map<Long, Cursor> cursors = new HashMap<>();
    private final Map<String, Integer> statements = new HashMap<>();
    private final Children[] children = new Children[128];
    private WaitEvent[] events = new WaitEvent[256];
    private byte[][] eventNames = new byte[256][];
    private int eventCount;
    private Cursor lastCursor;
    private long lastCursorNumber = Long.MIN_VALUE;
    private long lastTim, pendingClock = Long.MIN_VALUE;
    private boolean clockKnown;
    /** What the first file was called when Oracle wrote it, without its folder or .trc. */
    private String originalName = "";
    /** The first file follows another only because TRACEFILE_IDENTIFIER changed. */
    private boolean renamed;
    private int file;
    private LineReader in;

    // The call being read.
    private long c, e, p, cr, cu, r, mis, tim;
    private int dep;

    private static final String PART_WAY = "The trace starts part way through: it continues an earlier file that isn't here.";

    private SessionParser(Session session) {
        this.session = session;
    }

    /** Progress is told how many more bytes have been read. Returns null if cancelled. */
    static Session parse(List<Path> files, LongConsumer progress, BooleanSupplier cancelled) throws IOException {
        Session session = new Session(files);
        SessionParser parser = new SessionParser(session);
        for (parser.file = 0; parser.file < files.size(); parser.file++)
            if (!parser.read(files.get(parser.file), progress, cancelled)) return null;
        for (Cursor cursor : parser.cursors.values()) parser.finishPlan(cursor);
        // Usually nothing was traced before the name changed. If something was, its cursors turn up here without their SQL.
        if (parser.renamed && session.statements.stream().anyMatch(statement -> statement.id.startsWith("cursor:"))) session.warnings.add(PART_WAY);
        return session;
    }

    private boolean read(Path path, LongConsumer progress, BooleanSupplier cancelled) throws IOException {
        long reported = 0;
        try (LineReader reader = new LineReader(path)) {
            in = reader;
            long lines = 0;
            while (reader.next()) {
                if ((++lines & 0xFFF) == 0) {
                    if (cancelled.getAsBoolean()) return false;
                    progress.accept(reader.offset - reported);
                    reported = reader.offset;
                }
                record();
            }
            session.lines += lines;
        }
        long size = Files.size(path);
        progress.accept(size - reported);
        session.bytes += size;
        return true;
    }

    private void record() throws IOException {
        if (in.end - in.start < 6) return;
        switch (in.buffer[in.start]) {
            case 'W' -> { if (starts(WAIT)) waited(); }
            case 'F' -> { if (starts(FETCH)) call(FETCH); }
            case 'E' -> {
                if (starts(EXEC)) call(EXEC);
                else if (starts(ERROR)) error();
            }
            case 'P' -> {
                if (starts(PARSE)) call(PARSE);
                else if (starts(PARSING)) parsing();
                else if (starts(PARSE_ERROR)) parseError();
            }
            case 'C' -> { if (starts(CLOSE)) call(CLOSE); }
            case 'S' -> { if (starts(STAT)) stat(); }
            case 'X' -> { if (starts(XCTEND)) transactionEnd(); }
            case '*' -> { if (starts(STARS)) star(); }
            default -> { if (in.offset < 8192) header(); }
        }
    }

    // ---- Calls and waits

    private void call(byte[] kind) {
        long start = in.offset;
        int at = in.start + kind.length;
        long number = number(at);
        at = skipNumber(at);
        fields(at);
        Cursor cursor = cursor(number, dep);
        Statement statement = session.statements.get(cursor.statement);
        long gets = cr + cu;
        clock(tim);
        if (tim > 0) lastTim = tim;
        statement.seen(tim);

        // What's left once SQL run inside this call is taken out belongs to this statement alone.
        long selfCpu = c, selfElapsed = e, selfDisk = p, selfQuery = cr, selfCurrent = cu;
        Children inside = children[dep + 1];
        if (inside != null && inside.length > 0) {
            long began = tim - e;
            for (int i = 0; i < inside.length; i += CHILD_FIELDS) {
                // Anything that ended before this call began ran inside something the trace doesn't show.
                if (inside.calls[i] < began) continue;
                selfCpu -= inside.calls[i + 1];
                selfElapsed -= inside.calls[i + 2];
                selfDisk -= inside.calls[i + 3];
                selfQuery -= inside.calls[i + 4];
                selfCurrent -= inside.calls[i + 5];
            }
        }
        for (int deeper = dep + 1; deeper < children.length && children[deeper] != null; deeper++) children[deeper].length = 0;
        if (dep > 0) remember(dep);
        long selfGets = selfQuery + selfCurrent;

        Metrics phase;
        if (kind == PARSE) {
            phase = statement.parse;
            cursor.parseCpu = c;
            cursor.parseElapsed = e;
            cursor.parseDisk = p;
            cursor.parseGets = gets;
            cursor.parseOwn = new long[]{selfCpu, selfElapsed, selfDisk, selfGets};
            cursor.parseOffset = start;
            cursor.parseFile = file;
        } else if (kind == EXEC) {
            phase = statement.execute;
            boolean parsed = cursor.parseOffset >= 0;
            cursor.execution = session.executions.begin(cursor.statement, dep, parsed ? cursor.parseFile : file, parsed ? cursor.parseOffset : start,
                    tim - e - (parsed ? cursor.parseElapsed : 0));
            if (parsed) {
                session.executions.addCall(cursor.execution, tim, cursor.parseCpu, cursor.parseElapsed, cursor.parseDisk, cursor.parseGets, 0);
                session.executions.addOwn(cursor.execution, cursor.parseOwn[0], cursor.parseOwn[1], cursor.parseOwn[2], cursor.parseOwn[3]);
            }
            cursor.parseOffset = -1;
            session.executions.addCall(cursor.execution, tim, c, e, p, gets, r);
            session.executions.addOwn(cursor.execution, selfCpu, selfElapsed, selfDisk, selfGets);
        } else if (kind == FETCH) {
            phase = statement.fetch;
            if (cursor.execution >= 0) {
                session.executions.addCall(cursor.execution, tim, c, e, p, gets, r);
                session.executions.addOwn(cursor.execution, selfCpu, selfElapsed, selfDisk, selfGets);
                session.executions.addFetch(cursor.execution);
            }
        } else {
            phase = statement.close;
            finishPlan(cursor);
        }
        statement.inclusive.add(c, e, p, cr, cu, r);
        statement.inclusive.misses += mis;
        phase.add(selfCpu, selfElapsed, selfDisk, selfQuery, selfCurrent, r);
        phase.misses += mis;
        session.timeline.add(Timeline.CPU, tim - e, tim, selfCpu);
    }

    private void remember(int depth) {
        for (int d = 1; d <= depth; d++) if (children[d] == null) children[d] = new Children();
        Children list = children[depth];
        if (list.length == list.calls.length) list.calls = Arrays.copyOf(list.calls, list.length * 2);
        long[] calls = list.calls;
        int at = list.length;
        calls[at] = tim;
        calls[at + 1] = c;
        calls[at + 2] = e;
        calls[at + 3] = p;
        calls[at + 4] = cr;
        calls[at + 5] = cu;
        list.length += CHILD_FIELDS;
    }

    private void waited() {
        byte[] b = in.buffer;
        int at = in.start + WAIT.length;
        long number = number(at);
        int name = find(NAM, at, in.end);
        if (name < 0) return;
        name += NAM.length;
        int nameEnd = find(ELA, name, in.end);
        if (nameEnd < 0) return;
        WaitEvent event = event(name, nameEnd);
        // Up to 11.1 there's a space before the number; later there isn't.
        long time = Math.max(0, number(nameEnd + ELA.length));
        int clockAt = findLast(TIM, nameEnd, in.end);
        long ended = clockAt < 0 ? lastTim : number(clockAt + TIM.length);
        clock(ended);
        if (ended > 0) lastTim = ended;
        session.timeline.add(event.waitClass.ordinal(), ended - time, ended, time);

        Cursor cursor = number == lastCursorNumber ? lastCursor : cursors.get(number);
        if (cursor == null) {
            session.sessionWaits.add(event, time);
        } else {
            session.statements.get(cursor.statement).waits.add(event, time);
            if (cursor.execution >= 0 && event.waitClass != WaitClass.IDLE) session.executions.addWait(cursor.execution, time);
        }
        // Back at the client, so nothing is still running: any calls left over ran inside something the trace doesn't show.
        if (nameEnd - name == CLIENT_WAIT.length && matches(b, name, CLIENT_WAIT))
            for (int d = 1; d < children.length && children[d] != null; d++) children[d].length = 0;
    }

    private void error() {
        long number = number(in.start + ERROR.length);
        int code = (int) field("err=", in.start);
        session.errors++;
        Cursor cursor = cursors.get(number);
        if (cursor == null) return;
        session.statements.get(cursor.statement).errors++;
        if (cursor.execution >= 0) session.executions.setError(cursor.execution, code);
    }

    private void transactionEnd() {
        if (field("rlbk=", in.start) == 1) session.rollbacks++;
        else session.commits++;
    }

    // ---- SQL

    private void parsing() throws IOException {
        int at = in.start + PARSING.length;
        long number = number(at);
        int depth = (int) field("dep=", at), user = (int) field("uid=", at), oct = (int) field("oct=", at);
        long hash = field("hv=", at), when = field("tim=", at), length = field("len=", at);
        String id = null;
        int quoted = find(SQLID, at, in.end);
        if (quoted >= 0) {
            int from = quoted + SQLID.length, to = from;
            while (to < in.end && in.buffer[to] != '\'') to++;
            id = new String(in.buffer, from, to - from, StandardCharsets.ISO_8859_1);
        }
        clock(when);
        Cursor old = cursors.get(number);
        if (old != null) finishPlan(old);

        Cursor cursor = new Cursor();
        byte[] text = text(length);
        if (id == null || id.isEmpty()) {
            id = SqlId.of(text, text.length, hash);
            if (id == null) id = "hash:" + hash;
        }
        cursor.statement = statement(id, decode(text), SqlType.of(oct), user, depth);
        session.statements.get(cursor.statement).seen(when);
        cursors.put(number, cursor);
        lastCursor = cursor;
        lastCursorNumber = number;
    }

    /** The lines up to END OF STMT. */
    private byte[] text(long length) throws IOException {
        byte[] text = new byte[(int) Math.min(Math.max(length + 1, 256), 1 << 16)];
        int size = 0;
        while (in.next()) {
            session.lines++;
            int lineLength = in.end - in.start;
            if (lineLength == END_OF_STMT.length && starts(END_OF_STMT)) break;
            if (size + lineLength + 1 > text.length) text = Arrays.copyOf(text, Math.max(size + lineLength + 1, text.length * 2));
            System.arraycopy(in.buffer, in.start, text, size, lineLength);
            size += lineLength;
            text[size++] = '\n';
        }
        // Every line was given a newline, but the last one only has one if the SQL did.
        if (size > 0 && size > length) size--;
        return Arrays.copyOf(text, size);
    }

    private void parseError() throws IOException {
        long number = number(in.start + PARSE_ERROR.length);
        int depth = (int) field("dep=", in.start), user = (int) field("uid=", in.start), oct = (int) field("oct=", in.start);
        long when = field("tim=", in.start), code = field("err=", in.start);
        clock(when);
        session.errors++;
        if (!in.next()) return;
        session.lines++;
        String sql = new String(in.buffer, in.start, in.end - in.start, StandardCharsets.UTF_8);
        int index = statement("error:" + code + ":" + Integer.toHexString(sql.hashCode()), sql, SqlType.of(oct), user, depth);
        Statement statement = session.statements.get(index);
        statement.errors++;
        statement.seen(when);
        cursors.remove(number);
        lastCursorNumber = Long.MIN_VALUE;
    }

    private int statement(String id, String sql, SqlType type, int user, int depth) {
        Integer known = statements.get(id);
        if (known != null) {
            Statement statement = session.statements.get(known);
            if (depth < statement.depth) statement.depth = depth;
            return known;
        }
        int index = session.statements.size();
        session.statements.add(new Statement(id, sql, type, user, depth));
        statements.put(id, index);
        return index;
    }

    /** The cursor with this number; a stand-in if it was opened before tracing began. */
    private Cursor cursor(long number, int depth) {
        if (number == lastCursorNumber) return lastCursor;
        Cursor cursor = cursors.get(number);
        if (cursor == null) {
            cursor = new Cursor();
            cursor.statement = statement("cursor:" + number, "", SqlType.OTHER, -1, depth);
            cursors.put(number, cursor);
        }
        lastCursor = cursor;
        lastCursorNumber = number;
        return cursor;
    }

    // ---- Plans

    private void stat() {
        int at = in.start + STAT.length;
        long number = number(at);
        Cursor cursor = cursors.get(number);
        if (cursor == null) return;
        int text = find(OP, at, in.end);
        if (text < 0) return;
        int id = (int) field(" id=", at), parent = (int) field("pid=", at);
        if (cursor.plan != null && !cursor.plan.steps.isEmpty() && id <= cursor.plan.steps.get(cursor.plan.steps.size() - 1).id) finishPlan(cursor);
        if (cursor.plan == null) cursor.plan = new Plan();

        int from = text + OP.length, to = in.end;
        if (in.buffer[to - 1] == '\'') to--;
        int figures = findLast(ascii("(cr="), from, to);
        int depth = 0;
        for (Plan.Step step : cursor.plan.steps) if (step.id == parent) depth = step.depth + 1;
        String operation = new String(in.buffer, from, (figures < 0 ? to : figures) - from, StandardCharsets.UTF_8).strip();
        Plan.Step step = new Plan.Step(id, parent, depth, field("obj=", at), operation,
                figures < 0 ? -1 : fieldOr("cost=", figures, -1), figures < 0 ? -1 : fieldOr("card=", figures, -1));
        step.rows = field("cnt=", at);
        if (figures >= 0) {
            step.query = field("cr=", figures);
            step.disk = field("pr=", figures);
            step.writes = field("pw=", figures);
            step.time = field("time=", figures);
        }
        cursor.plan.steps.add(step);
    }

    private void finishPlan(Cursor cursor) {
        if (cursor.plan == null) return;
        session.statements.get(cursor.statement).addPlan(cursor.plan);
        cursor.plan = null;
    }

    // ---- Who and when

    private void star() {
        String line = new String(in.buffer, in.start + STARS.length, in.end - in.start - STARS.length, StandardCharsets.UTF_8).strip();
        if (line.startsWith("SESSION ID:")) session.sessionId = first(session.sessionId, line);
        else if (line.startsWith("SERVICE NAME:")) session.service = first(session.service, line);
        else if (line.startsWith("MODULE NAME:")) session.module = first(session.module, line);
        else if (line.startsWith("ACTION NAME:")) session.action = first(session.action, line);
        else if (line.startsWith("CLIENT ID:")) session.clientId = first(session.clientId, line);
        else if (line.startsWith("TRACE CONTINUED FROM FILE")) {
            if (file > 0) return;
            if (splitFrom(line)) session.warnings.add(PART_WAY);
            else renamed = true;
        } else if (line.startsWith("DUMP FILE SIZE IS LIMITED")) session.warnings.add("The trace was cut short by MAX_DUMP_FILE_SIZE.");
        if (clockKnown) return;
        int space = line.lastIndexOf(") ");
        String stamp = space >= 0 && line.indexOf(':') < space && line.indexOf('(') < space && !Character.isDigit(line.charAt(0)) ? line.substring(space + 2) : line;
        int container = stamp.indexOf(" (");
        if (container > 0) {
            if (session.container.isEmpty()) session.container = stamp.substring(container + 2, stamp.length() - 1).replaceAll("\\(\\d+\\)$", "");
            stamp = stamp.substring(0, container);
        }
        if (stamp.length() < 19 || !Character.isDigit(stamp.charAt(0))) return;
        try {
            // Leave off the time zone: times are shown as the database wrote them.
            String local = stamp.length() > 26 && stamp.charAt(10) == 'T' ? stamp.substring(0, 26) : stamp.replace(' ', 'T');
            LocalDateTime time = LocalDateTime.parse(local);
            pendingClock = time.toEpochSecond(ZoneOffset.UTC) * 1_000_000L + time.getNano() / 1000;
        } catch (DateTimeParseException notATime) {
            // Some other line that starts with stars.
        }
    }

    private static String first(String known, String line) {
        if (!known.isEmpty()) return known;
        int from = line.indexOf('('), to = line.lastIndexOf(')');
        return from < 0 || to <= from ? "" : line.substring(from + 1, to);
    }

    /** The trace clock counts from a different moment in each version. A dated line is written just before the record that follows it. */
    private void clock(long value) {
        if (clockKnown || value <= 0 || pendingClock == Long.MIN_VALUE) return;
        session.clockOffset = pendingClock - value;
        clockKnown = true;
    }

    /** Whether this file is the next part of a long trace. Oracle names the parts before it X_1, X_2 and so on, where this one is X. */
    private boolean splitFrom(String line) {
        if (originalName.isEmpty()) return true;
        String before = baseName(line.substring("TRACE CONTINUED FROM FILE".length()).replace("***", ""));
        return before.startsWith(originalName + "_") && before.substring(originalName.length() + 1).matches("\\d+");
    }
    private static String baseName(String path) {
        String name = path.strip();
        return name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).replaceFirst("\\.trc$", "");
    }

    private void header() {
        byte first = in.buffer[in.start];
        if (first != 'O' && first != 'I' && first != 'N' && first != 'D' && first != 'T') return;
        String line = new String(in.buffer, in.start, in.end - in.start, StandardCharsets.UTF_8);
        if (line.startsWith("Oracle ") && line.contains("Release") && session.database.isEmpty()) session.database = line.strip();
        else if (line.startsWith("Trace file ") && file == 0 && originalName.isEmpty()) originalName = baseName(line.substring(11));
        else if (line.startsWith("Instance name:")) session.instance = line.substring(14).strip();
        else if (line.startsWith("Node name:")) session.host = line.substring(10).strip();
    }

    // ---- Bytes

    /** Reads "c=1,e=2,p=3..." into the fields above. The names are matched whole, so r= is never found inside cr=. */
    private void fields(int at) {
        c = e = p = cr = cu = r = mis = tim = 0;
        dep = 0;
        byte[] b = in.buffer;
        int end = in.end;
        while (at < end) {
            byte ch = b[at];
            if (ch < 'a' || ch > 'z') {
                at++;
                continue;
            }
            int name = 0;
            while (at < end && b[at] >= 'a' && b[at] <= 'z') name = name << 8 | b[at++];
            if (at >= end || b[at] != '=') continue;
            long value = 0;
            boolean negative = ++at < end && b[at] == '-';
            if (negative) at++;
            while (at < end && b[at] >= '0' && b[at] <= '9') value = value * 10 + b[at++] - '0';
            if (negative) value = -value;
            switch (name) {
                case 'c' -> c = value;
                case 'e' -> e = value;
                case 'p' -> p = value;
                case 'r' -> r = value;
                case 'c' << 8 | 'r' -> cr = value;
                case 'c' << 8 | 'u' -> cu = value;
                case 'm' << 16 | 'i' << 8 | 's' -> mis = value;
                case 'd' << 16 | 'e' << 8 | 'p' -> dep = (int) Math.max(0, Math.min(value, children.length - 2));
                case 't' << 16 | 'i' << 8 | 'm' -> tim = value;
                default -> { }
            }
        }
        if (tim == 0) tim = lastTim;
    }

    private WaitEvent event(int from, int to) {
        byte[] b = in.buffer;
        int hash = 0;
        for (int i = from; i < to; i++) hash = hash * 31 + b[i];
        int mask = events.length - 1, slot = (hash ^ hash >>> 16) & mask;
        while (eventNames[slot] != null) {
            if (eventNames[slot].length == to - from && matches(b, from, eventNames[slot])) return events[slot];
            slot = slot + 1 & mask;
        }
        WaitEvent event = WaitEvent.named(new String(b, from, to - from, StandardCharsets.UTF_8));
        eventNames[slot] = Arrays.copyOfRange(b, from, to);
        events[slot] = event;
        if (++eventCount > events.length / 2) growEvents();
        return event;
    }

    private void growEvents() {
        byte[][] names = eventNames;
        WaitEvent[] known = events;
        eventNames = new byte[names.length * 2][];
        events = new WaitEvent[names.length * 2];
        int mask = events.length - 1;
        for (int i = 0; i < names.length; i++) {
            if (names[i] == null) continue;
            int hash = 0;
            for (byte value : names[i]) hash = hash * 31 + value;
            int slot = (hash ^ hash >>> 16) & mask;
            while (eventNames[slot] != null) slot = slot + 1 & mask;
            eventNames[slot] = names[i];
            events[slot] = known[i];
        }
    }

    private long field(String name, int from) {
        return fieldOr(name, from, 0);
    }

    private long fieldOr(String name, int from, long missing) {
        byte[] key = ascii(name);
        int at = find(key, from, in.end);
        while (at > from && key[0] != ' ' && in.buffer[at - 1] >= 'a' && in.buffer[at - 1] <= 'z') at = find(key, at + 1, in.end);
        return at < 0 ? missing : number(at + key.length);
    }

    private long number(int at) {
        byte[] b = in.buffer;
        while (at < in.end && b[at] == ' ') at++;
        boolean negative = at < in.end && b[at] == '-';
        if (negative) at++;
        long value = 0;
        while (at < in.end && b[at] >= '0' && b[at] <= '9') value = value * 10 + b[at++] - '0';
        return negative ? -value : value;
    }

    private int skipNumber(int at) {
        while (at < in.end && in.buffer[at] != ':') at++;
        return at;
    }

    private boolean starts(byte[] prefix) {
        return in.end - in.start >= prefix.length && matches(in.buffer, in.start, prefix);
    }

    private static boolean matches(byte[] b, int at, byte[] expected) {
        return Arrays.equals(b, at, at + expected.length, expected, 0, expected.length);
    }

    private int find(byte[] key, int from, int to) {
        byte[] b = in.buffer;
        outer:
        for (int i = from; i <= to - key.length; i++) {
            for (int j = 0; j < key.length; j++) if (b[i + j] != key[j]) continue outer;
            return i;
        }
        return -1;
    }

    private int findLast(byte[] key, int from, int to) {
        for (int i = to - key.length; i >= from; i--) if (matches(in.buffer, i, key)) return i;
        return -1;
    }

    /** Databases write their own character set; try the usual one, then one that can't fail. */
    private static String decode(byte[] text) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(text)).toString();
        } catch (CharacterCodingException other) {
            return new String(text, StandardCharsets.ISO_8859_1);
        }
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
