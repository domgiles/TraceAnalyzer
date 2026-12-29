package com.dom.traceanalyzer.kernel;

import static org.junit.jupiter.api.Assertions.*;

import com.dom.traceanalyzer.kernel.Analysis.Measure;
import com.dom.traceanalyzer.kernel.Analysis.Period;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalysisTest {
    @TempDir Path folder;

    private static String cursor(int number, int depth, String id, String sql, int user) {
        return "=====================\nPARSING IN CURSOR #" + number + " len=" + sql.length() + " dep=" + depth + " uid=" + user + " oct=3 lid=5 tim=1000 hv=1 ad='0' sqlid='" + id
            + "'\n" + sql + "\nEND OF STMT\n";
    }
    private static String call(String kind, int number, int elapsed, int gets, int rows, int depth, long tim) {
        return kind + " #" + number + ":c=" + elapsed / 2 + ",e=" + elapsed + ",p=0,cr=" + gets + ",cu=0,mis=0,r=" + rows + ",dep=" + depth + ",og=1,plh=0,tim=" + tim + "\n";
    }
    private TraceSet load(String... texts) throws IOException {
        for (int i = 0; i < texts.length; i++) Files.writeString(folder.resolve("db_ora_" + i + ".trc"), texts[i]);
        return TraceSet.load(List.of(folder));
    }
    private static Analysis.Row row(Analysis analysis, String id) {
        return analysis.rows.stream().filter(row -> row.statement.id.equals(id)).findFirst().orElseThrow();
    }

    @Test void aPeriodCoveringEverythingAddsUpToTheWholeTrace() throws IOException {
        // The block takes 1000, of which 300 is the query inside it.
        TraceSet traces = load(cursor(1, 0, "block", "begin p; end;", 5) + cursor(2, 1, "inside", "select 2", 5)
            + call("PARSE", 1, 50, 0, 0, 0, 2000) + call("EXEC", 2, 100, 5, 0, 1, 2500) + call("FETCH", 2, 200, 10, 3, 1, 2800) + call("EXEC", 1, 1000, 15, 1, 0, 3100));
        Analysis whole = new Analysis(traces, null, null), period = new Analysis(traces, null, new Period(0, 10_000));
        assertEquals(1050, whole.elapsed);
        assertEquals(1050, period.elapsed);
        assertEquals(750, row(period, "block").elapsed);
        assertEquals(15, period.rows.stream().mapToLong(row -> row.gets).sum());
        assertEquals(whole.cpu, period.cpu);
    }

    @Test void aPeriodHoldsWhatBeganInIt() throws IOException {
        TraceSet traces = load(cursor(1, 0, "a", "select 1", 5) + call("EXEC", 1, 10, 1, 0, 0, 2000) + call("EXEC", 1, 10, 1, 0, 0, 5000) + call("EXEC", 1, 4000, 1, 0, 0, 9500));
        assertEquals(1, new Analysis(traces, null, new Period(1000, 3000)).executions);
        assertEquals(4010, new Analysis(traces, null, new Period(3000, 6000)).elapsed);
        Analysis late = new Analysis(traces, null, new Period(6000, 10_000));
        assertEquals(0, late.executions);
        assertTrue(late.rows.isEmpty());
    }

    @Test void theSameSqlInTwoSessionsIsOneRowUntilASessionIsChosen() throws IOException {
        String text = cursor(1, 0, "a", "select 1", 5) + call("EXEC", 1, 10, 1, 0, 0, 2000);
        TraceSet traces = load(text, text);
        Analysis all = new Analysis(traces, null, new Period(0, 10_000)), one = new Analysis(traces, traces.sessions.get(0), null);
        assertEquals(1, all.rows.size());
        assertEquals(2, all.executions);
        assertSame(traces.statements.get(0), all.rows.get(0).statement);
        assertEquals(1, one.executions);
        int[] seen = {0};
        all.executions(all.rows.get(0), (session, index) -> seen[0]++);
        assertEquals(2, seen[0]);
    }

    @Test void placesGoToTheMostOfEachMeasure() throws IOException {
        TraceSet traces = load(cursor(1, 0, "slow", "select 1", 5) + cursor(2, 0, "greedy", "select 2", 5) + call("EXEC", 1, 900, 1, 0, 0, 2000) + call("EXEC", 2, 100, 500, 0, 0, 3000));
        Analysis analysis = new Analysis(traces, null, null);
        assertEquals(1, row(analysis, "slow").rank(Measure.ELAPSED));
        assertEquals(2, row(analysis, "slow").rank(Measure.GETS));
        assertEquals(1, row(analysis, "greedy").rank(Measure.GETS));
        assertEquals(0, row(analysis, "greedy").rank(Measure.DISK), "Nobody has a place in a race that wasn't run");
    }

    @Test void findsFailuresAndWastefulScansButNotOraclesOwn() throws IOException {
        StringBuilder text = new StringBuilder(cursor(1, 0, "fails", "insert", 5) + cursor(2, 0, "scans", "select 2", 5) + cursor(3, 1, "oracles", "select 3", 0));
        for (int i = 0; i < 6; i++) {
            long at = 10_000 + i * 1000;
            text.append("ERROR #1:err=1400 tim=" + at + "\n").append(call("EXEC", 1, 10, 1, 0, 0, at)).append("ERROR #1:err=1400 tim=" + (at + 1) + "\n");
            text.append(call("EXEC", 2, 10, 900, 1, 0, at + 100)).append(call("EXEC", 3, 10, 900, 1, 1, at + 200));
        }
        for (int cursor : new int[]{2, 3}) text.append("STAT #" + cursor + " id=1 cnt=1 pid=0 pos=1 obj=7 op='TABLE ACCESS FULL ORDERS (cr=900 pr=0 pw=0 time=9 us)'\n");
        List<Analysis.Finding> found = new Analysis(load(text.toString()), null, null).findings(3);
        assertEquals(List.of(Analysis.Finding.Kind.FAILS, Analysis.Finding.Kind.SCANS), found.stream().map(Analysis.Finding::kind).toList());
        assertEquals(1400, found.get(0).code());
        assertEquals("ORDERS", found.get(1).object());
        assertEquals("scans", found.get(1).row().statement.id);
    }

    @Test void aSessionFromAnotherDayHasItsOwnTimeAxis() throws IOException {
        String text = "*** 2026-12-29 10:00:00.000\n" + cursor(1, 0, "a", "select 1", 5) + call("EXEC", 1, 10, 1, 0, 0, 2000) + call("EXEC", 1, 10, 1, 0, 0, 900_000);
        TraceSet traces = load(text, text.replace("12-29", "12-30"), text.replace("10:00:00", "10:00:01"));
        assertTrue(new Analysis(traces, null, null).span.length() > 86_000_000_000L);
        assertTrue(new Analysis(traces, traces.sessions.get(0), null).span.length() < 1_000_000);
    }
}
