package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.collect.Running;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.*;
import java.util.List;
import javax.swing.*;
import javax.swing.table.*;

/** The sessions running on a database. Clicking one, or pressing the space bar on it, picks it. */
final class SessionTable extends JTable {
    private enum Column {
        PICK("", 34), WHO("Who", 210), DOING("Doing now", 210), FOR("For", 64), LAST("SQL", 0);
        final String title;
        final int width;
        Column(String title, int width) { this.title = title; this.width = width; }
    }
    private final boolean picking;
    private final Runnable changed;
    private final Column[] columns;
    private final Set<String> picked = new LinkedHashSet<>();
    private List<Running> rows = List.of();

    /** @param changed told when a session is picked or put back, or null when they're only for looking at */
    SessionTable(Runnable changed) {
        this.changed = changed;
        picking = changed != null;
        columns = picking ? Column.values() : new Column[] {Column.WHO, Column.DOING, Column.LAST};
        setAutoCreateColumnsFromModel(false);
        setModel(new AbstractTableModel() {
            public int getRowCount() { return rows == null ? 0 : rows.size(); }
            public int getColumnCount() { return columns.length; }
            public String getColumnName(int column) { return title(columns[column]); }
            public Object getValueAt(int row, int column) { return say(rows.get(row), columns[column]); }
        });
        for (int i = 0; i < columns.length; i++) {
            TableColumn column = new TableColumn(i, columns[i].width == 0 ? 220 : columns[i].width);
            if (columns[i].width > 0) column.setMaxWidth(picking ? columns[i].width : 330);
            if (columns[i].width > 0) column.setMinWidth(columns[i].width);
            addColumn(column);
        }
        setRowHeight(58);
        setShowGrid(false);
        setIntercellSpacing(new Dimension(0, 0));
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        setFillsViewportHeight(true);
        setDefaultRenderer(Object.class, new Cell());
        getAccessibleContext().setAccessibleName("Sessions");
        JTableHeader header = getTableHeader();
        header.setReorderingAllowed(false);
        header.setResizingAllowed(false);
        header.setPreferredSize(new Dimension(10, 32));
        header.setDefaultRenderer(new Heading());
        if (!picking) return;
        addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event)) toggle(rowAtPoint(event.getPoint()));
            }
        });
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke("SPACE"), "pick");
        getActionMap().put("pick", new AbstractAction() { @Override public void actionPerformed(ActionEvent event) { toggle(getSelectedRow()); } });
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke("ENTER"), "none"); // Left for the button.
    }

    void show(List<Running> wanted) {
        int at = getSelectedRow();
        String was = at < 0 || at >= rows.size() ? null : rows.get(at).id();
        rows = List.copyOf(wanted);
        ((AbstractTableModel) getModel()).fireTableDataChanged();
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).id().equals(was)) setRowSelectionInterval(i, i);
    }
    List<Running> rows() { return rows; }
    Set<String> picked() { return picked; }
    void toggle(int row) {
        if (row < 0 || row >= rows.size()) return;
        String id = rows.get(row).id();
        if (!picked.remove(id)) picked.add(id);
        repaint();
        changed.run();
    }

    private String title(Column column) {
        return column == Column.LAST && !picking ? "Trace file" : column.title;
    }
    private String say(Running row, Column column) {
        return switch (column) {
            case PICK -> picked.contains(row.id()) ? "Picked" : "Not picked";
            case WHO -> row.user() + ", " + about(row) + ", " + row.id();
            case DOING -> row.activity() + ", " + row.doing();
            case FOR -> time(row);
            case LAST -> picking ? row.sql() : row.file();
        };
    }
    private static String about(Running row) {
        String machine = row.machine().replaceFirst("^.*\\\\", "").replaceFirst("^([^.]*[A-Za-z][^.]*)\\..*$", "$1");
        return (row.module().isEmpty() ? row.program() : row.module()) + (machine.isEmpty() ? "" : " \u00b7 " + machine);
    }
    static String time(Running row) {
        long s = row.seconds();
        return s < 1 ? "now" : s < 60 ? s + " s" : s < 3600 ? s / 60 + " min" : s < 86400 ? s / 3600 + " h" : s / 86400 + " days";
    }
    static Color colour(String activity) {
        Color colour = Theme.series(activity.equals("Idle") ? Theme.UNACCOUNTED : activity);
        return colour == null ? Theme.series("Other") : colour;
    }
    @Override public String getToolTipText(MouseEvent event) {
        int row = rowAtPoint(event.getPoint());
        if (row < 0 || !picking) return null;
        String sql = rows.get(row).sql();
        return sql.isEmpty() || sql.startsWith("<") ? null : Ui.clip(sql, getFontMetrics(Ui.font(0, Font.PLAIN)), 900);
    }

    private final class Heading extends JComponent implements TableCellRenderer {
        private Column column;
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int row, int index) {
            column = columns[index];
            return this;
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            g.setColor(Theme.now().card());
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setColor(Theme.now().border());
            g.fillRect(0, getHeight() - 1, getWidth(), 1);
            g.setFont(Ui.font(-1, Font.PLAIN));
            g.setColor(Theme.now().muted());
            g.drawString(title(column), column == Column.FOR ? getWidth() - 8 - g.getFontMetrics().stringWidth(title(column)) : 9, 20);
            g.dispose();
        }
    }

    /** A label only so that screen readers have its text; it draws itself. */
    private final class Cell extends JLabel implements TableCellRenderer {
        private Running row;
        private Column column;
        private boolean focused;
        Cell() { putClientProperty("html.disable", Boolean.TRUE); }
        @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focused, int index, int at) {
            row = rows.get(index);
            column = columns[at];
            this.focused = picking && selected && SessionTable.this.isFocusOwner();
            setText((String) value);
            return this;
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            Theme.Palette p = Theme.now();
            boolean on = picked.contains(row.id());
            g.setColor(on ? p.selection() : p.card());
            g.fillRect(0, 0, getWidth(), getHeight());
            g.setColor(p.line());
            g.fillRect(0, getHeight() - 1, getWidth(), 1);
            switch (column) {
                case PICK -> {
                    Shape box = new RoundRectangle2D.Float(10.5f, 8.5f, 15, 15, 4, 4);
                    g.setColor(on ? Theme.PRIMARY : p.field());
                    g.fill(box);
                    g.setColor(on ? Theme.PRIMARY : focused ? p.accent() : p.border());
                    g.draw(box);
                    if (on) {
                        g.setColor(Color.WHITE);
                        g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        g.draw(new Line2D.Float(14, 16.5f, 17, 19.5f));
                        g.draw(new Line2D.Float(17, 19.5f, 22.5f, 12.5f));
                    }
                }
                case WHO -> {
                    draw(g, row.user(), Ui.font(0, Font.BOLD), p.text(), 9, 20);
                    draw(g, about(row), Ui.font(-1, Font.PLAIN), p.muted(), 9, 36);
                    draw(g, row.id(), Ui.font(-1, Font.PLAIN), p.muted(), 9, 51);
                }
                case DOING -> {
                    g.setColor(colour(row.activity()));
                    g.fill(new RoundRectangle2D.Float(9, 11, 10, 10, 4, 4));
                    draw(g, row.activity(), Ui.font(0, Font.PLAIN), p.text(), 26, 20);
                    draw(g, row.doing(), Ui.font(-1, Font.PLAIN), p.muted(), 9, 36);
                }
                case FOR -> {
                    g.setFont(Ui.font(0, Font.PLAIN));
                    g.setColor(p.text());
                    String text = time(row);
                    g.drawString(text, getWidth() - 8 - g.getFontMetrics().stringWidth(text), 20);
                }
                case LAST -> draw(g, picking ? row.sql() : row.file(), Ui.mono(12), picking ? p.muted() : p.text(), 9, 20);
            }
            if (focused) {
                g.setColor(p.accent());
                g.fillRect(0, 0, getWidth(), 1);
                g.fillRect(0, getHeight() - 1, getWidth(), 1);
            }
            g.dispose();
        }
        private void draw(Graphics2D g, String text, Font face, Color colour, int x, int y) {
            g.setFont(face);
            g.setColor(colour);
            g.drawString(Ui.clip(text, g.getFontMetrics(), getWidth() - x - 8), x, y);
        }
    }
}
