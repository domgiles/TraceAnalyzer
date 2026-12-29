package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Analysis;
import com.dom.traceanalyzer.kernel.Metrics;
import com.dom.traceanalyzer.kernel.Plan;
import com.dom.traceanalyzer.kernel.RawTrace;
import com.dom.traceanalyzer.kernel.Session;
import com.dom.traceanalyzer.kernel.Statement;
import com.dom.traceanalyzer.kernel.WaitClass;
import com.dom.traceanalyzer.kernel.Waits;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import javax.swing.*;
import javax.swing.text.*;

/** Everything about one statement, sliding over the right of the window. */
final class Drawer extends Ui.Surface {
    enum Page {
        SQL("SQL"), PLAN("Plan"), WAITS("Waits"), EXECUTIONS("Executions"), RAW("Raw trace");
        final String title;
        Page(String title) { this.title = title; }
    }
    private record Raw(List<RawTrace.Bind> binds, List<String> lines) { }

    static final int WIDE = 760;
    private static final int RAW_LINES = 400;
    private final Ui.Text name = Ui.text("", 2, Font.BOLD), about = Ui.muted("", 0);
    private final Map<Page, Ui.Tab> tabs = new EnumMap<>(Page.class);
    private final JPanel body = Ui.clear(new BorderLayout());
    private Page page = Page.SQL;
    private Analysis analysis;
    private Analysis.Row row;
    private Units units = Units.FIT;
    /** The one whose raw trace is shown. */
    private ExecutionsChart.Execution execution;
    private SwingWorker<Raw, Void> reading;

    Drawer(Runnable close) {
        super(new BorderLayout(), () -> Theme.now().panel(), "l");
        setBorder(Ui.pad(0, 1, 0, 0));
        Ui.Button shut = new Ui.Button("Close", new Ui.Glyph(Ui.Shape16.CLOSE), Ui.Kind.TOOL, close);
        shut.setToolTipText("Close (Esc)");
        JPanel title = Ui.heading(name, about, shut);
        title.setBorder(Ui.pad(12, 18, 0, 12));
        JPanel strip = Ui.clear(new FlowLayout(FlowLayout.LEADING, 0, 0));
        strip.setBorder(Ui.pad(4, 6, 0, 6));
        ButtonGroup group = new ButtonGroup();
        for (Page each : Page.values()) {
            Ui.Tab tab = new Ui.Tab(each.title);
            tab.addActionListener(event -> turn(each));
            group.add(tab);
            tabs.put(each, tab);
            strip.add(tab);
        }
        Ui.Surface head = new Ui.Surface(new BorderLayout(), () -> Theme.now().panel(), "b");
        head.add(title, BorderLayout.NORTH);
        head.add(strip, BorderLayout.CENTER);
        add(head, BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);
        // Clicks between its parts belong to it, not to what's underneath.
        addMouseListener(new java.awt.event.MouseAdapter() { });
    }

    Statement statement() {
        return row == null ? null : row.statement;
    }
    Page page() {
        return page;
    }

    /** @param wanted null to stay on the same page */
    void show(Analysis analysis, Analysis.Row row, Units units, Page wanted) {
        if (this.row == null || this.row.statement != row.statement || this.analysis.traces != analysis.traces) execution = null;
        this.analysis = analysis;
        this.row = row;
        this.units = units;
        name.setText(StatementTable.name(row.statement));
        about.setText(StatementTable.kind(row.statement) + " \u00b7 " + Units.count(row.executions) + (row.executions == 1 ? " execution" : " executions") + " \u00b7 " + units.time(row.elapsed)
            + (analysis.period == null ? "" : " in this period"));
        turn(wanted == null ? page : wanted);
    }
    void forget() {
        if (reading != null) reading.cancel(true);
        analysis = null;
        row = null;
        execution = null;
        body.removeAll();
    }

