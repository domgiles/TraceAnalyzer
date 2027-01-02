package com.dom.traceanalyzer.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.dom.traceanalyzer.collect.*;
import com.dom.traceanalyzer.ui.CollectDialog.Step;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** The collecting dialogs, laid out but never shown, over a made-up database. */
class CollectDialogTest {
    @TempDir Path folder;
    private final Fake fake = new Fake();
    private final List<Path> opened = Collections.synchronizedList(new ArrayList<>());
    private CollectDialog dialog;

    /** A database with a connection pool on it. */
    static final class Fake implements Collector {
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        volatile List<Leftover> leftovers = List.of();
        volatile List<String> missing = List.of();
        volatile SQLException stopFails;
        volatile boolean nothing;
        volatile Target target;
        volatile Options options;

        public Access check() {
            return new Access("Oracle AI Database 26ai Free Release 23.26.4.0.0 - Develop, Learn, and Run for Free", List.of(new Ability("See what\u2019s running", "Sessions, and the trace file each one writes to", List.of()),
                new Ability("Switch tracing on and off", "DBMS_MONITOR, and a check for anything left on", missing),
                new Ability("Fetch the trace files", "Over this connection, so you don\u2019t need to log on to the server", List.of())), leftovers, "32M");
        }
        public List<Running> sessions() {
            List<Running> all = new ArrayList<>();
            all.add(new Running(48, 21766, "ASMITH", "EXCEL.EXE", "", "FINANCE\\pc9", "orders", "", "Idle", "Waiting for the application", 1860, "", "ORCL_ora_15148.trc", false));
            all.add(new Running(93, 5369, "BATCH", "sqlplus", "Price update", "batch01", "orders", "", "Application", "enq: TX - row lock contention", 38, "update product_prices set list_price = :1 where product_id = :2", "ORCL_ora_15193.trc", false));
            all.add(new Running(216, 22779, "REPORTS", "SQL Developer", "Month end", "finance-pc4.example.com", "orders", "", "User I/O", "db file scattered read", 412, "select c.region, sum(o.order_total) from orders o join customers c on c.customer_id = o.customer_id group by c.region", "ORCL_ora_15316.trc", false));
            String[][] kinds = {{"CPU", "On CPU"}, {"Commit", "log file sync"}, {"Idle", "Waiting for the application"}, {"User I/O", "db file sequential read"}};
            for (int i = 0; i < 12; i++) all.add(new Running(250 + i, 38375 + i * 911, "SHOP", "JDBC Thin Client", i % 3 == 0 ? "New order" : "Browse products", "app0" + (1 + i % 2), "orders", i < 2 ? "jsmith" : "",
                kinds[i % 4][0], kinds[i % 4][1], i % 4 == 2 ? 4 + i : 0, i % 3 == 0 ? "insert into orders values (:1, :2, :3, :4)" : "select product_id, product_name from products where category_id = :1", "ORCL_ora_" + (15350 + i) + ".trc", false));
            return all;
        }
        public void start(Target target, Options options) { calls.add("start"); this.target = target; this.options = options; }
        public Watch watch() { return new Watch(sessions().stream().filter(target::covers).toList(), 0); }
        public void stop() throws SQLException { calls.add("stop"); if (stopFails != null) throw stopFails; }
        public void switchOff(Leftover leftover) { calls.add("switch off " + leftover.what()); }
        public List<Path> fetch(Path folder, DoubleConsumer progress, BooleanSupplier cancelled) throws java.io.IOException {
            calls.add("fetch");
            if (nothing) return List.of();
            Files.createDirectories(folder);
            progress.accept(1);
            return List.of(Files.writeString(folder.resolve("a.trc"), "x"));
        }
        public void close() { calls.add("close"); }
    }

