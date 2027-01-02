package com.dom.traceanalyzer.collect;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The parts of collecting that don't need a database. */
class CollectTest {
    @TempDir Path folder;

    @Test void anOlderTraceIsLeftOutButItsSessionAndClockAreKept() throws Exception {
        StringBuilder out = new StringBuilder();
        Extract extract = new Extract(out, 4);
        extract.line(1, "*** 2027-01-02T12:13:55.258465+00:00 (FREEPDB1(3))\n");
        extract.line(2, "*** SESSION ID:(59.65106) 2027-01-02T12:13:55.258581+00:00\n");
        extract.line(3, "EXEC #1:c=0,e=5,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,plh=0,tim=1000000\n");
        extract.line(4, "EXEC #1:c=0,e=5,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,plh=0,tim=2000000\n");
        extract.line(5, "EXEC #2:c=0,e=5,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,plh=0,tim=61000000\n");
        assertTrue(extract.traced());
        assertEquals("*** SESSION ID:(59.65106) 2027-01-02T12:13:55.258581+00:00\n*** 2027-01-02T12:14:55.258465\n"
            + "EXEC #2:c=0,e=5,p=0,cr=0,cu=0,mis=0,r=0,dep=0,og=1,plh=0,tim=61000000\n", out.toString());
    }
    @Test void aFileWithNothingBeforeItIsCopiedAsItIs() throws Exception {
        StringBuilder out = new StringBuilder();
        Extract extract = new Extract(out, 0);
        String[] lines = {"*** 2027-01-02T12:13:55.258465+00:00 (FREEPDB1(3))\n", "WAIT #0: nam='x' ela= 1 p1=0 p2=0 p3=0 obj#=0 tim=5\n", "half a ", "line\n"};
        for (int i = 0; i < lines.length; i++) extract.line(i + 1, lines[i]);
        assertEquals(String.join("", lines), out.toString());
    }
    @Test void somethingElseInATraceFileIsNotATrace() throws Exception {
        Extract extract = new Extract(new StringBuilder(), 0);
        extract.line(1, "*** 2027-01-02T12:13:55.258465+00:00 (FREEPDB1(3))\n");
        extract.line(2, "fsd_notify_cb: FsDirect not implemented\n");
        assertFalse(extract.traced());
    }

    @Test void partsOfALongTraceBelongToItsFileAndComeInOrder() {
        Set<String> ours = Set.of("FREE_ora_12.trc", "FREE_ora_7_slow.trc");
        assertEquals("FREE_ora_12.trc", OracleCollector.base("FREE_ora_12_3.trc", ours));
        assertEquals("FREE_ora_7_slow.trc", OracleCollector.base("FREE_ora_7_slow_1.trc", ours));
        assertNull(OracleCollector.base("FREE_ora_123.trc", ours));
        assertEquals(List.of("FREE_ora_12_2.trc", "FREE_ora_12_10.trc", "FREE_ora_12.trc"), java.util.stream.Stream.of("FREE_ora_12.trc", "FREE_ora_12_10.trc", "FREE_ora_12_2.trc")
            .sorted(java.util.Comparator.comparingInt(name -> OracleCollector.part(name, "FREE_ora_12.trc"))).toList());
    }

    @Test void databasesAreSavedWithoutShowingTheirPasswords() throws Exception {
        Databases saved = new Databases(folder);
        saved.load();
        saved.put(new Database("Order <entry>", "//db1:1521/orders", "trace_user", "s3cret & more"));
        saved.put(new Database("Ask me", "//db2:1521/test", "trace_user", null));
        saved.put(new Database("From outside", "//db3:1521/test", "trace_user", "env(TRACE_PW)"));
        String written = Files.readString(folder.resolve("databases.xml"));
        assertFalse(written.contains("s3cret"));
        assertTrue(written.contains("env(TRACE_PW)"));
        if (folder.getFileSystem().supportedFileAttributeViews().contains("posix"))
            for (String each : List.of("databases.xml", "databases.key")) assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve(each))));

        Databases again = new Databases(folder);
        again.load();
        assertEquals(saved.list(), again.list());
        again.put(new Database("Ask me", "//db4:1521/test", "other", null));
        assertEquals(3, again.list().size());
        assertEquals("//db4:1521/test", again.list().get(1).connect());

        Files.delete(folder.resolve("databases.key")); // The password's gone, but not the rest.
        again.load();
        assertNull(again.list().get(0).password());
        assertEquals("Order <entry>", again.list().get(0).name());
    }

    @Test void theCommandsToSwitchItOffByHandAreSafeToRun() {
        assertEquals(List.of("exec dbms_monitor.serv_mod_act_trace_disable(service_name => 'orders', module_name => 'Bob''s');"), new Target.Application("orders", "Bob's").off());
        assertEquals(List.of("exec dbms_monitor.client_id_trace_disable(client_id => 'jsmith');"), new Target.Client("jsmith").off());
    }
}
