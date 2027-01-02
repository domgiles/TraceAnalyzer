package com.dom.traceanalyzer.collect;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.regex.Pattern;

/**
 * Collects over one ordinary connection, using DBMS_MONITOR and the views over the trace directory, so nobody needs a login on the server.
 * It works on the instance it's connected to.
 */
public final class OracleCollector implements Collector {
    private static final int SHORT = 60_000, LONG = 15 * 60_000, BATCH = 500;
    private static final int NO_SUCH_SESSION = 30;
    private static final Set<Integer> NOT_ALLOWED = Set.of(942, 1031, 6550, 41900);
    private static final Set<Integer> ALREADY_ON = Set.of(13851, 13853);
    private static final Set<Integer> NOT_ON = Set.of(13850, 13852);

    private final Database database;
    private final String password;
    private Connection connection;
    private String self = "", instance = "", host = "", banner = "";
    private boolean sqlText;

    private volatile Target target;
    /** What was traced, kept for fetching once it has stopped. */
    private Target lastTarget;
    /** The database's clock just before tracing began. */
    private String since;
    /** The last line of each file that was there already. */
    private final Map<String, Long> before = new HashMap<>();
    /** Files written by sessions that were traced, and by ones that can't have been. */
    private final Set<String> ours = new LinkedHashSet<>(), others = new HashSet<>();
    private Thread hook;

    public OracleCollector(Database database, String password) throws SQLException {
        this.database = database;
        this.password = Database.resolve(password);
        connect();
    }

    private void connect() throws SQLException {
        Properties properties = new Properties();
        String user = database.user().strip(), lower = user.toLowerCase(Locale.ROOT);
        if (lower.endsWith(" as sysdba")) {
            user = user.substring(0, user.length() - 10).strip();
            properties.setProperty("internal_logon", "sysdba");
        } else if (lower.equals("sys")) properties.setProperty("internal_logon", "sysdba");
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("oracle.net.CONNECT_TIMEOUT", "10000");
        properties.setProperty("oracle.jdbc.fanEnabled", "false");
        properties.setProperty("v$session.program", "Trace Analyzer");
        Connection fresh = DriverManager.getConnection("jdbc:oracle:thin:@" + database.connect().strip(), properties);
        try {
            fresh.setNetworkTimeout(Runnable::run, SHORT);
            try (Statement statement = fresh.createStatement(); ResultSet row = statement.executeQuery(
                "select sys_context('userenv','sid'), sys_context('userenv','instance_name'), sys_context('userenv','server_host') from dual")) {
                row.next();
                self = row.getString(1);
                instance = Objects.toString(row.getString(2), "");
                host = Objects.toString(row.getString(3), "");
            }
            banner = fresh.getMetaData().getDatabaseProductVersion().lines().findFirst().orElse("").strip();
        } catch (SQLException e) {
            fresh.close();
            throw e;
        }
        connection = fresh;
    }

    // -- What's allowed ---------------------------------------------------------

