package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.collect.Databases;
import com.dom.traceanalyzer.collect.OracleCollector;
import com.dom.traceanalyzer.kernel.Analysis;
import com.dom.traceanalyzer.kernel.Session;
import com.dom.traceanalyzer.kernel.SqlType;
import com.dom.traceanalyzer.kernel.Statement;
import com.dom.traceanalyzer.kernel.TraceSet;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * The window: a header, the sessions down the left, and on the right what was going on above the statements behind it.
 * Everything on show comes from one {@link Analysis}, made again whenever the session or period changes.
 */
final class TraceFrame extends JFrame {
    private static final int SIDE = 264, FINDINGS = 3;

    private final AppSettings settings;
    private Theme.Appearance appearance;
    private boolean systemDark;
    private Units units;

    private TraceSet traces;
    private Session session;
    private Analysis analysis;
    /** Set while files are being read. */
    private AtomicBoolean cancelled;

    private final Ui.Text title = Ui.text("Trace Analyzer", 5, Font.BOLD), where = Ui.text("", 0, Font.BOLD), detail = Ui.muted("", -1);
    private final Ui.Button look = new Ui.Button("Black", new Ui.Glyph(Ui.Shape16.MOON), Ui.Kind.TOOL, this::switchLook);
    private final JComboBox<Units> unitChoice = new JComboBox<>(Units.values());
    private final Ui.Text sessionCount = Ui.muted("", -1), read = Ui.muted("", -1);
    private final Ui.Button notes = new Ui.Button("", null, Ui.Kind.LINK, this::showNotes);
    private final Sessions sessions = new Sessions(this::choose);
    private final Ui.Surface side = new Ui.Surface(new BorderLayout(), () -> Theme.now().panel(), "r");

    private final Ui.Figure spanned = new Ui.Figure("Period traced", "From the first thing timed to the last"), elapsed = new Ui.Figure("Elapsed in calls", "Time in database calls, nothing counted twice"),
        cpu = new Ui.Figure("CPU", "CPU time in those calls"), waiting = new Ui.Figure("Waiting", "Waits of every kind except idle ones"),
        executions = new Ui.Figure("Executions", "Including SQL run inside other SQL"), failed = new Ui.Figure("Failed", "Errors the trace reports");
    private final TimelineChart timeline = new TimelineChart(this::pick);
    private final Ui.Legend legend = new Ui.Legend(true);
    private final Ui.Text timelineNote = Ui.muted("", 0);
    private final Ui.Button everything = new Ui.Button("", new Ui.Glyph(Ui.Shape16.CLOSE), Ui.Kind.PLAIN, () -> pick(null));
    private final JPanel findings = Ui.clear(new GridLayout(1, 0, 12, 0));
    private final Ui.Text statementCount = Ui.muted("", 0);
    private final JTextField find = new JTextField(16);
    private final JComboBox<String> type = new JComboBox<>();
    private final JCheckBox internal = new JCheckBox("Oracle\u2019s own SQL");
    private final StatementTable table = new StatementTable(row -> open(row, null));
    private final ProfileStrip strip = new ProfileStrip(this::scrollTo);
    private final JScrollPane tableScroll = Ui.scroll(table, () -> Theme.now().card());
    private final Ui.Column page = new Ui.Column(14);
    private final JScrollPane pageScroll = Ui.scroll(page, () -> Theme.now().ground());
    private final Drawer drawer = new Drawer(this::closeDrawer);
    private final JPanel results = Ui.clear(new BorderLayout());
    private final Stage stage = new Stage();

    private final Ui.Text loadingName = Ui.text("", 3, Font.BOLD);
    private final JProgressBar progress = new JProgressBar(0, 1000);
    private final JPanel loading = loading(), empty = empty();
    private final Ui.Text problem = new Ui.Text("", () -> Ui.font(0, Font.PLAIN), () -> Theme.now().bad());
    private final Ui.Surface problems = new Ui.Surface(new BorderLayout(12, 0), () -> Theme.now().badFill(), "b");

