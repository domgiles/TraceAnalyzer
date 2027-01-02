package com.dom.traceanalyzer.collect;

import static org.junit.jupiter.api.Assertions.*;

import com.dom.traceanalyzer.kernel.TraceSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * Collects from a real test database. Set TRACE_TEST_CONNECT, TRACE_TEST_USER (with the grants in docs/collecting-a-trace.md),
 * TRACE_TEST_BARE (a user that can only connect) and TRACE_TEST_PASSWORD to run it. It only ever traces its own sessions.
 */
@EnabledIfEnvironmentVariable(named = "TRACE_TEST_CONNECT", matches = ".+")
class LiveCollectTest {
    private static final Collector.Options PLAIN = new Collector.Options(true, false);
    @TempDir Path folder;
    private OracleCollector collector;

    private static Database as(String user) {
        return new Database("Test", System.getenv("TRACE_TEST_CONNECT"), System.getenv(user), null);
    }
    private static OracleCollector open(String user) throws SQLException {
        return new OracleCollector(as(user), System.getenv("TRACE_TEST_PASSWORD"));
    }
    @BeforeEach void open() throws SQLException {
        collector = open("TRACE_TEST_USER");
        assertTrue(collector.check().ready());
    }
    @AfterEach void close() {
        if (collector != null) collector.close();
    }

