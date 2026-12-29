package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Analysis;
import com.dom.traceanalyzer.kernel.Analysis.Measure;
import com.dom.traceanalyzer.kernel.Statement;
import com.dom.traceanalyzer.kernel.Timeline;
import com.dom.traceanalyzer.kernel.WaitClass;
import com.dom.traceanalyzer.kernel.Waits;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;
import javax.swing.*;
import javax.swing.table.*;

/** One row for each statement. Clicking a heading sorts by it, and clicking it again turns the order round. */
final class StatementTable extends JTable {
    enum Column {
        RANK("Top five", 92, null, "Its place among all the statements, when that's in the first five"),
        SQL("SQL", 0, null, "The text, then its SQL ID and what it does"),
        EXECUTIONS("Execs", 60, row -> row.executions, "Times it was executed"),
        ELAPSED("Elapsed", 74, row -> row.elapsed, "Elapsed time, leaving out SQL run inside it"),
        EACH("Each", 66, Analysis.Row::each, "Average elapsed time of an execution"),
        CPU("CPU", 68, row -> row.cpu, "CPU time, leaving out SQL run inside it"),
        DISK("Reads", 64, row -> row.disk, "Blocks read from disk"),
        GETS("Gets", 86, row -> row.gets, "Buffer gets: blocks read from memory, consistent and current"),
        ROWS("Rows", 74, row -> row.rows, "Rows returned or changed"),
        TIME("Time spent", 92, null, "CPU, then waits by class. Grey is time that's neither.");

        final String title, tip;
        final int width;
        final ToDoubleFunction<Analysis.Row> value;

        Column(String title, int width, ToDoubleFunction<Analysis.Row> value, String tip) {
            this.title = title;
            this.width = width;
            this.value = value;
            this.tip = tip;
        }
        boolean sorts() {
            return value != null || this == SQL;
        }
        boolean leading() {
            return this == RANK || this == SQL;
        }
    }

    /** Given up in this order when there isn't room for the SQL. */
    private static final Column[] SPARE = {Column.EACH, Column.ROWS, Column.TIME, Column.DISK, Column.GETS, Column.CPU, Column.EXECUTIONS};
    private static final int NARROWEST_SQL = 220;

    private final Consumer<Analysis.Row> opened;
    private List<Analysis.Row> rows = List.of();
    private List<Column> shown = List.of();
    private Column sort = Column.ELAPSED;
    private boolean descending = true;
    private Units units = Units.FIT;
    private Runnable reordered = () -> { };