    TraceFrame(AppSettings settings, boolean systemDark) {
        this.settings = settings;
        this.systemDark = systemDark;
        appearance = settings.appearance();
        units = settings.units();
        setTitle("Trace Analyzer");
        setIconImages(AppIcon.images());

        Ui.Surface content = new Ui.Surface(new BorderLayout(), () -> Theme.now().ground(), "");
        setContentPane(content);
        JPanel north = Ui.clear(new BorderLayout());
        north.add(header(), BorderLayout.NORTH);
        problems.setBorder(Ui.pad(6, 18, 6, 12));
        problems.add(problem, BorderLayout.CENTER);
        problems.add(new Ui.Button("Dismiss", null, Ui.Kind.TOOL, () -> say(null)), BorderLayout.EAST);
        problems.setVisible(false);
        north.add(problems, BorderLayout.CENTER);
        content.add(north, BorderLayout.NORTH);
        content.add(side(), BorderLayout.WEST);
        content.add(stage, BorderLayout.CENTER);
        content.add(status(), BorderLayout.SOUTH);
        build();

        content.setFocusable(true); // Opens without a button already picked out.
        TransferHandler drop = new Drop();
        content.setTransferHandler(drop);
        table.setTransferHandler(drop);
        sessions.setTransferHandler(drop);
        getRootPane().registerKeyboardAction(event -> escape(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
        int command = GraphicsEnvironment.isHeadless() ? InputEvent.CTRL_DOWN_MASK : Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
        getRootPane().registerKeyboardAction(event -> choose(), KeyStroke.getKeyStroke(KeyEvent.VK_O, command), JComponent.WHEN_IN_FOCUSED_WINDOW);
        getRootPane().registerKeyboardAction(event -> { find.requestFocusInWindow(); find.selectAll(); }, KeyStroke.getKeyStroke(KeyEvent.VK_F, command), JComponent.WHEN_IN_FOCUSED_WINDOW);
        addWindowListener(new WindowAdapter() { @Override public void windowActivated(WindowEvent event) { followSystem(); } });
        showLook();
        showStage(empty);
        setSize(1360, 900);
        setMinimumSize(new Dimension(1000, 620));
        Theme.decorate(this);
    }

    /** Opens the window in the middle of the screen, no bigger than it. */
    void open() {
        Rectangle area = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(getWidth(), area.width), Math.min(getHeight(), area.height));
        setLocation(area.x + (area.width - getWidth()) / 2, area.y + (area.height - getHeight()) / 2);
        setVisible(true);
        getContentPane().requestFocusInWindow();
    }

    // -- Parts ----------------------------------------------------------------

    private JComponent header() {
        JPanel names = Ui.clear(new GridLayout(0, 1, 0, 1));
        names.add(where);
        names.add(detail);
        JPanel left = Ui.clear(new BorderLayout(14, 0));
        left.add(Ui.row(14, new JLabel(new Ui.Mark(30)), title, Ui.separator()), BorderLayout.WEST);
        left.add(names, BorderLayout.CENTER);
        unitChoice.setSelectedItem(units);
        unitChoice.setMaximumSize(unitChoice.getPreferredSize());
        unitChoice.getAccessibleContext().setAccessibleName("Times in");
        unitChoice.addActionListener(event -> setUnits((Units) unitChoice.getSelectedItem()));
        Ui.Surface header = new Ui.Surface(new BorderLayout(16, 0), () -> Theme.now().panel(), "b");
        header.setBorder(Ui.pad(11, 18, 12, 18));
        header.add(left, BorderLayout.CENTER);
        header.add(Ui.row(8, Ui.muted("Times in", 0), unitChoice, look, new Ui.Button("Collect a trace\u2026", null, Ui.Kind.PLAIN, this::collect), new Ui.Button("Open traces\u2026", new Ui.Glyph(Ui.Shape16.FOLDER), Ui.Kind.PRIMARY, this::choose)), BorderLayout.EAST);
        return header;
    }

    private JComponent side() {
        side.setPreferredSize(new Dimension(SIDE, 100));
        side.setBorder(Ui.pad(0, 0, 0, 1));
        JPanel heading = Ui.heading(Ui.text("Sessions", 1, Font.BOLD), null, sessionCount);
        heading.setBorder(Ui.pad(16, 22, 10, 22));
        side.add(heading, BorderLayout.NORTH);
        side.add(Ui.scroll(sessions, () -> Theme.now().panel()), BorderLayout.CENTER);
        return side;
    }

    private JComponent status() {
        Ui.Surface status = new Ui.Surface(new BorderLayout(16, 0), () -> Theme.now().panel(), "t");
        status.setBorder(Ui.pad(3, 18, 2, 10));
        status.add(read, BorderLayout.CENTER);
        status.add(notes, BorderLayout.EAST);
        status.setPreferredSize(new Dimension(100, 32));
        notes.setVisible(false);
        return status;
    }

    private void build() {
        Ui.Surface figures = new Ui.Surface(new GridLayout(1, 0, 12, 0), () -> Theme.now().panel(), "b");
        figures.setBorder(Ui.pad(10, 20, 11, 18));
        for (Ui.Figure figure : List.of(spanned, elapsed, cpu, waiting, executions, failed)) figures.add(figure);

        Ui.Card activity = new Ui.Card(new BorderLayout(0, 10));
        JPanel key = Ui.clear(new BorderLayout(0, 8));
        key.add(Ui.heading(Ui.text("What was going on", 1, Font.BOLD), timelineNote, everything), BorderLayout.NORTH);
        key.add(legend, BorderLayout.CENTER);
        everything.setVisible(false);
        everything.setToolTipText("Go back to all of the time (Esc)");
        activity.add(key, BorderLayout.NORTH);
        activity.add(timeline, BorderLayout.CENTER);

        find.putClientProperty("JTextField.placeholderText", "Find SQL or SQL ID");
        find.getAccessibleContext().setAccessibleName("Find SQL or SQL ID");
        find.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { filter(); }
            @Override public void removeUpdate(DocumentEvent event) { filter(); }
            @Override public void changedUpdate(DocumentEvent event) { }
        });
        type.getAccessibleContext().setAccessibleName("Type of statement");
        type.addItem("Every type");
        type.addActionListener(event -> filter());
        internal.setOpaque(false);
        internal.setToolTipText("SQL that Oracle runs for itself, as SYS inside other SQL");
        internal.addActionListener(event -> filter());