    void turn(Page wanted) {
        page = wanted;
        tabs.get(wanted).setSelected(true);
        if (reading != null) reading.cancel(true);
        Ui.Column column = new Ui.Column(10);
        column.setBorder(Ui.pad(16, 18, 20, 18));
        switch (wanted) {
            case SQL -> sql(column);
            case PLAN -> plan(column);
            case WAITS -> waits(column);
            case EXECUTIONS -> executions(column);
            case RAW -> raw(column);
        }
        body.removeAll();
        body.add(Ui.scroll(column, () -> Theme.now().panel()));
        body.revalidate();
        body.repaint();
        SwingUtilities.invokeLater(column::revalidate); // Wrapped notes know their height once they have a width.
    }

    private static JComponent heading(String title, String note) {
        JPanel line = Ui.heading(Ui.text(title, 0, Font.BOLD), Ui.muted(note, 0), null);
        line.setBorder(Ui.pad(4, 0, 0, 0));
        return line;
    }

    // -- Pages ----------------------------------------------------------------

    private void sql(Ui.Column column) {
        Statement statement = row.statement;
        if (statement.sql.isBlank()) column.add(Grid.note("The trace doesn\u2019t have the text: this was already open when tracing began."));
        else {
            Ui.Button copy = new Ui.Button("Copy", new Ui.Glyph(Ui.Shape16.COPY), Ui.Kind.TOOL, () -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(statement.sql), null));
            column.add(Ui.heading(Ui.text("SQL", 0, Font.BOLD), null, copy));
            column.add(boxed(coloured(statement.sql), 270, true));
        }
        column.add(heading("By phase", "for the whole trace, leaving out SQL run inside"));
        Grid grid = new Grid("Figures by phase", Grid.Column.text(""), Grid.Column.number("Calls"), Grid.Column.number("CPU"), Grid.Column.number("Elapsed"), Grid.Column.number("Physical"),
            Grid.Column.number("Consistent"), Grid.Column.number("Current"), Grid.Column.number("Rows"));
        phase(grid, "Parse", statement.parse);
        phase(grid, "Execute", statement.execute);
        phase(grid, "Fetch", statement.fetch);
        if (statement.close.count > 0) phase(grid, "Close", statement.close);
        Metrics all = statement.self();
        phase(grid, "Total", all);
        column.add(grid.total());
        long parses = statement.parse.count, hard = statement.parse.misses;
        String note = parses == 0 ? "Not parsed while tracing was on." : parses == 1 ? "Parsed once, " + (hard == 0 ? "soft." : "hard.") : "Parsed " + Units.count(parses) + " times, " + (hard == 0 ? "none" : Units.count(hard)) + " of them hard.";
        long runs = statement.execute.count;
        if (runs > 0) note += " " + Units.few(all.logical() / (double) runs) + " gets and " + Units.few(all.rows / (double) runs) + " rows an execution.";
        Metrics inclusive = statement.inclusive;
        if (inclusive.elapsed > all.elapsed * 1.05 && inclusive.elapsed > all.elapsed + 1000) note += " With the SQL run inside it, it took " + units.time(inclusive.elapsed) + ".";
        column.add(Grid.note(note));
    }
    private void phase(Grid grid, String name, Metrics m) {
        grid.add(name, Units.count(m.count), units.time(m.cpu), units.time(m.elapsed), Units.count(m.disk), Units.count(m.query), Units.count(m.current), Units.count(m.rows));
    }

    private void plan(Ui.Column column) {
        List<Plan> plans = row.statement.plans.stream().sorted(Comparator.comparingLong((Plan plan) -> plan.reported).reversed()).toList();
        if (plans.isEmpty()) {
            column.add(Grid.note("The trace has no plan for this statement. Oracle writes one when the cursor closes, so it may still have been open when tracing stopped."));
            return;
        }
        int number = 0;
        for (Plan plan : plans) {
            number++;
            column.add(heading(plans.size() == 1 ? "What ran" : "Plan " + number + " of " + plans.size(), "added up over " + (plan.reported == 1 ? "one reported execution" : Units.count(plan.reported) + " reported executions")));
            Grid grid = new Grid("Plan", Grid.Column.code("Step"), Grid.Column.number("Expected"), Grid.Column.number("Actual"), Grid.Column.number("Gets"), Grid.Column.number("Reads"), Grid.Column.number("Time"), Grid.Column.note("")).bars(56);
            long most = Math.max(1, plan.steps.stream().mapToLong(step -> step.time).max().orElse(1));
            for (Plan.Step step : plan.steps)
                grid.add(new Grid.Cell(step.operation.replaceAll(" +", " "), step.depth, -1, null), Grid.Cell.of(step.card < 0 ? "" : Units.count(step.card)), Grid.Cell.of(Units.few(step.rows / (double) plan.reported)),
                    Grid.Cell.of(Units.count(step.query)), Grid.Cell.of(Units.count(step.disk)), Grid.Cell.of(units.time(step.time)), Grid.Cell.bar(step.time / (double) most, Theme.series("Elapsed")));
            column.add(grid);
        }
        column.add(Grid.note("Expected is the optimizer\u2019s estimate of the rows, and actual is what one execution really found. Gets, reads and time are for all of those reported, and include the steps underneath."));
    }

    private void waits(Ui.Column column) {
        record Part(String event, String group, long time, String count, String longest) { }
        List<Part> parts = new ArrayList<>();
        parts.add(new Part("On CPU", "CPU", Math.max(0, row.statement.self().cpu), "", ""));
        for (Waits.Total wait : row.statement.waits.list())
            if (wait.event().waitClass != WaitClass.IDLE) parts.add(new Part(wait.event().name, wait.event().waitClass.label, wait.time(), Units.count(wait.count()), units.time(wait.longest())));
        long other = StatementTable.unaccounted(row.statement);
        if (other > 0) parts.add(new Part(Theme.UNACCOUNTED, "", other, "", ""));
        parts.sort(Comparator.comparingLong(Part::time).reversed());
        long most = Math.max(1, parts.get(0).time());
        column.add(heading("Where the time went", "for the whole trace"));
        Grid grid = new Grid("Where the time went", Grid.Column.text("Event"), Grid.Column.note("Class"), Grid.Column.note(""), Grid.Column.number("Time"), Grid.Column.number("Waits"), Grid.Column.number("Longest"));
        for (Part part : parts)
            grid.add(Grid.Cell.of(part.event()), Grid.Cell.of(part.group()), Grid.Cell.bar(part.time() / (double) most, Theme.series(part.group().isEmpty() ? Theme.UNACCOUNTED : part.group())),
                Grid.Cell.of(units.time(part.time())), Grid.Cell.of(part.count()), Grid.Cell.of(part.longest()));
        column.add(grid);
        if (other > 0) column.add(Grid.note("Not accounted for is elapsed time that is neither CPU nor a wait in the trace. It\u2019s most often time spent queuing for a processor, or waits that weren\u2019t traced."));
        long idle = row.statement.waits.time(WaitClass.IDLE);
        if (idle > 0) column.add(Grid.note("It also spent " + units.time(idle) + " idle, mostly waiting for the client. That isn\u2019t in its elapsed time."));
    }

    private void executions(Ui.Column column) {
        List<ExecutionsChart.Execution> all = ExecutionsChart.of(analysis, row);
        if (all.isEmpty()) {
            column.add(Grid.note(analysis.period == null ? "It was never executed while tracing was on." : "It wasn\u2019t executed in this period."));
            return;
        }
        column.add(heading("Every execution", "elapsed with any SQL run inside, on a log scale"));
        column.add(new ExecutionsChart(all, analysis.shown(), units, execution, chosen -> {
            execution = chosen;
            turn(Page.RAW);
        }));
        long[] spread = ExecutionsChart.spread(all, .5, .95, 1);
        boolean failed = all.stream().anyMatch(each -> each.error() != 0);
        column.add(Grid.note("Median " + units.time(spread[0]) + ", 95th percentile " + units.time(spread[1]) + ", longest " + units.time(spread[2]) + "." + (failed ? " Red ones failed." : "")
            + " Click one for its bind values and raw trace."));
    }

    private void raw(Ui.Column column) {
        if (execution == null) execution = ExecutionsChart.of(analysis, row).stream().max(Comparator.comparingLong(ExecutionsChart.Execution::elapsed)).orElse(null);
        if (execution == null) {
            column.add(Grid.note("There\u2019s no execution to show."));
            return;
        }
        ExecutionsChart.Execution wanted = execution;
        Session session = wanted.session();
        String which = Clock.exact(wanted.start()) + " \u00b7 " + units.time(wanted.elapsed()) + " \u00b7 " + Sessions.name(session) + (wanted.error() == 0 ? "" : " \u00b7 " + ExecutionsChart.ora(wanted.error()));
        Ui.Button others = new Ui.Button("Choose another", null, Ui.Kind.LINK, () -> turn(Page.EXECUTIONS));
        column.add(Ui.heading(Ui.text(which, 0, Font.BOLD), null, others));
        JComponent waiting = Grid.note("Reading " + session.files.get(session.executions.file(wanted.index())).getFileName() + "\u2026");
        column.add(waiting);
        reading = new SwingWorker<>() {
            @Override protected Raw doInBackground() throws IOException {
                return new Raw(RawTrace.binds(session, wanted.index()), RawTrace.lines(session, wanted.index(), RAW_LINES));
            }
            @Override protected void done() {
                if (isCancelled()) return;
                column.remove(waiting);
                try {
                    fill(column, get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    column.add(Grid.note("The trace file can\u2019t be read any more. It may have been moved or deleted since it was opened."));
                }
                column.revalidate();
                column.repaint();
            }
        };
        reading.execute();
    }
    private void fill(Ui.Column column, Raw raw) {
        column.add(heading("Bind values", ""));
        if (raw.binds().isEmpty()) column.add(Grid.note("None. Either it doesn\u2019t use any, or tracing didn\u2019t include them."));
        else {
            Grid grid = new Grid("Bind values", Grid.Column.note("Bind"), Grid.Column.code("Value"));
            for (RawTrace.Bind bind : raw.binds()) grid.add(":" + (bind.position() + 1), bind.value() == null ? "(null)" : bind.value());
            column.add(grid);
        }
        column.add(heading("Raw trace", raw.lines().size() == RAW_LINES ? "the first " + RAW_LINES + " lines from where it starts" : "from where it starts"));
        JTextArea text = new JTextArea(String.join("\n", raw.lines()));
        text.setEditable(false);
        text.setFont(Ui.mono(12));
        text.setCaretPosition(0);
        text.getAccessibleContext().setAccessibleName("Raw trace");
        column.add(boxed(text, 430, false));
    }

    // -- Text -----------------------------------------------------------------

    private static JTextComponent coloured(String sql) {
        JTextPane pane = new JTextPane();
        pane.setFont(Ui.mono(12));
        pane.setEditable(false);
        pane.setText(sql.strip());
        String text = sql.strip().replace("\r\n", "\n"); // What the document counts.
        StyledDocument document = pane.getStyledDocument();
        if (text.length() < 200_000) for (SqlHighlight.Token token : SqlHighlight.tokens(text)) {
            SimpleAttributeSet style = new SimpleAttributeSet();
            StyleConstants.setForeground(style, Theme.sql(token.kind()));
            document.setCharacterAttributes(token.start(), token.end() - token.start(), style, false);
        }
        pane.setCaretPosition(0);
        pane.getAccessibleContext().setAccessibleName("SQL");
        return pane;
    }
    /** Text in a box as tall as it needs, up to a point. */
    private static JComponent boxed(JTextComponent text, int tallest, boolean wraps) {
        text.setBorder(Ui.pad(10, 12, 10, 12));
        text.setBackground(Theme.now().ground());
        text.setForeground(Theme.now().text());
        text.setCaretColor(Theme.now().text());
        JScrollPane scroll = new JScrollPane(text, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, wraps ? JScrollPane.HORIZONTAL_SCROLLBAR_NEVER : JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED) {
            @Override public Dimension getPreferredSize() {
                if (wraps && getWidth() > 0) text.setSize(getWidth() - 14, Short.MAX_VALUE);
                return new Dimension(300, Math.min(tallest, text.getPreferredSize().height + (wraps ? 2 : 16)));
            }
        };
        scroll.setBorder(BorderFactory.createLineBorder(Theme.now().line()));
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        TraceFrame.passOn(scroll);
        return scroll;
    }
}