    @BeforeEach void display() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> Theme.apply(Theme.Appearance.WHITE, false));
    }
    @AfterEach void close() throws Exception {
        if (dialog != null) SwingUtilities.invokeAndWait(dialog::dispose);
    }
    private void open(boolean any) throws Exception {
        Databases databases = new Databases(folder);
        if (any) databases.put(new Database("Order entry", "//db1:1521/orders", "trace_user", "secret"));
        SwingUtilities.invokeAndWait(() -> dialog = new CollectDialog(null, databases, folder.resolve("Traces"), (database, password) -> {
            if (!password.equals("secret")) throw new SQLException("ORA-01017: invalid username/password; logon denied", "72000", 1017);
            return fake;
        }, opened::add));
    }
    private void swing(Runnable action) throws Exception {
        SwingUtilities.invokeAndWait(action);
    }
    private void wait(String what, BooleanSupplier until) throws Exception {
        boolean[] done = new boolean[1];
        for (int i = 0; i < 400; i++) {
            swing(() -> done[0] = until.getAsBoolean());
            if (done[0]) return;
            Thread.sleep(10);
        }
        fail("Never happened: " + what + ", at " + dialog.step());
    }
    private void signIn() throws Exception {
        open(true);
        swing(() -> dialog.main().doClick());
    }
    private void choosing() throws Exception {
        signIn();
        wait("the sessions", () -> dialog.step() == Step.CHOOSE && !dialog.sessions().rows().isEmpty());
    }

    @Test void collectingASessionOpensWhatItRecorded() throws Exception {
        choosing();
        swing(() -> {
            assertFalse(dialog.main().isEnabled());
            assertEquals("REPORTS", dialog.sessions().rows().get(0).user(), "The longest running comes first");
            assertTrue(dialog.sessions().rows().stream().noneMatch(Running::idle));
            assertTrue(dialog.bindValues().isSelected(), "Bind values are on unless they're turned off");
            dialog.sessions().toggle(0);
            assertEquals("1 session", dialog.said());
            dialog.main().doClick();
        });
        wait("tracing", () -> dialog.step() == Step.RUN);
        assertEquals(216, ((Target.Sessions) fake.target).sessions().get(0).sid());
        assertEquals(new Collector.Options(true, false), fake.options);
        swing(() -> dialog.main().doClick());
        wait("the trace", () -> !opened.isEmpty());
        assertTrue(opened.get(0).getFileName().toString().startsWith("Order entry 20"));
        wait("letting go", () -> fake.calls.contains("close"));
        assertEquals(List.of("start", "stop", "fetch", "close"), fake.calls);
    }

    @Test void itStopsByItselfEvenWhileAskingAboutLeaving() throws Exception {
        choosing();
        swing(() -> { dialog.sessions().toggle(0); dialog.main().doClick(); });
        wait("tracing", () -> dialog.step() == Step.RUN);
        swing(() -> { dialog.leave(); assertEquals(Step.LEAVE, dialog.step()); dialog.leave(); assertEquals(Step.RUN, dialog.step()); dialog.leave(); dialog.stopAfter(1); });
        wait("the trace", () -> !opened.isEmpty());
        assertTrue(fake.calls.contains("stop"));
    }

    @Test void notBeingAbleToStopIsNeverMissed() throws Exception {
        choosing();
        fake.stopFails = new SQLException("ORA-03113: end-of-file on communication channel", "08000", 3113);
        swing(() -> { dialog.sessions().toggle(0); dialog.main().doClick(); });
        wait("tracing", () -> dialog.step() == Step.RUN);
        swing(() -> dialog.main().doClick());
        wait("the warning", () -> dialog.step() == Step.STUCK);
        swing(() -> { dialog.leave(); assertEquals(Step.STUCK, dialog.step(), "Escape isn't enough to get rid of it"); });
        assertTrue(opened.isEmpty());
        fake.stopFails = null;
        swing(() -> dialog.main().doClick());
        wait("the trace", () -> !opened.isEmpty());
    }

    @Test void nothingRecordedSaysSo() throws Exception {
        choosing();
        fake.nothing = true;
        swing(() -> { dialog.sessions().toggle(0); dialog.main().doClick(); });
        wait("tracing", () -> dialog.step() == Step.RUN);
        swing(() -> dialog.main().doClick());
        wait("the offer to try something else", () -> dialog.step() == Step.FETCH && dialog.main() != null && dialog.main().getText().equals("Trace something else"));
        assertTrue(opened.isEmpty());
        swing(() -> dialog.main().doClick());
        wait("the sessions again", () -> dialog.step() == Step.CHOOSE);
    }

    @Test void aWrongPasswordIsExplainedAndCanBeTypedAgain() throws Exception {
        open(true);
        swing(() -> { dialog.password.setText("nope"); dialog.main().doClick(); });
        wait("the reason", () -> dialog.problemText() != null);
        assertEquals("That username or password isn\u2019t right.", dialog.problemText());
        swing(() -> { dialog.password.setText("secret"); dialog.main().doClick(); });
        wait("the sessions", () -> dialog.step() == Step.CHOOSE);
    }

    @Test void missingPrivilegesAndLeftoversAreShownBeforeChoosing() throws Exception {
        fake.missing = List.of("grant execute on sys.dbms_monitor to trace_user;");
        signIn();
        wait("the checks", () -> dialog.step() == Step.CHECK);
        fake.missing = List.of();
        fake.leftovers = List.of(new Collector.Leftover("Service orders", new Target.Application("orders", "")));
        swing(() -> dialog.main().doClick());
        wait("the leftover", () -> dialog.step() == Step.CHECK && dialog.main().getText().startsWith("Choose"));
    }

    @Test void theFirstDatabaseIsAskedForAndRemembered() throws Exception {
        open(false);
        swing(() -> {
            assertEquals(Step.EDIT, dialog.step());
            dialog.main().doClick();
            assertEquals("Give the database a name.", dialog.problemText());
            dialog.name.setText("Test");
            dialog.connect.setText("//db2:1521/test");
            dialog.user.setText("me");
            dialog.password.setText("secret");
            dialog.main().doClick();
            assertEquals(Step.CONNECT, dialog.step());
        });
        Databases saved = new Databases(folder);
        saved.load();
        assertEquals(List.of(new Database("Test", "//db2:1521/test", "me", null)), saved.list());
        assertFalse(Files.readString(folder.resolve("databases.xml")).contains("secret"));
        swing(() -> dialog.main().doClick());
        wait("the sessions", () -> dialog.step() == Step.CHOOSE);
    }

    @Test void limitsReadAsSizes() {
        assertEquals("32 MB", CollectDialog.limit("32M"));
        assertEquals("5 MB", CollectDialog.limit("10240"));
        assertEquals("1:00:05", CollectDialog.clock(3605));
    }
}