    StatementTable(Consumer<Analysis.Row> opened) {
        this.opened = opened;
        setAutoCreateColumnsFromModel(false);
        setModel(new Model());
        setRowHeight(48);
        setShowGrid(false);
        setIntercellSpacing(new Dimension(0, 0));
        setAutoResizeMode(AUTO_RESIZE_OFF);
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        setDefaultRenderer(Object.class, new Cell());
        getAccessibleContext().setAccessibleName("Statements");
        JTableHeader header = getTableHeader();
        header.setReorderingAllowed(false);
        header.setResizingAllowed(false);
        header.setDefaultRenderer(new Heading());
        header.setPreferredSize(new Dimension(10, 32));
        header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        header.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                int index = columnAtPoint(event.getPoint());
                if (index >= 0 && shown.get(index).sorts()) sortBy(shown.get(index));
            }
        });
        addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                int index = rowAtPoint(event.getPoint());
                if (index >= 0 && SwingUtilities.isLeftMouseButton(event)) opened.accept(rows.get(index));
            }
        });
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke("ENTER"), "open");
        getActionMap().put("open", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { if (selected() != null) opened.accept(selected()); }
        });
        fit(900);
    }

    void onReorder(Runnable reordered) {
        this.reordered = reordered;
    }

    /** Puts them in the current order, keeping the statement that was selected. */
    void show(List<Analysis.Row> wanted, Units units) {
        Statement was = selected() == null ? null : selected().statement;
        this.units = units;
        rows = new ArrayList<>(wanted);
        order();
        ((Model) getModel()).fireTableDataChanged();
        select(was);
    }

    List<Analysis.Row> rows() {
        return rows;
    }
    Analysis.Row selected() {
        int index = getSelectedRow();
        return index < 0 || index >= rows.size() ? null : rows.get(index);
    }
    void select(Statement statement) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).statement == statement) {
                setRowSelectionInterval(i, i);
                return;
            }
        }
        clearSelection();
    }

    void sortBy(Column column) {
        descending = column == sort ? !descending : column != Column.SQL;
        sort = column;
        show(rows, units);
        scrollRectToVisible(new Rectangle(0, 0, 1, 1));
        getTableHeader().repaint();
        reordered.run();
    }
    private void order() {
        Comparator<Analysis.Row> by = sort == Column.SQL ? Comparator.comparing(row -> oneLine(row.statement, 400).toLowerCase(java.util.Locale.ROOT)) : Comparator.comparingDouble(sort.value);
        rows.sort(descending ? by.reversed() : by);
    }

    /** Keeps the SQL readable by leaving out what matters least. */
    void fit(int width) {
        List<Column> wanted = new ArrayList<>(List.of(Column.values()));
        for (Column spare : SPARE) {
            if (width - wanted.stream().mapToInt(column -> column.width).sum() >= NARROWEST_SQL) break;
            wanted.remove(spare);
        }
        int left = Math.max(120, width - wanted.stream().mapToInt(column -> column.width).sum());
        if (!wanted.equals(shown)) {
            shown = wanted;
            DefaultTableColumnModel columns = new DefaultTableColumnModel();
            columns.setColumnMargin(0);
            for (Column column : shown) {
                TableColumn each = new TableColumn(column.ordinal());
                each.setMinWidth(10);
                columns.addColumn(each);
            }
            setColumnModel(columns);
        }
        for (int i = 0; i < shown.size(); i++) {
            TableColumn column = getColumnModel().getColumn(i);
            column.setPreferredWidth(shown.get(i).width == 0 ? left : shown.get(i).width);
            column.setWidth(column.getPreferredWidth());
        }
    }

    @Override public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    /** SQL as it would be said in one breath. */
    static String oneLine(Statement statement, int most) {
        if (statement.sql.isEmpty()) return "(opened before tracing began)";
        String text = statement.sql.substring(0, Math.min(statement.sql.length(), most * 4)).strip().replaceAll("\\s+", " ");
        return text.length() > most ? text.substring(0, most) + "\u2026" : text;
    }

    static String kind(Statement statement) {
        return switch (statement.type) {
            case PLSQL -> "PL/SQL";
            default -> statement.type.name().toLowerCase(java.util.Locale.ROOT);
        };
    }

    /** Where a statement's time went: the names Theme knows, with microseconds. */
    record Part(String name, double time) { }

    static List<Part> parts(Statement statement) {
        com.dom.traceanalyzer.kernel.Metrics self = statement.self();
        List<Part> parts = new ArrayList<>();
        parts.add(new Part("CPU", Math.max(0, self.cpu)));
        for (WaitClass each : WaitClass.values()) {
            long time = each == WaitClass.IDLE ? 0 : statement.waits.time(each);
            if (time > 0) parts.add(new Part(each.label, time));
        }
        parts.add(new Part(Theme.UNACCOUNTED, unaccounted(statement)));
        return parts;
    }
    static long unaccounted(Statement statement) {
        com.dom.traceanalyzer.kernel.Metrics self = statement.self();
        return Math.max(0, self.elapsed - self.cpu - statement.waits.busyTime());
    }

    private final class Model extends AbstractTableModel {
        @Override public int getRowCount() { return rows == null ? 0 : rows.size(); }
        @Override public int getColumnCount() { return Column.values().length; }
        @Override public String getColumnName(int column) { return Column.values()[column].title; }
        @Override public Object getValueAt(int row, int column) { return text(rows.get(row), Column.values()[column]); }
    }

    private String text(Analysis.Row row, Column column) {
        return switch (column) {
            case RANK, TIME -> "";
            case SQL -> oneLine(row.statement, 300);
            case ELAPSED, CPU, EACH -> units.time(column.value.applyAsDouble(row));
            default -> Units.count(column.value.applyAsDouble(row));
        };
    }

    private final class Heading extends JComponent implements TableCellRenderer {
        private Column column;

        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row, int index) {
            column = shown.get(index);
            setToolTipText(column.tip);
            return this;
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            Theme.Palette p = Theme.now();
            g.setColor(p.card());
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setColor(p.border());
            g.fillRect(0, getHeight() - 1, getWidth(), 1);
            boolean sorted = column == sort;
            g.setFont(Ui.font(-1, sorted ? Font.BOLD : Font.PLAIN));
            g.setColor(sorted ? p.text() : p.muted());
            FontMetrics metrics = g.getFontMetrics();
            int arrow = sorted ? 12 : 0, wide = metrics.stringWidth(column.title), x = column.leading() ? 8 : getWidth() - 8 - wide - arrow;
            g.drawString(column.title, x, 20);
            if (sorted) {
                double left = x + wide + 4, middle = 15.5, turn = descending ? 1 : -1;
                Path2D head = new Path2D.Double();
                head.moveTo(left, middle - 2 * turn);
                head.lineTo(left + 8, middle - 2 * turn);
                head.lineTo(left + 4, middle + 3 * turn);
                head.closePath();
                g.fill(head);
            }
            g.dispose();
        }
    }

    /** A label only so that screen readers have its text; it draws itself. */
    private final class Cell extends JLabel implements TableCellRenderer {
        private Analysis.Row row;
        private Column column;
        private boolean selected, focused;

        Cell() {
            putClientProperty("html.disable", Boolean.TRUE);
        }
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int index, int at) {
            row = rows.get(index);
            column = shown.get(at);
            this.selected = selected;
            this.focused = focused;
            setText((String) value);
            return this;
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            Theme.Palette p = Theme.now();
            g.setColor(selected ? p.selection() : p.card());
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setColor(p.line());
            g.fillRect(0, getHeight() - 1, getWidth(), 1);
            int middle = getHeight() / 2;
            switch (column) {
                case RANK -> {
                    double x = 7;
                    for (Measure measure : Measure.values()) {
                        int rank = row.rank(measure);
                        if (rank < 1 || rank > 5) continue;
                        Measures.badge(g, measure, rank, x, middle - 10);
                        x += 21;
                    }
                }
                case SQL -> sql(g, p);
                case TIME -> bar(g, new Rectangle2D.Double(8, middle - 5, getWidth() - 16, 9), parts(row.statement));
                default -> {
                    g.setFont(Ui.font(0, Font.PLAIN));
                    g.setColor(p.text());
                    FontMetrics metrics = g.getFontMetrics();
                    g.drawString(getText(), getWidth() - 8 - metrics.stringWidth(getText()), middle + 5);
                }
            }
            g.dispose();
        }
        private void sql(Graphics2D g, Theme.Palette p) {
            int room = getWidth() - 14;
            g.setFont(Ui.mono(12));
            g.setColor(p.text());
            g.drawString(Ui.clip(getText(), g.getFontMetrics(), room), 8, 20);
            g.setFont(Ui.font(-1, Font.PLAIN));
            g.setColor(p.muted());
            FontMetrics metrics = g.getFontMetrics();
            String about = name(row.statement) + " \u00b7 " + kind(row.statement);
            String failed = row.errors == 0 ? "" : Units.count(row.errors) + " failed";
            g.drawString(Ui.clip(about, metrics, room), 8, 38);
            int x = 8 + metrics.stringWidth(about + " \u00b7 ");
            if (!failed.isEmpty() && x + metrics.stringWidth(failed) < room) {
                g.drawString(" \u00b7 ", x - metrics.stringWidth(" \u00b7 "), 38);
                g.setColor(p.bad());
                g.drawString(failed, x, 38);
                g.setColor(p.muted());
                x += metrics.stringWidth(failed + " \u00b7 ");
            }
            String inside = "run inside other SQL";
            if (row.statement.depth > 0 && x + metrics.stringWidth(inside) < room) g.drawString(" \u00b7 " + inside, x - metrics.stringWidth(" \u00b7 "), 38);
        }
    }

    /** The SQL ID, or what's known instead. */
    static String name(Statement statement) {
        if (statement.id.startsWith("hash:")) return "hash value " + statement.id.substring(5);
        if (statement.id.startsWith("cursor:")) return "cursor " + statement.id.substring(7);
        if (statement.id.startsWith("error:")) return "wouldn't parse";
        return statement.id;
    }

    static void bar(Graphics2D g, Rectangle2D area, List<Part> parts) {
        g.setColor(Theme.now().track());
        g.fill(area);
        double total = parts.stream().mapToDouble(Part::time).sum(), x = area.getX();
        if (total <= 0) return;
        for (Part part : parts) {
            double wide = part.time / total * area.getWidth();
            g.setColor(Theme.series(part.name));
            g.fill(new Rectangle2D.Double(x, area.getY(), wide, area.getHeight()));
            x += wide;
        }
    }
}