        Ui.Card statements = new Ui.Card(new BorderLayout(0, 8)) {
            /** Takes up whatever's left of the window, but is never too short to use. */
            @Override public Dimension getPreferredSize() {
                int others = activity.getPreferredSize().height + (findings.isVisible() ? findings.getPreferredSize().height + 14 : 0) + 46;
                return new Dimension(600, Math.max(560, pageScroll.getViewport().getHeight() - others));
            }
        };
        statements.add(Ui.heading(Ui.text("Statements", 1, Font.BOLD), statementCount, Ui.row(10, find, type, internal)), BorderLayout.NORTH);
        table.onReorder(this::map);
        tableScroll.setColumnHeaderView(table.getTableHeader());
        tableScroll.getViewport().addChangeListener(event -> map());
        tableScroll.addComponentListener(new ComponentAdapter() { @Override public void componentResized(ComponentEvent event) { fitTable(); } });
        passOn(tableScroll);
        table.getSelectionModel().addListSelectionListener(event -> {
            // Moving through the table with the arrow keys takes the drawer along.
            if (!event.getValueIsAdjusting() && drawer.isVisible() && table.selected() != null && table.selected().statement != drawer.statement()) open(table.selected(), null);
        });
        JPanel both = Ui.clear(new BorderLayout(12, 0));
        both.add(tableScroll, BorderLayout.CENTER);
        both.add(strip, BorderLayout.EAST);
        statements.add(both, BorderLayout.CENTER);
        statements.add(new Key(), BorderLayout.SOUTH);

