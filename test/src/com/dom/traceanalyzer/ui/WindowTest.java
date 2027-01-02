package com.dom.traceanalyzer.ui;

import static org.junit.jupiter.api.Assertions.*;

import com.dom.traceanalyzer.kernel.Analysis;
import java.awt.GraphicsEnvironment;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** The real window, laid out but never shown. Skipped where there's no display. */
class WindowTest {
    private static final Path LOGON = Path.of("test/traces/logon_26ai.trc");
    @TempDir Path folder;
    private TraceFrame frame;

    @BeforeEach void open() throws Exception {
        Assumptions.assumeFalse(GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            Theme.apply(Theme.Appearance.WHITE, false);
            frame = new TraceFrame(new AppSettings(folder.resolve("preferences.properties")), false);
            frame.addNotify();
            Pictures.size(frame, 1360, 900);
        });
    }
    @AfterEach void close() throws Exception {
        if (frame != null) SwingUtilities.invokeAndWait(frame::dispose);
    }
    private static <T> T swing(Callable<T> work) throws Exception {
        Object[] result = new Object[1];
        Exception[] failed = new Exception[1];
        SwingUtilities.invokeAndWait(() -> {
            try { result[0] = work.call(); } catch (Exception e) { failed[0] = e; }
        });
        if (failed[0] != null) throw failed[0];
        @SuppressWarnings("unchecked") T value = (T) result[0];
        return value;
    }
    private void load(Path... paths) throws Exception {
        SwingUtilities.invokeAndWait(() -> frame.load(List.of(paths)));
        for (int i = 0; i < 500 && swing(frame::reading); i++) Thread.sleep(10);
        assertFalse(swing(frame::reading), "Still reading after five seconds");
        SwingUtilities.invokeAndWait(() -> Pictures.size(frame, 1360, 900));
    }
    /** Three statements that sort differently by time and by text. */
    private Path three() throws Exception {
        StringBuilder text = new StringBuilder();
        String[] sql = {"select b from t", "delete from a", "<html>select c"};
        for (int i = 0; i < 3; i++) {
            text.append("PARSING IN CURSOR #" + (i + 1) + " len=" + sql[i].length() + " dep=0 uid=5 oct=" + (i == 1 ? 7 : 3) + " lid=5 tim=1000 hv=1 ad='0' sqlid='id" + i + "'\n" + sql[i] + "\nEND OF STMT\n");
            text.append("EXEC #" + (i + 1) + ":c=0,e=" + (300 - i * 100) + ",p=0,cr=1,cu=0,mis=0,r=0,dep=0,og=1,plh=0,tim=" + (10_000 + i * 100_000) + "\n");
        }
        return Files.writeString(folder.resolve("three.trc"), text);
    }
    private static void click(JTable table, int row) {
        java.awt.Rectangle cell = table.getCellRect(row, 1, false);
        int x = cell.x + 5, y = cell.y + 5;
        table.dispatchEvent(new MouseEvent(table, MouseEvent.MOUSE_CLICKED, 0, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }

    @Test void clickingARowOpensThatStatementEvenWhenFilteredAndSorted() throws Exception {
        load(three());
        SwingUtilities.invokeAndWait(() -> {
            frame.table().sortBy(StatementTable.Column.SQL);
            assertEquals(List.of("id2", "id1", "id0"), frame.table().rows().stream().map(row -> row.statement.id).toList());
            frame.find().setText("SELECT");
            assertEquals(2, frame.table().getRowCount());
            click(frame.table(), 1);
            assertTrue(frame.drawerOpen());
            assertEquals("id0", frame.drawer().statement().id);
        });
    }

    @Test void everyPageOpensForEveryStatementInARealTrace() throws Exception {
        load(LOGON);
        SwingUtilities.invokeAndWait(() -> {
            frame.internal().doClick();
            assertTrue(frame.table().getRowCount() > 3);
            for (Analysis.Row row : List.copyOf(frame.table().rows()))
                for (Drawer.Page page : Drawer.Page.values()) {
                    frame.open(row, page);
                    Pictures.size(frame, 1360, 900);
                    Pictures.draw(frame);
                    assertSame(page, frame.drawer().page());
                }
        });
    }

    @Test void draggingAcrossTheTimelinePicksAPeriod() throws Exception {
        load(three());
        SwingUtilities.invokeAndWait(() -> {
            TimelineChart chart = frame.timeline();
            int from = 113, to = (chart.getWidth() + 113) / 2 - 80;
            Pictures.mouse(chart, MouseEvent.MOUSE_PRESSED, from, 50);
            Pictures.mouse(chart, MouseEvent.MOUSE_DRAGGED, to, 50);
            Pictures.mouse(chart, MouseEvent.MOUSE_RELEASED, to, 50);
            assertNotNull(frame.analysis().period);
            assertEquals(1, frame.table().getRowCount());
            frame.pick(null);
            assertEquals(3, frame.table().getRowCount());
            Pictures.mouse(chart, MouseEvent.MOUSE_PRESSED, 300, 50);
            Pictures.mouse(chart, MouseEvent.MOUSE_RELEASED, 300, 50);
            assertNull(frame.analysis().period, "A click isn't a drag");
        });
    }

    @Test void theDrawerClosesWhenItsStatementIsNotInThePeriod() throws Exception {
        load(three());
        SwingUtilities.invokeAndWait(() -> {
            frame.open(frame.table().rows().get(0), null);
            Analysis.Period span = frame.analysis().span;
            frame.pick(new Analysis.Period(span.from() + span.length() / 2, span.to() + 1));
            assertFalse(frame.drawerOpen());
        });
    }

    @Test void problemsAreSaidAndWhatWasOpenStaysOpen() throws Exception {
        load(three());
        Analysis before = swing(frame::analysis);
        load(folder.resolve("missing.trc"));
        assertEquals("missing.trc isn\u2019t there.", swing(frame::problem));
        load(Files.writeString(folder.resolve("alert.trc"), "Something that isn't a trace\n"));
        assertEquals("There\u2019s no SQL trace in alert.trc.", swing(frame::problem));
        load(Files.createDirectory(folder.resolve("bare")));
        assertEquals("There are no .trc files in bare.", swing(frame::problem));
        assertSame(before, swing(frame::analysis));
        load(LOGON);
        assertNull(swing(frame::problem));
        assertNotSame(before, swing(frame::analysis));
    }

    @Test void nothingBreaksBeforeAnythingIsOpen() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            frame.table().sortBy(StatementTable.Column.CPU);
            frame.find().setText("x");
            frame.setUnits(Units.MILLIS);
            frame.pick(null);
            frame.choose((com.dom.traceanalyzer.kernel.Session) null);
            Pictures.draw(frame);
        });
        load();
        assertNull(swing(frame::analysis));
    }

    @Test void choicesAreRemembered() throws Exception {
        SwingUtilities.invokeAndWait(() -> frame.setUnits(Units.MICROS));
        assertEquals(Units.MICROS, new AppSettings(folder.resolve("preferences.properties")).units());
        Files.writeString(folder.resolve("bad.properties"), "units=FURLONGS\nappearance=\\u00zz");
        assertEquals(Units.FIT, new AppSettings(folder.resolve("bad.properties")).units());
    }

    @Test void timesAreWrittenAsAsked() {
        assertEquals(List.of("224 \u00b5s", "1.0 ms", "990 ms", "5.02 s", "228 s", "33 m 43 s", "3 h 05 m", "451 days"),
            java.util.stream.DoubleStream.of(224, 1000, 990e3, 5.02e6, 228e6, 2023e6, 11100e6, 451 * 86400e6).mapToObj(Units.FIT::time).toList());
        assertEquals("5.020", Units.SECONDS.time(5.02e6));
        assertEquals("5,020.0", Units.MILLIS.time(5.02e6));
        assertEquals("5,020,000", Units.MICROS.time(5.02e6));
    }

    @Test void theIconIsThereAtEverySize() throws Exception {
        BufferedImage icon = AppIcon.image();
        assertEquals(512, icon.getWidth());
        assertEquals(0, icon.getRGB(0, 0) >>> 24);
        assertEquals(636, AppIcon.withSpaceAround(icon).getWidth());
        assertEquals(List.of(16, 20, 24, 32, 40, 48, 64, 128, 256), AppIcon.images().stream().map(each -> each.getWidth(null)).toList());
    }

    @Test void theSplashScreenFollowsTheLook() throws Exception {
        for (Theme.Appearance look : List.of(Theme.Appearance.WHITE, Theme.Appearance.BLACK)) {
            BufferedImage drawn = swing(() -> {
                Theme.apply(look, false);
                Splash.Art art = new Splash.Art(true, "2 January 2027");
                art.setSize(art.getPreferredSize());
                BufferedImage image = new BufferedImage(1360, 760, BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D g = image.createGraphics();
                g.scale(2, 2);
                art.paint(g);
                g.dispose();
                return image;
            });
            assertEquals(0, drawn.getRGB(0, 0) >>> 24, "the corners are clear");
            assertEquals(Theme.now().accent().getRGB(), drawn.getRGB(116, 196), "the line above the name");
        }
    }

    @Test void axisMarksAreRoundAndNotTooMany() {
        for (long length = 100; length < 4_000_000_000_000_000L; length *= 7) {
            List<Clock.Mark> marks = Clock.marks(1_798_563_179_012_345L, 1_798_563_179_012_345L + length, 8);
            assertTrue(marks.size() <= 9 && !marks.isEmpty() || length > 1_000_000_000_000_000L, length + " gave " + marks.size());
        }
    }
}
