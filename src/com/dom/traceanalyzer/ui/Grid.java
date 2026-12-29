package com.dom.traceanalyzer.ui;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;

/** A small table to read rather than work with, as tall as its rows. Text too long for its column shows in full under the pointer. */
final class Grid extends Ui.Drawn {
    /** Columns take the room their contents need; the stretchy one gives way or takes up the slack. */
    record Column(String title, boolean leading, boolean mono, boolean muted, boolean stretchy) {
        static Column number(String title) { return new Column(title, false, false, false, false); }
        static Column text(String title) { return new Column(title, true, false, false, true); }
        static Column code(String title) { return new Column(title, true, true, false, true); }
        static Column note(String title) { return new Column(title, true, false, true, false); }
    }
    /** Either text, or a bar when the share isn't negative. */
    record Cell(String text, int indent, double share, Color colour) {
        static Cell of(String text) { return new Cell(text, 0, -1, null); }
        static Cell bar(double share, Color colour) { return new Cell("", 0, share, colour); }
    }

    private static final int ROW = 32, HEAD = 30, PAD = 8, INDENT = 12;
    private final List<Column> columns;
    private final List<List<Cell>> rows = new ArrayList<>();
    private int strong = -1, bars = 110;

    Grid(String name, Column... columns) {
        this.columns = List.of(columns);
        getAccessibleContext().setAccessibleName(name);
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent event) { point(event.getPoint()); }
            @Override public void mouseExited(MouseEvent event) { Tip.hide(Grid.this); }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    Grid add(Cell... cells) {
        rows.add(List.of(cells));
        return this;
    }
    Grid add(String... cells) {
        List<Cell> row = new ArrayList<>();
        for (String cell : cells) row.add(Cell.of(cell));
        rows.add(row);
        return this;
    }
    /** Makes the last row stand out, for a total. */
    Grid total() {
        strong = rows.size() - 1;
        return this;
    }
    Grid bars(int width) {
        bars = width;
        return this;
    }
    List<List<Cell>> rows() {
        return rows;
    }

    @Override public Dimension getPreferredSize() {
        return new Dimension(300, HEAD + rows.size() * ROW);
    }

    private Font face(int column, int row) {
        return columns.get(column).mono ? Ui.mono(12) : Ui.font(0, row == strong ? Font.BOLD : Font.PLAIN);
    }
    private int[] widths() {
        int[] widths = new int[columns.size()];
        int used = 0, stretchy = -1;
        for (int c = 0; c < widths.length; c++) {
            widths[c] = getFontMetrics(Ui.font(-1, Font.PLAIN)).stringWidth(columns.get(c).title);
            for (int r = 0; r < rows.size(); r++) {
                Cell cell = rows.get(r).get(c);
                widths[c] = Math.max(widths[c], cell.share >= 0 ? bars : cell.indent * INDENT + getFontMetrics(face(c, r)).stringWidth(first(cell.text)));
            }
            widths[c] += 2 * PAD;
            used += widths[c];
            if (columns.get(c).stretchy) stretchy = c;
        }
        if (stretchy >= 0) widths[stretchy] = Math.max(80, widths[stretchy] + getWidth() - used);
        return widths;
    }
    private static String first(String text) {
        String line = text.length() > 500 ? text.substring(0, 500) : text;
        int end = line.indexOf('\n');
        return end < 0 ? line : line.substring(0, end) + " \u2026";
    }

    private void point(Point at) {
        int row = Math.floorDiv(at.y - HEAD, ROW), x = 0;
        int[] widths = widths();
        if (row >= 0 && row < rows.size()) for (int c = 0; c < widths.length; x += widths[c++]) {
            if (at.x < x || at.x >= x + widths[c]) continue;
            Cell cell = rows.get(row).get(c);
            if (getFontMetrics(face(c, row)).stringWidth(first(cell.text)) + cell.indent * INDENT <= widths[c] - 2 * PAD) break;
            List<Tip.Line> lines = new ArrayList<>();
            for (int from = 0; from < Math.min(cell.text.length(), 700); from += 70) lines.add(new Tip.Line(cell.text.substring(from, Math.min(cell.text.length(), from + 70)).replace('\n', ' ')));
            Tip.show(this, at, lines);
            return;
        }
        Tip.hide(this);
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = Ui.smooth(graphics);
        Theme.Palette p = Theme.now();
        int[] widths = widths();
        g.setColor(p.border());
        g.fillRect(0, HEAD - 1, getWidth(), 1);
        int x = 0;
        for (int c = 0; c < widths.length; x += widths[c++]) {
            Column column = columns.get(c);
            draw(g, column.title, Ui.font(-1, Font.PLAIN), p.muted(), column.leading, x, 19, widths[c]);
            for (int r = 0; r < rows.size(); r++) {
                Cell cell = rows.get(r).get(c);
                int y = HEAD + r * ROW;
                if (cell.share >= 0) {
                    Rectangle2D track = new Rectangle2D.Double(x + PAD, y + 11, widths[c] - 2 * PAD, 9);
                    g.setColor(p.track());
                    g.fill(track);
                    g.setColor(cell.colour);
                    g.fill(new Rectangle2D.Double(track.getX(), track.getY(), track.getWidth() * Math.min(1, cell.share), 9));
                } else draw(g, first(cell.text), face(c, r), column.muted ? p.muted() : p.text(), column.leading, x + cell.indent * INDENT, y + 20, widths[c] - cell.indent * INDENT);
            }
        }
        g.setColor(p.line());
        for (int r = 1; r <= rows.size(); r++) g.fillRect(0, HEAD + r * ROW - 1, getWidth(), 1);
        g.dispose();
    }
    private static void draw(Graphics2D g, String text, Font face, Color colour, boolean leading, int x, int y, int width) {
        g.setFont(face);
        g.setColor(colour);
        FontMetrics metrics = g.getFontMetrics();
        String clipped = Ui.clip(text, metrics, width - 2 * PAD + 1);
        g.drawString(clipped, leading ? x + PAD : x + width - PAD - metrics.stringWidth(clipped), y);
    }

    /** Used where there's nothing to put in one. */
    static JComponent note(String text) {
        return new Ui.Drawn() {
            private List<String> lines() {
                FontMetrics metrics = getFontMetrics(Ui.font(0, Font.PLAIN));
                List<String> lines = new ArrayList<>();
                StringBuilder line = new StringBuilder();
                int room = getWidth() == 0 ? 640 : getWidth();
                for (String word : text.split(" ")) {
                    if (line.length() > 0 && metrics.stringWidth(line + " " + word) > room) {
                        lines.add(line.toString());
                        line.setLength(0);
                    }
                    line.append(line.length() == 0 ? "" : " ").append(word);
                }
                lines.add(line.toString());
                return lines;
            }
            @Override public Dimension getPreferredSize() { return new Dimension(200, lines().size() * 20); }
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = Ui.smooth(graphics);
                g.setFont(Ui.font(0, Font.PLAIN));
                g.setColor(Theme.now().muted());
                int y = 14;
                for (String line : lines()) {
                    g.drawString(line, 0, y);
                    y += 20;
                }
                g.dispose();
            }
            { getAccessibleContext().setAccessibleName(text); }
        };
    }
}