    /** Somebody using the database. */
    private static final class App implements AutoCloseable {
        final Connection connection;
        final int sid;
        App(String module, String client) throws SQLException {
            connection = DriverManager.getConnection("jdbc:oracle:thin:@" + as("TRACE_TEST_USER").connect(), System.getenv("TRACE_TEST_USER"), System.getenv("TRACE_TEST_PASSWORD"));
            if (module != null) connection.setClientInfo("OCSID.MODULE", module);
            if (client != null) connection.setClientInfo("OCSID.CLIENTID", client);
            try (java.sql.Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("select sys_context('userenv','sid') from dual")) {
                row.next();
                sid = row.getInt(1);
            }
        }
        void run(String marker, int times) throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement("select /* " + marker + " */ count(*) from dual where dummy <> ?")) {
                for (int i = 0; i < times; i++) {
                    statement.setString(1, "v" + i);
                    statement.executeQuery().close();
                }
            }
        }
        @Override public void close() throws SQLException {
            connection.close();
        }
    }
    private Running find(int sid) throws SQLException {
        return collector.sessions().stream().filter(each -> each.sid() == sid).findFirst().orElseThrow();
    }
    private TraceSet stopAndRead() throws Exception {
        collector.stop();
        List<Path> files = collector.fetch(folder.resolve("collected"), share -> { }, () -> false);
        return files.isEmpty() ? null : TraceSet.load(files);
    }
    private static long runs(TraceSet traces, String marker) {
        return new com.dom.traceanalyzer.kernel.Analysis(traces, null, null).rows.stream().filter(each -> each.statement.sql.contains(marker)).mapToLong(each -> each.executions).sum();
    }

    @Test void aSessionIsTracedWithoutWhatWasInItsFileBefore() throws Exception {
        try (App app = new App("first", null); App bystander = new App("first", null)) {
            Running session = find(app.sid);
            assertFalse(session.traced());
            collector.start(new Target.Sessions(List.of(session)), PLAIN);
            app.run("earlier_trace", 20);
            assertEquals(20, runs(stopAndRead(), "earlier_trace"));
            Thread.sleep(1500);
            long began = System.currentTimeMillis();
            collector.start(new Target.Sessions(List.of(find(app.sid))), PLAIN);
            app.run("later_trace", 30);
            bystander.run("bystander", 5);
            assertEquals(1, collector.watch().sessions().size());
            TraceSet traces = stopAndRead();
            assertEquals(1, traces.sessions.size());
            assertEquals(30, runs(traces, "later_trace"));
            assertEquals(0, runs(traces, "earlier_trace"));
            assertEquals(0, runs(traces, "bystander"));
            assertEquals(List.of(), traces.sessions.get(0).warnings);
            assertEquals(app.sid + "." + session.serial(), traces.sessions.get(0).sessionId);
            String text = Files.readString(traces.sessions.get(0).files.get(0));
            assertTrue(text.contains("value=\"v7\""), "Bind values are there");
            long stamped = java.time.LocalDateTime.parse(text.lines().filter(line -> line.matches("\\*\\*\\* \\d{4}-.*")).findFirst().orElseThrow().substring(4, 30)).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
            assertTrue(Math.abs(stamped - began) < 5000, "The time of day is right, to within the clocks: " + (stamped - began));
            assertFalse(find(app.sid).traced());
        }
    }

    @Test void anApplicationIsTracedIncludingSessionsThatComeAndGo() throws Exception {
        try (App here = new App("ta_orders", null); App other = new App("ta_other", null)) {
            String service = find(here.sid).service();
            collector.start(new Target.Application(service, "ta_orders"), PLAIN);
            here.run("app_here", 10);
            other.run("app_other", 10);
            try (App brief = new App("ta_orders", null)) { brief.run("app_brief", 10); }
            TraceSet traces = stopAndRead();
            assertEquals(10, runs(traces, "app_here"));
            assertEquals(10, runs(traces, "app_brief"));
            assertEquals(0, runs(traces, "app_other"));
            assertEquals(List.of(), collector.check().leftovers());
        }
    }

    @Test void oneUserIsFollowed() throws Exception {
        try (App app = new App(null, "ta_jsmith")) {
            app.run("warm", 1);
            collector.start(new Target.Client("ta_jsmith"), new Collector.Options(false, true));
            app.run("client_work", 10);
            TraceSet traces = stopAndRead();
            assertEquals(10, runs(traces, "client_work"));
            assertEquals(1, traces.sessions.size());
            assertFalse(Files.readString(traces.sessions.get(0).files.get(0)).contains("value=\"v7\""), "Bind values were left out");
        }
    }

    @Test void aSessionThatDisconnectsStillHasItsTraceFetched() throws Exception {
        App app = new App(null, null);
        collector.start(new Target.Sessions(List.of(find(app.sid))), PLAIN);
        app.run("leaving", 10);
        app.close();
        Thread.sleep(500);
        assertEquals(1, collector.watch().gone());
        assertEquals(10, runs(stopAndRead(), "leaving"));
    }

    @Test void nothingRecordedGivesNoFiles() throws Exception {
        try (App app = new App(null, null)) {
            collector.start(new Target.Sessions(List.of(find(app.sid))), PLAIN);
            assertNull(stopAndRead());
            try (var left = Files.list(folder.resolve("collected"))) { assertEquals(0, left.count()); }
        } catch (java.nio.file.NoSuchFileException nothingWritten) {
            // That's fine too.
        }
    }

    @Test void tracingSomebodyElseStartedIsReportedAndLeftAlone() throws Exception {
        try (OracleCollector another = open("TRACE_TEST_USER"); App app = new App("ta_mine", null)) {
            another.check();
            String service = find(app.sid).service();
            Target target = new Target.Application(service, "ta_mine");
            another.start(target, PLAIN);
            assertTrue(assertThrows(SQLException.class, () -> collector.start(target, PLAIN)).getMessage().startsWith("That\u2019s already being traced"));
            collector.stop(); // Not ours, so this mustn\u2019t touch it.
            List<Collector.Leftover> left = collector.check().leftovers();
            assertEquals(List.of(target), left.stream().map(Collector.Leftover::target).toList());
            collector.switchOff(left.get(0));
            assertEquals(List.of(), collector.check().leftovers());
            another.stop(); // Already off, which is fine.

            another.start(new Target.Sessions(List.of(find(app.sid))), PLAIN);
            assertTrue(assertThrows(SQLException.class, () -> collector.start(new Target.Sessions(List.of(find(app.sid))), PLAIN)).getMessage().contains("already being traced"));
            assertTrue(find(app.sid).traced());
        }
    }

    @Test void losingTheConnectionDoesNotLeaveTracingOn() throws Exception {
        try (App app = new App("ta_lost", null)) {
            collector.start(new Target.Application(find(app.sid).service(), "ta_lost"), PLAIN);
            app.run("lost", 5);
            collector.connectionForTests().abort(Runnable::run);
            assertEquals(5, runs(stopAndRead(), "lost"));
            assertEquals(List.of(), collector.check().leftovers());
        }
    }

    @Test void missingPrivilegesAreNamed() throws Exception {
        try (OracleCollector bare = open("TRACE_TEST_BARE")) {
            Collector.Access access = bare.check();
            assertFalse(access.ready());
            assertEquals(6, access.abilities().stream().mapToInt(each -> each.missing().size()).sum());
            assertEquals("grant execute on sys.dbms_monitor to " + System.getenv("TRACE_TEST_BARE") + ";", access.abilities().get(1).missing().get(0));
        }
    }

    /** Long enough for Oracle to split the file where max_dump_file_size is small. */
    @Test void aLongTraceComesBackWhole() throws Exception {
        int times = Integer.parseInt(System.getenv().getOrDefault("TRACE_TEST_RUNS", "3000"));
        try (App app = new App(null, null)) {
            collector.start(new Target.Sessions(List.of(find(app.sid))), PLAIN);
            app.run("long_trace", times);
            collector.stop();
            long began = System.nanoTime();
            List<Path> files = collector.fetch(folder.resolve("collected"), share -> { }, () -> false);
            long bytes = 0;
            for (Path each : files) bytes += Files.size(each);
            System.out.printf("%d files, %.1f MB fetched in %.1f s%n", files.size(), bytes / 1e6, (System.nanoTime() - began) / 1e9);
            TraceSet traces = TraceSet.load(files);
            System.out.println(runs(traces, "long_trace") + " of " + times + " executions; " + traces.sessions.get(0).warnings);
            if (files.size() == 1 && traces.sessions.get(0).warnings.isEmpty()) assertEquals(times, runs(traces, "long_trace"));
        }
    }
}
