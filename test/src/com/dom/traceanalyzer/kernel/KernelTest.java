package com.dom.traceanalyzer.kernel;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KernelTest {
    @TempDir Path folder;

    private static String cursor(int number, int depth, String id, String sql) {
        return "=====================\nPARSING IN CURSOR #" + number + " len=" + sql.length() + " dep=" + depth + " uid=5 oct=3 lid=5 tim=1000 hv=1 ad='0' sqlid='" + id
                + "'\n" + sql + "\nEND OF STMT\n";
    }

    private Path file(String name, String text) throws IOException {
        return Files.writeString(folder.resolve(name), text);
    }

    private Session one(String text) throws IOException {
        return TraceSet.load(List.of(file("one.trc", text))).sessions.get(0);
    }

    @Test void rowsAreNotMistakenForConsistentGets() throws IOException {
        Session session = one(cursor(1, 0, "a", "select 1") + "FETCH #1:c=10,e=20,p=3,cr=40,cu=5,mis=1,r=6,dep=0,og=1,plh=7,tim=2000\n");
        Metrics fetch = session.statements.get(0).fetch;
        assertEquals(List.of(1L, 10L, 20L, 3L, 40L, 5L, 6L, 1L),
                List.of(fetch.count, fetch.cpu, fetch.elapsed, fetch.disk, fetch.query, fetch.current, fetch.rows, fetch.misses));
    }

    @Test void everyCallCountsForItsOwnCursorHoweverTheyInterleave() throws IOException {
        Session session = one(cursor(1, 0, "a", "select 1") + cursor(2, 0, "b", "select 2")
                + "EXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2000\nEXEC #2:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2010\n"
                + "FETCH #1:c=0,e=5,p=0,cr=1,cu=0,mis=0,r=10,dep=0,og=1,tim=2020\nFETCH #1:c=0,e=5,p=0,cr=1,cu=0,mis=0,r=3,dep=0,og=1,tim=2030\n"
                + "EXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2040\n");
        assertEquals(2, session.statements.get(0).execute.count);
        assertEquals(13, session.statements.get(0).fetch.rows);
        assertEquals(3, session.executions.size());
        assertEquals(2, session.executions.fetches(0));
        assertEquals(13, session.executions.rows(0));
    }

    @Test void sqlRunInsideACallIsTakenOutOfItOnce() throws IOException {
        Session session = one(cursor(1, 0, "outer", "begin p; end;") + cursor(2, 1, "inner", "select 2") + cursor(3, 2, "deep", "select 3")
                + "EXEC #3:c=5,e=10,p=0,cr=1,cu=0,mis=0,r=0,dep=2,og=1,tim=5000\n"
                + "EXEC #2:c=20,e=100,p=1,cr=30,cu=0,mis=0,r=0,dep=1,og=1,tim=5100\n"
                + "EXEC #1:c=50,e=1000,p=1,cr=35,cu=0,mis=0,r=1,dep=0,og=1,tim=5500\n");
        assertEquals(List.of(900L, 90L, 10L), session.statements.stream().map(s -> s.execute.elapsed).toList());
        assertEquals(1000, session.statements.get(0).inclusive.elapsed);
        assertEquals(1000, session.total().elapsed);
        assertEquals(35, session.total().query);
    }

    @Test void callsFromBeforeTheParentBeganAreNotTakenOutOfIt() throws IOException {
        Session session = one(cursor(2, 1, "inner", "select 2") + cursor(1, 0, "outer", "select 1")
                + "EXEC #2:c=0,e=700,p=0,cr=9,cu=0,mis=0,r=0,dep=1,og=1,tim=3000\nEXEC #1:c=0,e=100,p=0,cr=2,cu=0,mis=0,r=0,dep=0,og=1,tim=9000\n");
        assertEquals(100, session.statements.get(1).execute.elapsed);
        assertEquals(2, session.statements.get(1).execute.query);
    }

    @Test void waitsAreReadInOldAndNewFormats() throws IOException {
        Session session = one(cursor(1, 0, "a", "select 1") + "EXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2000\n"
                + "WAIT #1: nam='enq: TX - row lock contention' ela= 300 name|mode=1 usn<<16 | slot=2 sequence=3 obj#=4 tim=3000\n"
                + "WAIT #1: nam='enq: TX - row lock contention' ela=500 name|mode=1 usn<<16 | slot=2 sequence=3 obj#=4 tim=4000\n"
                + "WAIT #1: nam='PL/SQL lock timer' ela= 9000 duration=0 p2=0 p3=0 obj#=-1 tim=14000\n"
                + "WAIT #0: nam='log file sync' ela=70 buffer#=1 sync scn=2 p3=0 obj#=-1 tim=15000\n");
        Waits.Total lock = session.statements.get(0).waits.list().get(1);
        assertEquals(List.of("enq: TX - row lock contention", WaitClass.APPLICATION, 2L, 800L, 500L),
                List.of(lock.event().name, lock.event().waitClass, lock.count(), lock.time(), lock.longest()));
        assertEquals(870, session.waits().busyTime());
        assertEquals(800, session.executions.waited(0));
        assertEquals(1, session.sessionWaits.list().size());
    }

    @Test void aReusedCursorNumberMeansNewSql() throws IOException {
        String exec = "EXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2000\n";
        Session session = one(cursor(1, 0, "a", "select 1") + exec + "CLOSE #1:c=0,e=1,dep=0,type=0,tim=2001\n" + cursor(1, 0, "b", "select 2") + exec + exec);
        assertEquals(1, session.statements.get(0).execute.count);
        assertEquals(2, session.statements.get(1).execute.count);
    }

    @Test void plansBecomeTreesAndAddUp() throws IOException {
        String stat = "STAT #1 id=1 cnt=2 pid=0 pos=1 obj=0 op='NESTED LOOPS  (cr=7 pr=1 pw=0 str=1 time=90 dr=0 dw=0 us cost=3 size=9 card=4)'\n"
                + "STAT #1 id=2 cnt=2 pid=1 pos=1 obj=55 op='TABLE ACCESS FULL T (cr=7 pr=1 pw=0 time=80 us)'\n";
        Session session = one(cursor(1, 0, "a", "select 1") + stat + stat);
        Plan plan = session.statements.get(0).plans.get(0);
        assertEquals(1, session.statements.get(0).plans.size());
        assertEquals(2, plan.reported);
        Plan.Step scan = plan.steps.get(1);
        assertEquals(List.of("TABLE ACCESS FULL T", 1, 55L, 4L, 14L, 160L, -1L), List.of(scan.operation, scan.depth, scan.object, scan.rows, scan.query, scan.time, scan.cost));
        assertEquals(4, plan.steps.get(0).card);
    }

    @Test void tenGStatementsGetASqlId() throws IOException {
        String sql = "select privilege# from sysauth$ where (grantee#=:1 or grantee#=1) and privilege#>0";
        String trace = "PARSING IN CURSOR #1 len=82 dep=1 uid=0 oct=3 lid=0 tim=5 hv=%s ad='0'\n" + sql + "\nEND OF STMT\n";
        assertEquals("0k8522rmdzg4k", one(trace.formatted("3873422482")).statements.get(0).id);
        assertEquals("hash:99", one(trace.formatted("99")).statements.get(0).id);
    }

    @Test void sqlKeepsItsLinesAndCanHoldAnything() throws IOException {
        Statement statement = one("PARSING IN CURSOR #1 len=40 dep=0 uid=5 oct=47 lid=5 tim=5 hv=1 ad='0' sqlid='a'\r\nbegin\r\n\r\n=====================\r\nWAIT #1: x\r\nend;\r\nEND OF STMT\r\n")
                .statements.get(0);
        assertEquals("begin\n\n=====================\nWAIT #1: x\nend;", statement.sql.stripTrailing());
        assertEquals(SqlType.PLSQL, statement.type);
    }

    @Test void splitTracesAreReadInOrderAsOneSession() throws IOException {
        Path third = file("s_ora_1.trc", "*** TRACE CONTINUED FROM FILE /x/s_ora_1_2.trc ***\nFETCH #1:c=0,e=3,p=0,cr=0,cu=0,mis=0,r=3,dep=0,og=1,tim=4000\n");
        Path second = file("s_ora_1_2.trc", "*** TRACE CONTINUED FROM FILE /x/s_ora_1_1.trc ***\nFETCH #1:c=0,e=2,p=0,cr=0,cu=0,mis=0,r=2,dep=0,og=1,tim=3000\n");
        Path first = file("s_ora_1_1.trc", cursor(1, 0, "a", "select 1") + "EXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2000\n");
        file("deadlock.trc", "Deadlock graph:\n");
        TraceSet traces = TraceSet.load(List.of(folder));
        assertEquals(1, traces.sessions.size());
        assertEquals(List.of("s_ora_1_1.trc", "s_ora_1_2.trc", "s_ora_1.trc"), traces.sessions.get(0).files.stream().map(f -> f.getFileName().toString()).toList());
        assertEquals(5, traces.statements.get(0).fetch.rows);
        assertEquals(1, traces.ignored.size());
        assertTrue(traces.sessions.get(0).warnings.isEmpty());

        Session alone = TraceSet.load(List.of(third)).sessions.get(0);
        assertEquals("cursor:1", alone.statements.get(0).id);
        assertEquals(1, alone.warnings.size());
    }

    /** Setting TRACEFILE_IDENTIFIER starts a new file that points back at the old one, which has nothing in it unless tracing was already on. */
    @Test void anIdentifierDoesNotLookLikeAMissingPart() throws IOException {
        String header = "Trace file /x/s_ora_1_slow.trc\n*** TRACE CONTINUED FROM FILE /x/s_ora_1.trc ***\n";
        String query = cursor(1, 0, "a", "select 1") + "EXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2000\n";
        String unknown = "EXEC #2:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=1000\n";
        assertEquals(0, warnings(file("before.trc", header + query)));
        assertEquals(1, warnings(file("during.trc", header + unknown + query)));
        // The next part of a long trace, with and without an identifier of its own.
        assertEquals(1, warnings(file("split.trc", "Trace file /x/s_ora_1.trc\n*** TRACE CONTINUED FROM FILE /x/s_ora_1_2.trc ***\n" + query)));
        assertEquals(1, warnings(file("both.trc", "Trace file /x/s_ora_1_slow.trc\n*** TRACE CONTINUED FROM FILE /x/s_ora_1_slow_1.trc ***\n" + query)));
    }
    private static int warnings(Path trace) throws IOException {
        return TraceSet.load(List.of(trace)).sessions.get(0).warnings.size();
    }

    @Test void theSameSqlInTwoSessionsIsOneStatement() throws IOException {
        String text = cursor(1, 0, "a", "select 1") + "EXEC #1:c=0,e=10,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2000\n";
        TraceSet traces = TraceSet.load(List.of(file("x.trc", text), file("y.trc", text)));
        assertEquals(1, traces.statements.size());
        assertEquals(20, traces.statements.get(0).self().elapsed);
        assertEquals(10, traces.sessions.get(0).statements.get(0).self().elapsed);
    }

    @Test void detailComesBackFromTheFile() throws IOException {
        Session session = one("*** 2026-12-29T16:52:59.000000+00:00\n" + cursor(1, 0, "a", "select :1")
                + "PARSE #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=1999\nBINDS #1:\n\n Bind#0\n  oacdty=01 mxl=32\n  value=\"it's\"\n Bind#1\n  oacdty=02\n  value=12\n"
                + "EXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2000\n"
                + "BINDS #1:\n\n Bind#0\n  oacdty=01 mxl=32\n  value=\"second\"\n Bind#1\n  No oacdef for this bind.\nEXEC #1:c=0,e=1,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,tim=2100\n"
                + "ERROR #1:err=1400 tim=2101\n");
        assertEquals(List.of(new RawTrace.Bind(0, "it's"), new RawTrace.Bind(1, "12")), RawTrace.binds(session, 0));
        assertEquals(List.of(new RawTrace.Bind(0, "second"), new RawTrace.Bind(1, null)), RawTrace.binds(session, 1));
        assertTrue(RawTrace.lines(session, 0, 1).get(0).startsWith("PARSE #1"));
        assertEquals(1400, session.executions.error(1));
        assertEquals(1798563179_000_000L, session.clockOffset + 1000);
    }

    @Test void theTimelineKeepsEveryMicrosecondAsItWidens() {
        Timeline timeline = new Timeline();
        for (int i = 1; i <= 5000; i++) timeline.add(Timeline.CPU, i * 10_000L, i * 10_000L + 4_000, 4_000);
        double sum = 0;
        for (double slice : timeline.slices(Timeline.CPU, timeline.start(), timeline.end() + 1, 60)) sum += slice;
        assertEquals(20_000_000, sum, 60_000);
    }

    @Test void aRealLogonMatchesTkprof() throws IOException {
        Session session = TraceSet.load(List.of(Path.of("test/traces/logon_26ai.trc"))).sessions.get(0);
        long calls = 0;
        Metrics total = new Metrics();
        for (Statement s : session.statements) {
            calls += s.parse.count + s.execute.count + s.fetch.count;
            total.add(s.self());
        }
        // tkprof sys=yes, recursive and non-recursive totals together.
        assertEquals(List.of(21L, 0L, 16L, 2L, 5L), List.of(calls, total.disk, total.query, total.current, total.rows));
        assertEquals("FREE", session.instance);
        assertEquals("98.63671", session.sessionId);
        assertEquals("CDB$ROOT", session.container);
    }

    @Test void damagedAndEmptyFilesDoNoHarm() throws IOException {
        Path bad = file("bad.trc", "EXEC #\nWAIT #1\nPARSING IN CURSOR #\nSTAT #1 id=\nEXEC #1:c=,e=,dep=999999,tim=\n" + "=".repeat(9) + "\nERROR #");
        assertDoesNotThrow(() -> TraceSet.load(List.of(bad, file("empty.trc", ""))));
        Files.write(bad, "PARSING IN CURSOR #1 len=9 dep=0 uid=5 oct=3 lid=5 tim=5 hv=1 ad='0' sqlid='a'\nselect '\u00e9'\nEND OF STMT\n".getBytes(StandardCharsets.ISO_8859_1));
        assertEquals("select '\u00e9'", TraceSet.load(List.of(bad)).statements.get(0).sql.strip());
    }

    @Test void readingCanBeCancelled() throws IOException {
        Path big = file("big.trc", "WAIT #0: nam='x' ela=1 tim=1\n".repeat(20_000));
        assertThrows(CancellationException.class, () -> TraceSet.load(List.of(big), done -> { }, () -> true));
    }
}
