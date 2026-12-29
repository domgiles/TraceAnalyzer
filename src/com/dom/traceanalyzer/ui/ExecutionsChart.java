package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Analysis;
import com.dom.traceanalyzer.kernel.Analysis.Period;
import com.dom.traceanalyzer.kernel.Session;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Every execution of a statement: when it started, against how long it took on a log scale. */
final class ExecutionsChart extends Ui.Drawn {
    /** Where one is in the traces. */
    record Execution(Session session, int index) {
        long start() { return session.executions.start(index) + session.clockOffset; }
        long elapsed() { return session.executions.elapsed(index); }
        int error() { return session.executions.error(index); }
    }

    private static final int LEFT = 70, RIGHT = 12, TOP = 12, BOTTOM = 26;
    private final Period shown;
    private final Units units;
    private final List<Execution> all;
    private final int low, high;
    private Execution chosen, pointed;

    /** @param opened told of the execution clicked on */
    ExecutionsChart(List<Execution> all, Period shown, Units units, Execution chosen, Consumer<Execution> opened) {
        this.all = all;
        long first = all.stream().mapToLong(Execution::start).min().orElse(shown.from()), last = all.stream().mapToLong(Execution::start).max().orElse(shown.to());
        // The window's own times, unless they'd all be on top of one another there.
        boolean sliver = all.size() > 1 && last > first && (last - first) * 20 < shown.length();
        this.shown = sliver ? new Period(first, last) : shown;
        this.units = units;
        this.chosen = chosen;
        double least = all.stream().mapToLong(Execution::elapsed).min().orElse(1), most = all.stream().mapToLong(Execution::elapsed).max().orElse(10);
        low = (int) Math.floor(Math.log10(Math.max(1, least)));
        high = Math.max(low + 1, (int) Math.ceil(Math.log10(Math.max(1, most))));
        getAccessibleContext().setAccessibleName("Executions by start time and elapsed time");
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent event) { point(event.getPoint()); }
            @Override public void mouseExited(MouseEvent event) { point(null); }
            @Override public void mouseClicked(MouseEvent event) { if (pointed != null) { Tip.hide(ExecutionsChart.this); opened.accept(pointed); } }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    static List<Execution> of(Analysis analysis, Analysis.Row row) {
        List<Execution> found = new ArrayList<>();
        analysis.executions(row, (session, index) -> found.add(new Execution(session, index)));
        return found;
    }

    /** Elapsed times at shares of the way through them all, shortest first. */
    static long[] spread(List<Execution> all, double... shares) {
        long[] sorted = all.stream().mapToLong(Execution::elapsed).sorted().toArray();
        return Arrays.stream(shares).mapToLong(share -> sorted.length == 0 ? 0 : sorted[(int) Math.min(sorted.length - 1, Math.floor(share * sorted.length))]).toArray();
    }

    @Override public Dimension getPreferredSize() {
        return new Dimension(400, 300);
    }

    private double x(long time) {
        return LEFT + Math.max(0, Math.min(1, (time - shown.from()) / (double) shown.length())) * (getWidth() - LEFT - RIGHT);
    }
    private double y(double micros) {
        return getHeight() - BOTTOM - (Math.log10(Math.max(1, micros)) - low) / (high - low) * (getHeight() - TOP - BOTTOM);
    }

    private void point(Point at) {
        Execution nearest = null;
        double best = 100;
        if (at != null) for (Execution each : all) {
            double distance = Point2D.distanceSq(at.x, at.y, x(each.start()), y(each.elapsed()));
            if (distance < best) {
                best = distance;
                nearest = each;
            }
        }
        setCursor(Cursor.getPredefinedCursor(nearest == null ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
        if (nearest == null) Tip.hide(this);
        else {
            List<Tip.Line> lines = new ArrayList<>();
            lines.add(new Tip.Line(null, Clock.exact(nearest.start()), Sessions.name(nearest.session)));
            lines.add(new Tip.Line(null, "Elapsed", units.time(nearest.elapsed())));
            lines.add(new Tip.Line(null, "Rows", Units.count(nearest.session.executions.rows(nearest.index))));
            lines.add(new Tip.Line(null, "Buffer gets", Units.count(nearest.session.executions.logical(nearest.index))));
            if (nearest.error() != 0) lines.add(new Tip.Line(Theme.series("Application"), "Failed", ora(nearest.error())));
            Tip.show(this, new Point((int) x(nearest.start()), (int) y(nearest.elapsed())), lines);
        }
        if (nearest != pointed) {
            pointed = nearest;
            repaint();
        }
    }

    static String ora(int code) {
        return String.format("ORA-%05d", code);
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = Ui.smooth(graphics);
        Theme.Palette p = Theme.now();
        g.setFont(Ui.font(-2, Font.PLAIN));
        FontMetrics metrics = g.getFontMetrics();
        for (int power = low; power <= high; power++) {
            double y = y(Math.pow(10, power));
            g.setColor(p.line());
            g.draw(new Line2D.Double(LEFT, y, getWidth() - RIGHT, y));
            g.setColor(p.muted());
            String label = axis(power);
            g.drawString(label, LEFT - 8 - metrics.stringWidth(label), (float) y + 4);
        }
        double clear = 0;
        for (Clock.Mark mark : Clock.marks(shown.from(), shown.to(), (getWidth() - LEFT) / 105)) {
            int half = metrics.stringWidth(mark.label()) / 2;
            double x = x(mark.at());
            if (x - half < clear || x + half > getWidth()) continue;
            g.drawString(mark.label(), (float) x - half, getHeight() - 6);
            clear = x + half + 12;
        }
        // One dot is enough for any that would land on the same spot, however many there are.
        Set<Long> drawn = new HashSet<>();
        for (boolean failed : new boolean[]{false, true}) {
            Color colour = Theme.series(failed ? "Application" : "User I/O");
            g.setColor(new Color(colour.getRed(), colour.getGreen(), colour.getBlue(), 165));
            for (Execution each : all) {
                if (each.error() != 0 != failed) continue;
                double x = x(each.start()), y = y(each.elapsed());
                if (drawn.add((Math.round(x * 1.5) << 24 | Math.round(y * 1.5) << 1) + (failed ? 1 : 0))) g.fill(new Ellipse2D.Double(x - 3.5, y - 3.5, 7, 7));
            }
        }
        for (Execution each : new Execution[]{chosen, pointed}) {
            if (each == null) continue;
            g.setColor(p.text());
            g.setStroke(new BasicStroke(1.5f));
            g.draw(new Ellipse2D.Double(x(each.start()) - 5.5, y(each.elapsed()) - 5.5, 11, 11));
        }
        g.dispose();
    }

    private static String axis(int power) {
        long size = (long) Math.pow(10, power % 3);
        return power < 3 ? size + " \u00b5s" : power < 6 ? size + " ms" : Units.count(Math.pow(10, power - 6)) + " s";
    }
}
