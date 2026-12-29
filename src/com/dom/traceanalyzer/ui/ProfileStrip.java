package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Analysis;
import com.dom.traceanalyzer.kernel.Analysis.Measure;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.DoubleConsumer;

/**
 * Every statement in the table at once, in the table's order: a thin mirrored bar each, with the four measures laid over one another.
 * It doubles as a map of the table. A box marks the rows in view, and clicking or dragging goes there.
 */
final class ProfileStrip extends Ui.Drawn {
    private static final Measure[] MEASURES = Measure.values();
    private List<Analysis.Row> rows = List.of();
    private Units units = Units.FIT;
    private double top, bottom = 1;

    /** Told where to go, from 0 at the top to 1. */
    ProfileStrip(DoubleConsumer go) {
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        getAccessibleContext().setAccessibleName("Profile of every statement in the table's order");
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { go.accept(event.getY() / (double) getHeight()); }
            @Override public void mouseDragged(MouseEvent event) { go.accept(event.getY() / (double) getHeight()); point(event.getPoint()); }
            @Override public void mouseMoved(MouseEvent event) { point(event.getPoint()); }
            @Override public void mouseExited(MouseEvent event) { Tip.hide(ProfileStrip.this); }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void show(List<Analysis.Row> rows, Units units) {
        this.rows = rows;
        this.units = units;
        repaint();
    }

    /** The part of the table in view, each from 0 to 1. */
    void view(double top, double bottom) {
        this.top = top;
        this.bottom = bottom;
        repaint();
    }

    private void point(Point at) {
        int index = (int) (at.y / (double) getHeight() * rows.size());
        if (index < 0 || index >= rows.size()) {
            Tip.hide(this);
            return;
        }
        Analysis.Row row = rows.get(index);
        List<Tip.Line> lines = new ArrayList<>();
        lines.add(new Tip.Line(StatementTable.oneLine(row.statement, 60)));
        for (Measure measure : MEASURES) lines.add(new Tip.Line(Measures.colour(measure), Measures.name(measure), Measures.say(measure, row.get(measure), units)));
        Tip.show(this, at, lines);
    }

    @Override public Dimension getPreferredSize() {
        return new Dimension(120, 100);
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = Ui.smooth(graphics);
        Theme.Palette p = Theme.now();
        Shape frame = new RoundRectangle2D.Float(.5f, .5f, getWidth() - 1f, getHeight() - 1f, 8, 8);
        // With more statements than there are lines to draw them on, each line shows the most any of its statements used.
        int lines = Math.min(rows.size(), getHeight());
        if (lines > 0) {
            double[][] shares = new double[MEASURES.length][lines];
            for (Measure measure : MEASURES) {
                long most = Math.max(1, rows.stream().mapToLong(row -> row.get(measure)).max().orElse(1));
                for (int i = 0; i < rows.size(); i++) {
                    int line = (int) ((long) i * lines / rows.size());
                    shares[measure.ordinal()][line] = Math.max(shares[measure.ordinal()][line], Math.sqrt(Math.max(0, rows.get(i).get(measure)) / (double) most));
                }
            }
            double high = getHeight() / (double) lines, half = getWidth() / 2d;
            List<Measure> order = new ArrayList<>(List.of(MEASURES));
            for (int line = 0; line < lines; line++) {
                int at = line;
                order.sort(Comparator.comparingDouble((Measure measure) -> shares[measure.ordinal()][at]).reversed());
                for (Measure measure : order) {
                    double wide = shares[measure.ordinal()][line] * (half - 5);
                    if (wide < .3) continue;
                    g.setColor(Measures.colour(measure));
                    g.fill(new Rectangle2D.Double(half - wide, line * high, wide * 2, Math.max(.6, high > 3 ? Math.min(high - 1, 14) : high)));
                }
            }
        }
        g.setColor(p.line());
        g.draw(frame);
        if (rows.size() > 0 && bottom - top < .999) {
            Shape box = new RoundRectangle2D.Double(1, top * getHeight() + 1, getWidth() - 2.5, Math.max(4, (bottom - top) * getHeight() - 2), 5, 5);
            Color accent = p.accent();
            g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 32));
            g.fill(box);
            g.setColor(accent);
            g.draw(box);
        }
        g.dispose();
    }
}