        page.setBorder(Ui.pad(14, 16, 16, 16));
        page.add(activity);
        page.add(findings);
        page.add(statements);
        pageScroll.getViewport().addComponentListener(new ComponentAdapter() { @Override public void componentResized(ComponentEvent event) { page.revalidate(); } });
        results.add(figures, BorderLayout.NORTH);
        results.add(pageScroll, BorderLayout.CENTER);
    }

    /** What the badges and strip mean. */
    private static final class Key extends Ui.Drawn {
        private static final String NOTE = "Numbers are places in the top five. The strip shows every statement in the table\u2019s order, square-rooted so small ones still show.";
        Key() {
            getAccessibleContext().setAccessibleName("Star elapsed, circle CPU, triangle physical reads, pentagon buffer gets. " + NOTE);
        }
        @Override public Dimension getPreferredSize() {
            return new Dimension(300, 22);
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            Font face = Ui.font(-1, Font.PLAIN);
            FontMetrics metrics = g.getFontMetrics(face);
            int x = 2;
            for (Analysis.Measure measure : Analysis.Measure.values()) {
                Measures.badge(g, measure, 0, x, 2);
                g.setFont(face);
                g.setColor(Theme.now().muted());
                g.drawString(Measures.name(measure), x + 24, 16);
                x += 24 + metrics.stringWidth(Measures.name(measure)) + 16;
            }
            g.drawString(Ui.clip(NOTE, metrics, getWidth() - x - 6), x + 6, 16);
            g.dispose();
        }
    }

    private JPanel empty() {
        Ui.Card card = new Ui.Card(new BorderLayout(0, 10));
        card.setBorder(Ui.pad(24, 28, 24, 28));
        card.add(Ui.text("See where the time went", 4, Font.BOLD), BorderLayout.NORTH);
        card.add(Ui.muted("Open trace files or a folder of them, drop them here, or collect a new trace from a running database.", 0), BorderLayout.CENTER);
        card.add(Ui.row(10, new Ui.Button("Open traces\u2026", new Ui.Glyph(Ui.Shape16.FOLDER), Ui.Kind.PRIMARY, this::choose), new Ui.Button("Collect a trace\u2026", null, Ui.Kind.PLAIN, this::collect)), BorderLayout.SOUTH);
        return centred(card);
    }
    private JPanel loading() {
        Ui.Card card = new Ui.Card(new BorderLayout(0, 14));
        card.setBorder(Ui.pad(24, 28, 24, 28));
        progress.setPreferredSize(new Dimension(420, 6));
        card.add(loadingName, BorderLayout.NORTH);
        card.add(progress, BorderLayout.CENTER);
        card.add(Ui.row(0, new Ui.Button("Cancel", null, Ui.Kind.PLAIN, () -> { if (cancelled != null) cancelled.set(true); })), BorderLayout.SOUTH);
        return centred(card);
    }
    private static JPanel centred(JComponent card) {
        JPanel middle = Ui.clear(new GridBagLayout());
        middle.add(card);
        return middle;
    }

    /** The results, with the drawer over the right of them when it's open. */
    private final class Stage extends JLayeredPane {
        private JComponent under;
        Stage() {
            drawer.setVisible(false);
            add(drawer, PALETTE_LAYER);
        }
        void show(JComponent wanted) {
            if (under == wanted) return;
            if (under != null) remove(under);
            under = wanted;
            add(wanted, DEFAULT_LAYER);
            revalidate();
            repaint();
        }
        @Override public void doLayout() {
            if (under != null) under.setBounds(0, 0, getWidth(), getHeight());
            int wide = Math.min(Drawer.WIDE, getWidth());
            drawer.setBounds(getWidth() - wide, 0, wide, getHeight());
        }
    }
    private void showStage(JComponent wanted) {
        stage.show(wanted);
        side.setVisible(wanted == results);
        unitChoice.setEnabled(wanted == results);
        if (wanted == empty) {
            where.setText("No traces open");
            detail.setText("SQL trace files from Oracle Database");
            read.setText("");
        }
    }

    /** A scroll pane inside another keeps the wheel only while it has somewhere to go. */
    static void passOn(JScrollPane inner) {
        MouseWheelListener[] own = inner.getMouseWheelListeners();
        for (MouseWheelListener each : own) inner.removeMouseWheelListener(each);
        inner.addMouseWheelListener(event -> {
            JScrollBar bar = inner.getVerticalScrollBar();
            boolean down = event.getPreciseWheelRotation() > 0;
            boolean stuck = !bar.isVisible() || (down ? bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() : bar.getValue() <= bar.getMinimum());
            Container outer = SwingUtilities.getAncestorOfClass(JScrollPane.class, inner.getParent());
            if (stuck && !event.isShiftDown() && outer != null) outer.dispatchEvent(SwingUtilities.convertMouseEvent(inner, event, outer));
            else for (MouseWheelListener each : own) each.mouseWheelMoved(event);
        });
    }

    // -- Opening traces -------------------------------------------------------

    private void choose() {
        JFileChooser chooser = new JFileChooser(settings.folder() == null ? null : settings.folder().toFile());
        chooser.setDialogTitle("Open traces");
        chooser.setMultiSelectionEnabled(true);
        chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        chooser.setFileFilter(new FileNameExtensionFilter("Trace files (.trc)", "trc"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        List<Path> paths = new ArrayList<>();
        for (File file : chooser.getSelectedFiles()) paths.add(file.toPath());
        settings.setFolder(chooser.getCurrentDirectory().toPath());
        load(paths);
    }

    /** Traces something running now, then opens what it recorded. */
    private void collect() {
        if (reading()) return;
        new CollectDialog(this, new Databases(settings.home()), Path.of(System.getProperty("user.home"), "Traces"), OracleCollector::new, folder -> {
            settings.setFolder(folder.getParent());
            load(List.of(folder));
        }).open();
    }

    private final class Drop extends TransferHandler {
        @Override public boolean canImport(TransferSupport support) {
            return support.isDrop() && support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
        }
        @Override public boolean importData(TransferSupport support) {
            try {
                List<Path> paths = new ArrayList<>();
                for (Object file : (List<?>) support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor)) paths.add(((File) file).toPath());
                load(paths);
                return true;
            } catch (java.awt.datatransfer.UnsupportedFlavorException | IOException e) {
                say("What was dropped can\u2019t be opened.");
                return false;
            }
        }
    }

    /** Reads traces in the background. What's open now stays until they've been read, and stays for good if they can't be. */
    void load(List<Path> paths) {
        if (paths.isEmpty() || cancelled != null) return;
        say(null);
        AtomicBoolean stop = new AtomicBoolean();
        cancelled = stop;
        String name = paths.size() == 1 ? String.valueOf(paths.get(0).getFileName()) : paths.size() + " files";
        loadingName.setText("Reading " + name);
        progress.setValue(0);
        // Most traces are read before anyone could see this, so it waits a moment.
        javax.swing.Timer late = new javax.swing.Timer(250, event -> {
            closeDrawer();
            showStage(loading);
        });
        late.setRepeats(false);
        late.start();
        new SwingWorker<TraceSet, Void>() {
            private volatile double done;
            private final javax.swing.Timer tick = new javax.swing.Timer(80, event -> progress.setValue((int) (done * 1000)));
            { tick.start(); }
            @Override protected TraceSet doInBackground() throws IOException {
                return TraceSet.load(paths, share -> done = Math.max(done, share), stop::get);
            }
            @Override protected void done() {
                tick.stop();
                late.stop();
                cancelled = null;
                try {
                    TraceSet read = get();
                    if (read.sessions.isEmpty()) say(read.ignored.isEmpty() ? "There are no .trc files in " + name + "." : "There\u2019s no SQL trace in " + name + ".");
                    else {
                        show(read);
                        return;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof CancellationException)) say(describe(e.getCause(), name));
                }
                showStage(traces == null ? empty : results);
            }
        }.execute();
    }

    static String describe(Throwable failure, String name) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof NoSuchFileException missing) return Path.of(missing.getFile()).getFileName() + " isn\u2019t there.";
            if (cause instanceof AccessDeniedException denied) return "You don\u2019t have permission to read " + Path.of(denied.getFile()).getFileName() + ". Oracle\u2019s traces usually belong to the oracle user.";
            if (cause instanceof OutOfMemoryError) return "There isn\u2019t enough memory to read " + name + ". Open fewer files at once, or start Trace Analyzer with a larger -Xmx.";
            if (cause instanceof IOException) return "Reading " + name + " failed: " + cause.getMessage();
        }
        failure.printStackTrace();
        return "Reading " + name + " failed: " + failure;
    }

    /** Shows a problem across the top, or takes it away for null. */
    private void say(String text) {
        problem.setText(text == null ? "" : text);
        problems.setVisible(text != null);
    }
    String problem() {
        return problems.isVisible() ? problem.getText() : null;
    }

    // -- What's on show -------------------------------------------------------

    void show(TraceSet traces) {
        closeDrawer();
        this.traces = traces;
        session = null;
        sessions.show(traces.sessions, units);
        sessionCount.setText(Units.count(traces.sessions.size()));
        type.removeAllItems();
        type.addItem("Every type");
        for (SqlType each : SqlType.values())
            if (traces.statements.stream().anyMatch(statement -> statement.type == each)) type.addItem(typeName(each));
        long bytes = traces.sessions.stream().mapToLong(each -> each.bytes).sum(), lines = traces.sessions.stream().mapToLong(each -> each.lines).sum();
        int files = files();
        String size = bytes >= 1 << 20 ? Units.count(bytes / 1048576d) + " MB" : Units.count(Math.max(1, bytes / 1024d)) + " KB";
        read.setText((files == 1 ? "1 file" : Units.count(files) + " files") + ", " + size + ", " + Units.count(lines) + " lines");
        int count = notes(traces).size();
        notes.setText(count == 1 ? "1 thing to know" : count + " things to know");
        notes.setVisible(count > 0);
        showStage(results);
        analyse(null);
        pageScroll.getVerticalScrollBar().setValue(0);
    }
    private static String typeName(SqlType type) {
        return type == SqlType.PLSQL ? "PL/SQL" : type.name().charAt(0) + type.name().substring(1).toLowerCase(Locale.ROOT);
    }
    private int files() {
        return traces.sessions.stream().mapToInt(each -> each.files.size()).sum();
    }

    /** Anything that makes the figures less than the whole story. */
    static List<String> notes(TraceSet traces) {
        List<String> notes = new ArrayList<>();
        for (Session each : traces.sessions) for (String warning : each.warnings) notes.add(each.name() + ": " + warning);
        for (Path each : traces.ignored) notes.add(each.getFileName() + ": There\u2019s no SQL trace in it, so it was left out.");
        return notes;
    }
    private void showNotes() {
        JTextArea text = new JTextArea(String.join("\n", notes(traces)), 10, 60);
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        JOptionPane.showMessageDialog(this, new JScrollPane(text), "Things to know about these traces", JOptionPane.PLAIN_MESSAGE);
    }

    /** One session, or all of them for null. The period stays, so sessions can be compared over it. */
    void choose(Session wanted) {
        if (traces == null || wanted == session) return;
        closeDrawer();
        session = wanted;
        sessions.mark(wanted);
        Analysis.Period period = analysis.period;
        // Unless it's nowhere near where this session was.
        Analysis fresh = new Analysis(traces, session, null);
        if (period != null && (period.to() <= fresh.span.from() || period.from() >= fresh.span.to())) period = null;
        analyse(period);
    }

    /** A period picked on the timeline, or null for all of the time. */
    void pick(Analysis.Period period) {
        if (traces != null) analyse(period);
    }

    private void analyse(Analysis.Period period) {
        analysis = new Analysis(traces, session, period);
        where.setText(session == null ? "All sessions" : Sessions.name(session));
        if (session == null) {
            int files = files(), count = traces.sessions.size();
            detail.setText(count == 1 ? traces.sessions.get(0).name() : files + " files \u00b7 " + count + " sessions");
        } else detail.setText(session.name() + (session.files.size() == 1 ? "" : " and " + (session.files.size() - 1) + " earlier") + (session.service.isEmpty() ? "" : " \u00b7 " + session.service)
            + (session.module.isEmpty() ? "" : " \u00b7 " + session.module));
        timeline.show(analysis);
        legend.show(timeline.shown());
        timelineNote.setText(timeline.lanes() < 2 ? "drag across to pick a period"
            : "average active sessions, then " + (timeline.lanes() < analysis.sessions().size() ? "the busiest " + timeline.lanes() : "each session") + " on lines of their own \u00b7 drag across to pick a period");
        everything.setVisible(period != null);
        if (period != null) everything.setText(Clock.say(period.from(), period.length()) + " to " + Clock.say(period.to(), period.length()) + " \u00b7 show everything");
        showFindings();
        refresh();
    }

    /** Figures and rows again, in the current units. */
    private void refresh() {
        long length = analysis.shown().length();
        spanned.show(units.time(length), length >= 86_400_000_000L ? "" : Clock.date(analysis.shown().from()), false);
        elapsed.show(units.time(analysis.elapsed), "", false);
        cpu.show(units.time(analysis.cpu), analysis.elapsed > 0 ? Math.round(100d * analysis.cpu / analysis.elapsed) + "% of elapsed" : "", false);
        boolean traced = analysis.sessions().stream().anyMatch(each -> !each.waits().list().isEmpty());
        waiting.show(traced ? units.time(analysis.waiting) : "\u2013", traced ? "not idle" : "waits not traced", false);
        double rate = analysis.executions / (length / 1e6);
        executions.show(Units.count(analysis.executions), rate < .05 ? "" : Units.few(rate) + " a second", false);
        failed.show(Units.count(analysis.errors), analysis.period == null ? Units.count(analysis.commits) + (analysis.commits == 1 ? " commit" : " commits") : "", analysis.errors > 0);
        filter();
        if (!drawer.isVisible()) return;
        analysis.rows.stream().filter(row -> row.statement == drawer.statement()).findFirst().ifPresentOrElse(row -> drawer.show(analysis, row, units, null), this::closeDrawer);
    }

    private void showFindings() {
        findings.removeAll();
        for (Analysis.Finding found : analysis.findings(FINDINGS)) {
            Analysis.Row row = found.row();
            findings.add(found.kind() == Analysis.Finding.Kind.FAILS
                ? new Finding(row.errors >= row.executions ? "Every execution fails" : "Most executions fail",
                    Units.count(row.errors) + " of " + Units.count(row.executions) + (found.code() == 0 ? " end in an error" : " end in " + ExecutionsChart.ora(found.code())), () -> open(row, Drawer.Page.EXECUTIONS))
                : new Finding("Scans a whole table for a few rows",
                    Units.count(row.gets / (double) row.executions) + " gets to find " + Units.few(row.rows / (double) row.executions) + " rows in " + found.object(), () -> open(row, Drawer.Page.PLAN)));
        }
        findings.setVisible(findings.getComponentCount() > 0);
        page.revalidate();
        page.repaint();
    }

    /** A card that opens the statement it's about. */
    private static final class Finding extends JButton {
        private final String heading, detail;
        Finding(String heading, String detail, Runnable action) {
            this.heading = heading;
            this.detail = detail;
            getAccessibleContext().setAccessibleName(heading + ". " + detail);
            setToolTipText(detail);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addActionListener(event -> action.run());
        }
        @Override public void updateUI() {
            setUI(new javax.swing.plaf.basic.BasicButtonUI());
            setContentAreaFilled(false);
            setOpaque(false);
            setBorderPainted(false);
        }
        @Override public Dimension getPreferredSize() {
            return new Dimension(200, 62);
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            Theme.Palette p = Theme.now();
            Shape shape = new java.awt.geom.RoundRectangle2D.Float(.5f, .5f, getWidth() - 1f, getHeight() - 1f, 12, 12);
            g.setColor(p.card());
            g.fill(shape);
            g.setColor(getModel().isRollover() || isFocusOwner() ? p.accent() : p.border());
            g.draw(shape);
            g.setFont(Ui.font(0, Font.BOLD));
            g.setColor(p.text());
            g.drawString(Ui.clip(heading, g.getFontMetrics(), getWidth() - 30), 15, 26);
            g.setFont(Ui.font(0, Font.PLAIN));
            g.setColor(p.muted());
            g.drawString(Ui.clip(detail, g.getFontMetrics(), getWidth() - 30), 15, 46);
            g.dispose();
        }
    }

    private void filter() {
        if (analysis == null) return;
        String text = find.getText().strip().toLowerCase(Locale.ROOT);
        String wanted = type.getSelectedIndex() <= 0 ? null : (String) type.getSelectedItem();
        List<Analysis.Row> rows = new ArrayList<>();
        int hidden = 0;
        for (Analysis.Row row : analysis.rows) {
            Statement statement = row.statement;
            if (wanted != null && !wanted.equals(typeName(statement.type))) continue;
            if (!text.isEmpty() && !statement.id.contains(text) && !statement.sql.toLowerCase(Locale.ROOT).contains(text)) continue;
            if (!internal.isSelected() && statement.internal()) {
                hidden++;
                continue;
            }
            rows.add(row);
        }
        table.show(rows, units);
        statementCount.setText(rows.isEmpty() ? hidden > 0 ? "none, apart from " + hidden + " of Oracle\u2019s own" : "nothing matches"
            : Units.count(rows.size()) + " different" + (analysis.period == null ? "" : ", started in this period"));
        map();
    }

    /** Matches the table's columns to its width, and the strip to both. */
    private void fitTable() {
        table.fit(tableScroll.getViewport().getWidth());
        map();
    }
    private void map() {
        strip.show(table.rows(), units);
        Rectangle view = tableScroll.getViewport().getViewRect();
        double tall = Math.max(1, table.getRowHeight() * table.getRowCount());
        strip.view(Math.min(1, view.y / tall), Math.min(1, (view.y + view.height) / tall));
    }
    /** Puts the row that share of the way down in the middle. */
    private void scrollTo(double share) {
        JViewport view = tableScroll.getViewport();
        int tall = table.getRowHeight() * table.getRowCount(), most = Math.max(0, tall - view.getHeight());
        view.setViewPosition(new Point(0, (int) Math.max(0, Math.min(most, share * tall - view.getHeight() / 2d))));
    }

    // -- The drawer -----------------------------------------------------------

    void open(Analysis.Row row, Drawer.Page wanted) {
        Tip.hide(getRootPane());
        drawer.show(analysis, row, units, wanted);
        drawer.setVisible(true);
        stage.revalidate();
        stage.repaint();
        table.select(row.statement);
    }
    private void closeDrawer() {
        Tip.hide(getRootPane());
        if (!drawer.isVisible()) return;
        drawer.setVisible(false);
        drawer.forget();
        stage.repaint();
    }
    private void escape() {
        if (drawer.isVisible()) closeDrawer();
        else if (analysis != null && analysis.period != null) pick(null);
    }

    // -- Choices --------------------------------------------------------------

    void setUnits(Units wanted) {
        units = wanted;
        settings.setUnits(wanted);
        sessions.setUnits(wanted);
        if (analysis != null) refresh();
    }
    private void switchLook() {
        appearance = Theme.now().dark() ? Theme.Appearance.WHITE : Theme.Appearance.BLACK;
        settings.setAppearance(appearance);
        apply();
    }
    void apply() {
        Theme.apply(appearance, systemDark);
        showLook();
        if (drawer.isVisible()) refresh();
    }
    private void showLook() {
        look.setText(Theme.now().dark() ? "White" : "Black");
        look.setIcon(new Ui.Glyph(Theme.now().dark() ? Ui.Shape16.SUN : Ui.Shape16.MOON));
    }
    /** Until a look has been chosen, it follows the system's. */
    private void followSystem() {
        if (appearance != Theme.Appearance.SYSTEM) return;
        new SwingWorker<Boolean, Void>() {
            @Override protected Boolean doInBackground() { return Theme.systemIsDark(); }
            @Override protected void done() {
                try {
                    if (get() == systemDark || appearance != Theme.Appearance.SYSTEM) return;
                    systemDark = !systemDark;
                    apply();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    // Then the look stays as it is.
                }
            }
        }.execute();
    }

    // -- For tests and pictures -----------------------------------------------

    Analysis analysis() { return analysis; }
    StatementTable table() { return table; }
    TimelineChart timeline() { return timeline; }
    ProfileStrip strip() { return strip; }
    Drawer drawer() { return drawer; }
    boolean drawerOpen() { return drawer.isVisible(); }
    JTextField find() { return find; }
    JCheckBox internal() { return internal; }
    JScrollPane page() { return pageScroll; }
    boolean reading() { return cancelled != null; }
}