    @Override public Access check() throws SQLException {
        List<String> see = new ArrayList<>(), trace = new ArrayList<>(), fetch = new ArrayList<>();
        if (!can("select 1 from v$session where 1 = 0")) see.add(grant("select", "v_$session"));
        if (!can("select 1 from v$process where 1 = 0")) see.add(grant("select", "v_$process"));
        // Compiles only for someone who may run it, and does nothing.
        if (!can("begin if false then dbms_monitor.session_trace_disable; end if; end;")) trace.add(grant("execute", "dbms_monitor"));
        if (!can("select 1 from dba_enabled_traces where 1 = 0")) trace.add(grant("select", "dba_enabled_traces"));
        if (!can("select 1 from v$diag_trace_file where 1 = 0")) fetch.add(grant("select", "v_$diag_trace_file"));
        if (!can("select 1 from v$diag_trace_file_contents where 1 = 0")) fetch.add(grant("select", "v_$diag_trace_file_contents"));
        sqlText = can("select 1 from v$sql where 1 = 0");
        String limit = "";
        if (can("select 1 from v$parameter where 1 = 0")) try (Statement statement = connection.createStatement();
            ResultSet row = statement.executeQuery("select value from v$parameter where name = 'max_dump_file_size'")) {
            if (row.next() && row.getString(1) != null && !row.getString(1).equalsIgnoreCase("unlimited")) limit = row.getString(1);
        }
        DatabaseMetaData about = connection.getMetaData();
        int major = about.getDatabaseMajorVersion(), minor = about.getDatabaseMinorVersion();
        if (major < 12 || major == 12 && minor < 2) throw new SQLException("Collecting needs Oracle Database 12.2 or later, and this is " + major + "." + minor + ".");
        return new Access(banner, List.of(new Ability("See what\u2019s running", "Sessions, and the trace file each one writes to", see),
            new Ability("Switch tracing on and off", "DBMS_MONITOR, and a check for anything left on", trace),
            new Ability("Fetch the trace files", "Over this connection, so you don\u2019t need to log on to the server", fetch)),
            see.isEmpty() && trace.isEmpty() ? leftovers() : List.of(), limit);
    }
    private String grant(String privilege, String on) {
        String user = database.user().strip();
        return "grant " + privilege + " on sys." + on + " to " + user + ";";
    }
    private boolean can(String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
            return true;
        } catch (SQLException e) {
            if (NOT_ALLOWED.contains(e.getErrorCode())) return false;
            throw e;
        }
    }
    private List<Leftover> leftovers() throws SQLException {
        List<Leftover> found = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("select trace_type, primary_id, qualifier_id1, qualifier_id2 from dba_enabled_traces")) {
            while (row.next()) {
                String type = row.getString(1), first = Objects.toString(row.getString(2), ""), module = Objects.toString(row.getString(3), "");
                switch (type) {
                    case "CLIENT_ID" -> found.add(new Leftover("Client identifier " + first, new Target.Client(first)));
                    case "SERVICE" -> found.add(new Leftover("Service " + first, new Target.Application(first, "")));
                    case "SERVICE_MODULE" -> found.add(new Leftover("Service " + first + ", module " + module, new Target.Application(first, module)));
                    // Nothing this can switch off itself, but worth knowing about.
                    default -> found.add(new Leftover(type.equals("DATABASE") ? "The whole database" : "Service " + first + ", module " + module + ", action " + row.getString(4), null));
                }
            }
        }
        for (Running each : sessions()) if (each.traced()) found.add(new Leftover("Session " + each.id() + ", " + each.user(), new Target.Sessions(List.of(each))));
        return found;
    }

    // -- Who's there ------------------------------------------------------------

    @Override public List<Running> sessions() throws SQLException {
        String sql = "select s.sid, s.serial#, s.username, s.program, s.module, s.machine, s.service_name, s.client_identifier, s.status, s.state, s.wait_class, s.event, "
            + "s.last_call_et, s.sql_trace, p.tracefile, s.sql_id" + (sqlText ? ", (select q.sql_text from v$sql q where q.sql_id = s.sql_id and rownum = 1)" : "")
            + " from v$session s join v$process p on p.addr = s.paddr where s.type = 'USER' and s.username is not null and s.sid <> " + self + " order by s.sid";
        List<Running> found = new ArrayList<>();
        try (Statement statement = connection.createStatement()) {
            statement.setFetchSize(200);
            try (ResultSet row = statement.executeQuery(sql)) {
                while (row.next()) {
                    boolean active = "ACTIVE".equals(row.getString(9)), waiting = "WAITING".equals(row.getString(10));
                    String kind = Objects.toString(row.getString(11), "Other"), event = Objects.toString(row.getString(12), "");
                    String activity = !active || waiting && kind.equals("Idle") ? "Idle" : waiting ? kind : "CPU";
                    String doing = !active || event.equals("SQL*Net message from client") && waiting ? "Waiting for the application" : waiting ? event : "On CPU";
                    String text = sqlText ? row.getString(17) : null;
                    found.add(new Running(row.getInt(1), row.getInt(2), row.getString(3), clean(row.getString(4)), clean(row.getString(5)), clean(row.getString(6)),
                        clean(row.getString(7)), clean(row.getString(8)), activity, doing, row.getLong(13), text != null ? text.replaceAll("\\s+", " ").strip() : clean(row.getString(16)),
                        fileName(row.getString(15)), "ENABLED".equals(row.getString(14))));
                }
            }
        }
        return found;
    }
    private static String clean(String text) {
        return text == null ? "" : text.replace("\0", "").strip();
    }
    private static String fileName(String path) {
        return path == null ? "" : path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
    }

    // -- Tracing ----------------------------------------------------------------

    @Override public void start(Target wanted, Options options) throws SQLException {
        if (target != null) throw new IllegalStateException("Already tracing");
        List<Running> now = sessions();
        ours.clear();
        others.clear();
        before.clear();
        if (wanted instanceof Target.Sessions some) for (Running each : some.sessions()) {
            Running found = now.stream().filter(one -> one.sid() == each.sid() && one.serial() == each.serial()).findFirst()
                .orElseThrow(() -> new SQLException("Session " + each.id() + " has disconnected. Pick another one."));
            if (found.traced()) throw new SQLException("Session " + each.id() + " is already being traced, maybe by somebody else. Go back and connect again to see it.");
        }
        note(wanted, now);
        since = one("select to_char(systimestamp, 'YYYY-MM-DD HH24:MI:SS.FF3 TZH:TZM') from dual");
        // Files that have only just been finished with look new when it comes to fetching, so they count as well.
        Set<String> there = new LinkedHashSet<>(ours);
        there.addAll(written(10));
        List<String> files = new ArrayList<>(there);
        for (int from = 0; from < files.size(); from += BATCH) {
            List<String> some = files.subList(from, Math.min(files.size(), from + BATCH));
            try (PreparedStatement statement = connection.prepareStatement("select trace_filename, max(line_number) from v$diag_trace_file_contents where trace_filename in ("
                + String.join(",", Collections.nCopies(some.size(), "?")) + ") group by trace_filename")) {
                for (int i = 0; i < some.size(); i++) statement.setString(i + 1, some.get(i));
                try (ResultSet row = statement.executeQuery()) {
                    while (row.next()) before.put(row.getString(1), row.getLong(2));
                }
            }
        }
        // From here on, leaving in a hurry still switches it off.
        target = wanted;
        lastTarget = wanted;
        hook = new Thread(this::leave, "stop-tracing");
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            String how = "waits => true, binds => " + options.binds() + (options.plans() ? ", plan_stat => 'all_executions'" : "");
            if (wanted instanceof Target.Sessions some) for (Running each : some.sessions()) call("dbms_monitor.session_trace_enable(session_id => ?, serial_num => ?, " + how + ")", each.sid(), each.serial());
            else if (wanted instanceof Target.Application all) {
                if (all.module().isEmpty()) call("dbms_monitor.serv_mod_act_trace_enable(service_name => ?, " + how + ")", all.service());
                else call("dbms_monitor.serv_mod_act_trace_enable(service_name => ?, module_name => ?, " + how + ")", all.service(), all.module());
            } else call("dbms_monitor.client_id_trace_enable(client_id => ?, " + how + ")", ((Target.Client) wanted).id());
        } catch (SQLException e) {
            if (ALREADY_ON.contains(e.getErrorCode())) { // It's somebody else's, so it isn't ours to stop.
                done();
                throw new SQLException("That\u2019s already being traced, maybe by somebody else. Go back and connect again to see it.", e);
            }
            try { stop(); }
            catch (SQLException also) { e.addSuppressed(also); }
            throw e.getErrorCode() == NO_SUCH_SESSION ? new SQLException("A session disconnected before tracing could start, so nothing is being traced.", e) : e;
        }
    }
    private void note(Target wanted, List<Running> now) {
        for (Running each : now) {
            if (wanted.covers(each) || wanted instanceof Target.Client || wanted instanceof Target.Application all && all.service().equals(each.service())) ours.add(each.file());
            else others.add(each.file());
        }
    }

    @Override public Watch watch() throws SQLException {
        Target wanted = target;
        if (wanted == null) return new Watch(List.of(), 0);
        List<Running> now = sessions();
        note(wanted, now);
        List<Running> covered = now.stream().filter(wanted::covers).toList();
        return new Watch(covered, wanted instanceof Target.Sessions some ? some.sessions().size() - covered.size() : 0);
    }

    @Override public synchronized void stop() throws SQLException {
        Target was = target;
        if (was == null) return;
        try {
            off(was);
        } catch (SQLException e) {
            if (connection.isValid(5)) throw e;
            reconnect();
            off(was);
        }
        done();
    }
    private void reconnect() throws SQLException {
        try { connection.abort(Runnable::run); }
        catch (SQLException e) { /* It was broken anyway. */ }
        connect();
    }
    private void done() {
        target = null;
        Thread was = hook;
        hook = null;
        if (was == null || was == Thread.currentThread()) return;
        try { Runtime.getRuntime().removeShutdownHook(was); }
        catch (IllegalStateException e) { /* Already on the way out. */ }
    }

    @Override public void switchOff(Leftover leftover) throws SQLException {
        if (leftover.target() == null) throw new SQLException("That has to be switched off by a DBA.");
        off(leftover.target());
    }

    /** Switches it off, then looks to see that it is. */
    private void off(Target was) throws SQLException {
        if (was instanceof Target.Sessions some) {
            SQLException failed = null;
            for (Running each : some.sessions()) try {
                call("dbms_monitor.session_trace_disable(session_id => ?, serial_num => ?)", each.sid(), each.serial());
            } catch (SQLException e) {
                if (e.getErrorCode() != NO_SUCH_SESSION) failed = e; // Carry on with the rest.
            }
            if (failed != null) throw failed;
            for (Running each : sessions()) if (each.traced() && was.covers(each)) throw new SQLException("Session " + each.id() + " is still being traced.");
            return;
        }
        try {
            if (was instanceof Target.Application all) {
                if (all.module().isEmpty()) call("dbms_monitor.serv_mod_act_trace_disable(service_name => ?)", all.service());
                else call("dbms_monitor.serv_mod_act_trace_disable(service_name => ?, module_name => ?)", all.service(), all.module());
            } else call("dbms_monitor.client_id_trace_disable(client_id => ?)", ((Target.Client) was).id());
        } catch (SQLException e) {
            if (!NOT_ON.contains(e.getErrorCode())) throw e;
        }
        if (leftovers().stream().anyMatch(each -> was.equals(each.target()))) throw new SQLException("Tracing is still on.");
    }
    private void call(String procedure, Object... values) throws SQLException {
        try (CallableStatement statement = connection.prepareCall("begin " + procedure + "; end;")) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            statement.execute();
        }
    }
    private String one(String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(sql)) {
            row.next();
            return row.getString(1);
        }
    }

    // -- Bringing it back -------------------------------------------------------

    @Override public List<Path> fetch(Path folder, DoubleConsumer progress, BooleanSupplier cancelled) throws SQLException, IOException {
        if (since == null) throw new IllegalStateException("Nothing has been traced");
        connection.setNetworkTimeout(Runnable::run, LONG);
        try {
            Map<String, Long> wanted = wanted();
            List<Path> files = new ArrayList<>();
            int done = 0;
            for (Map.Entry<String, Long> each : wanted.entrySet()) {
                Path file = copy(folder, each.getKey(), each.getValue(), cancelled);
                if (file != null) files.add(file);
                progress.accept(++done / (double) wanted.size());
            }
            return files;
        } finally {
            if (!connection.isClosed()) connection.setNetworkTimeout(Runnable::run, SHORT);
        }
    }

    /**
     * The files written since tracing began, with the last line in each to leave out. Going by the directory finds sessions that came and
     * went between looks, and the parts of a long trace, which Oracle calls X_1, X_2 and so on, where the last is X.
     */
    private Map<String, Long> wanted() throws SQLException {
        boolean picked = lastTarget instanceof Target.Sessions;
        Map<String, List<String>> parts = new TreeMap<>();
        for (String name : written(2)) {
            String base = base(name, ours);
            if (base == null) {
                if (picked || !name.contains("_ora_") || base(name, others) != null) continue;
                base = name;
            }
            parts.computeIfAbsent(base, key -> new ArrayList<>()).add(name);
        }
        Map<String, Long> wanted = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> each : parts.entrySet()) {
            each.getValue().sort(Comparator.comparingInt(name -> part(name, each.getKey())));
            // Whatever the file was called when tracing began, it's the earliest of these now.
            boolean first = true;
            for (String name : each.getValue()) {
                wanted.put(name, first ? before.getOrDefault(each.getKey(), 0L) : 0L);
                first = false;
            }
        }
        return wanted;
    }
    /** Files changed since tracing began, or up to a few seconds before. */
    private List<String> written(int earlier) throws SQLException {
        List<String> written = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("select trace_filename from v$diag_trace_file where modify_time >= to_timestamp_tz(?, 'YYYY-MM-DD HH24:MI:SS.FF3 TZH:TZM') - numtodsinterval(?, 'second')")) {
            statement.setString(1, since);
            statement.setInt(2, earlier);
            try (ResultSet row = statement.executeQuery()) {
                while (row.next()) written.add(row.getString(1));
            }
        }
        return written;
    }
    private static final Pattern PART = Pattern.compile("(.+)_\\d+\\.trc");
    /** The file this is, or is an earlier part of, among those given; or null. */
    static String base(String name, Set<String> among) {
        if (among.contains(name)) return name;
        var match = PART.matcher(name);
        return match.matches() && among.contains(match.group(1) + ".trc") ? match.group(1) + ".trc" : null;
    }
    static int part(String name, String base) {
        if (name.equals(base)) return Integer.MAX_VALUE;
        try {
            return Integer.parseInt(name.substring(base.length() - 3, name.length() - 4));
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE - 1;
        }
    }

    /** Null, leaving nothing behind, when there's no SQL trace in it. */
    private Path copy(Path folder, String name, long after, BooleanSupplier cancelled) throws SQLException, IOException {
        Path file = folder.resolve(fileName(name));
        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        Files.createDirectories(folder);
        // There may be real data in these, so they're for their owner only.
        if (posix) Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        boolean keep = false;
        try (PreparedStatement statement = connection.prepareStatement("select line_number, payload from v$diag_trace_file_contents where trace_filename = ? order by line_number");
             Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.append("Trace file ").append(name).append('\n').append(banner).append('\n');
            out.append("Node name:\t").append(host).append('\n').append("Instance name: ").append(instance).append("\n\n");
            Extract extract = new Extract(out, after);
            statement.setString(1, name);
            statement.setFetchSize(2000);
            try (ResultSet row = statement.executeQuery()) {
                for (int i = 0; row.next(); i++) {
                    if (i % 1000 == 0 && cancelled.getAsBoolean()) throw new CancellationException();
                    extract.line(row.getLong(1), row.getString(2));
                }
            }
            keep = extract.traced();
        } finally {
            if (!keep) Files.deleteIfExists(file);
        }
        return keep ? file : null;
    }

    Connection connectionForTests() { return connection; }

    // -- Leaving ----------------------------------------------------------------

    /** The program is being closed with tracing still on. */
    private void leave() {
        Target was = target;
        if (was == null) return;
        try {
            stop();
        } catch (SQLException e) {
            System.err.println("Tracing may still be on. To switch it off, run:\n" + String.join("\n", was.off()));
        }
    }
    @Override public void close() {
        leave();
        done();
        try { connection.close(); }
        catch (SQLException e) { /* It's finished with either way. */ }
    }
}
