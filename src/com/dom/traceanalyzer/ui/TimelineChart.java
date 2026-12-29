package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Analysis;
import com.dom.traceanalyzer.kernel.Analysis.Period;
import com.dom.traceanalyzer.kernel.Session;
import com.dom.traceanalyzer.kernel.Timeline;
import com.dom.traceanalyzer.kernel.WaitClass;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * What was going on: average active sessions by CPU and wait class, then the busiest sessions on a line each, all against the same time.
 * Dragging across it picks a period.
 */
final class TimelineChart extends Ui.Drawn {
    /** In the order they're stacked. Idle time is left out. */
    private static final int[] SERIES = {Timeline.CPU, WaitClass.USER_IO.ordinal(), WaitClass.SYSTEM_IO.ordinal(), WaitClass.COMMIT.ordinal(), WaitClass.CONCURRENCY.ordinal(),
        WaitClass.APPLICATION.ordinal(), WaitClass.CONFIGURATION.ordinal(), WaitClass.CLUSTER.ordinal(), WaitClass.NETWORK.ordinal(), WaitClass.SCHEDULER.ordinal(), WaitClass.OTHER.ordinal()};
    private static final int LEFT = 112, RIGHT = 10, TOP = 8, PLOT = 134, LANES = PLOT + 26, LANE = 22, GAP = 3, SLICES = 240, MOST_LANES = 12;

    private final Consumer<Period> chosen;
    private Period span = new Period(0, 1), picked;
    private List<Session> lanes = List.of();
    /** Average active sessions, by series then slice. */
    private double[][] total = new double[SERIES.length][SLICES];
    private double[][][] each = new double[0][][];
    private double most = 1;
    private BufferedImage picture;
    private Object pictured;
    private int pointer = -1;
    private long dragged = Long.MIN_VALUE;
    private Period before;

    /** Told of the period picked, or null for all of it. */
    TimelineChart(Consumer<Period> chosen) {
        this.chosen = chosen;
        setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        getAccessibleContext().setAccessibleName("Activity over time by wait class, with a line for each busy session");
        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                if (!javax.swing.SwingUtilities.isLeftMouseButton(event) || event.getX() < LEFT) return;
                dragged = time(event.getX());
                before = picked;
            }
            @Override public void mouseDragged(MouseEvent event) { drag(event.getX()); }
            @Override public void mouseReleased(MouseEvent event) { release(); }
            @Override public void mouseMoved(MouseEvent event) { point(event.getPoint()); }
            @Override public void mouseExited(MouseEvent event) { point(null); }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void show(Analysis analysis) {
        boolean same = span.equals(analysis.span) && lanes.equals(Sessions.busiest(analysis.sessions(), MOST_LANES));
        picked = analysis.period;
        if (!same || pictured == null) {
            span = analysis.span;
            lanes = Sessions.busiest(analysis.sessions(), MOST_LANES);
            total = new double[SERIES.length][SLICES];
            each = new double[lanes.size()][][];
            double width = span.length() / (double) SLICES;
            for (Session session : analysis.sessions()) {
                double[][] own = new double[SERIES.length][];
                for (int s = 0; s < SERIES.length; s++) {
                    own[s] = session.timeline.slices(SERIES[s], span.from() - session.clockOffset, span.to() - session.clockOffset, SLICES);
                    for (int i = 0; i < SLICES; i++) total[s][i] += own[s][i] /= width;
                }
                if (lanes.contains(session)) each[lanes.indexOf(session)] = own;
            }
            most = .001;
            for (int i = 0; i < SLICES; i++) most = Math.max(most, sum(total, i) * 1.08);
            pictured = null;
            revalidate();
        }
        repaint();
    }

    /** The names of what's drawn, for the key. */
    List<String> shown() {
        List<String> names = new ArrayList<>();
        double all = 0;
        double[] sums = new double[SERIES.length];
        for (int s = 0; s < SERIES.length; s++) {
            for (double value : total[s]) sums[s] += value;
            all += sums[s];
        }
        for (int s = 0; s < SERIES.length; s++) if (sums[s] > all / 5000) names.add(name(s));
        return names;
    }

    int lanes() {
        return lanes.size();
    }

    private static String name(int series) {
        return SERIES[series] == Timeline.CPU ? "CPU" : WaitClass.values()[SERIES[series]].label;
    }
    private static double sum(double[][] series, int slice) {
        double sum = 0;
        for (double[] one : series) sum += one[slice];
        return sum;
    }

    @Override public Dimension getPreferredSize() {
        return new Dimension(600, LANES + lanes.size() * (LANE + GAP));
    }

    // -- Picking a period -----------------------------------------------------

    private double x(long time) {
        return LEFT + (time - span.from()) / (double) span.length() * (getWidth() - LEFT - RIGHT);
    }
    private long time(int x) {
        double share = (x - LEFT) / (double) Math.max(1, getWidth() - LEFT - RIGHT);
        return span.from() + Math.round(Math.max(0, Math.min(1, share)) * span.length());
    }

    void drag(int x) {
        if (dragged == Long.MIN_VALUE) return;
        Tip.hide(this);
        pointer = -1;
        long now = time(x);
        // A click that slips a little isn't a choice.
        picked = Math.abs(x(now) - x(dragged)) < 4 ? before : new Period(Math.min(now, dragged), Math.max(now, dragged));
        repaint();
    }
    private void release() {
        if (dragged == Long.MIN_VALUE) return;
        dragged = Long.MIN_VALUE;
        if (picked != before) chosen.accept(picked);
    }

    private void point(Point at) {
        if (at == null || at.x < LEFT || at.x > getWidth() - RIGHT) {
            pointer = -1;
            Tip.hide(this);
            repaint();
            return;
        }
        pointer = at.x;
        int slice = Math.min(SLICES - 1, (int) ((at.x - LEFT) / (double) (getWidth() - LEFT - RIGHT) * SLICES));
        int lane = at.y < LANES ? -1 : (at.y - LANES) / (LANE + GAP);
        boolean one = lane >= 0 && lane < lanes.size();
        double[][] from = one ? each[lane] : total;
        List<Tip.Line> lines = new ArrayList<>();
        lines.add(new Tip.Line(null, Clock.say(time(at.x), span.length()), one ? Sessions.name(lanes.get(lane)) : null));
        lines.add(new Tip.Line(null, one ? "Busy" : "Active sessions", one ? percent(sum(from, slice)) : String.format(Locale.UK, "%.2f", sum(from, slice))));
        for (int s = SERIES.length - 1; s >= 0; s--)
            if (from[s][slice] >= .005) lines.add(new Tip.Line(Theme.series(name(s)), name(s), one ? percent(from[s][slice]) : String.format(Locale.UK, "%.2f", from[s][slice])));
        Tip.show(this, at, lines);
        repaint();
    }
    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }

    // -- Drawing --------------------------------------------------------------

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = Ui.smooth(graphics);
        double scale = g.getTransform().getScaleX();
        Object now = List.of(getWidth(), getHeight(), scale, Theme.now().dark());
        if (!now.equals(pictured)) { // Thousands of shapes, and the pointer only ever moves over them.
            picture = new BufferedImage((int) Math.ceil(getWidth() * scale), (int) Math.ceil(getHeight() * scale), BufferedImage.TYPE_INT_ARGB);
            Graphics2D once = Ui.smooth(picture.createGraphics());
            once.scale(scale, scale);
            draw(once);
            once.dispose();
            pictured = now;
        }
        g.drawImage(picture, 0, 0, getWidth(), getHeight(), null);
        Theme.Palette p = Theme.now();
        if (picked != null) {
            double from = Math.max(LEFT, Math.min(getWidth() - RIGHT, x(picked.from()))), to = Math.max(LEFT, Math.min(getWidth() - RIGHT, x(picked.to())));
            g.setColor(new Color(p.card().getRed(), p.card().getGreen(), p.card().getBlue(), 184));
            g.fill(new Rectangle2D.Double(LEFT, 0, from - LEFT, getHeight()));
            g.fill(new Rectangle2D.Double(to, 0, getWidth() - RIGHT - to, getHeight()));
            g.setColor(p.accent());
            g.setStroke(new BasicStroke(1.5f));
            g.draw(new Line2D.Double(from, 0, from, getHeight()));
            g.draw(new Line2D.Double(to, 0, to, getHeight()));
        }
        if (pointer >= 0) {
            g.setColor(p.muted());
            g.setStroke(new BasicStroke(1));
            g.drawLine(pointer, 0, pointer, getHeight());
        }
        g.dispose();
    }

    private void draw(Graphics2D g) {
        Theme.Palette p = Theme.now();
        g.setFont(Ui.font(-2, Font.PLAIN));
        FontMetrics metrics = g.getFontMetrics();
        double wide = getWidth() - LEFT - RIGHT, slice = wide / SLICES;
        double step = step(most);
        for (int i = 0; i * step <= most; i++) {
            double y = y(i * step);
            g.setColor(p.line());
            g.draw(new Line2D.Double(LEFT, y, LEFT + wide, y));
            g.setColor(p.muted());
            String label = java.math.BigDecimal.valueOf(i * step).round(new java.math.MathContext(3)).stripTrailingZeros().toPlainString();
            g.drawString(label, LEFT - 8 - metrics.stringWidth(label), (float) y + 4);
        }
        double[] base = new double[SLICES];
        for (int s = 0; s < SERIES.length; s++) {
            Path2D area = new Path2D.Double();
            for (int i = 0; i < SLICES; i++) {
                double y = y(base[i] + total[s][i]);
                if (i == 0) area.moveTo(LEFT, y);
                area.lineTo(LEFT + (i + .5) * slice, y);
            }
            area.lineTo(LEFT + wide, y(base[SLICES - 1] + total[s][SLICES - 1]));
            area.lineTo(LEFT + wide, y(base[SLICES - 1]));
            for (int i = SLICES - 1; i >= 0; i--) area.lineTo(LEFT + (i + .5) * slice, y(base[i]));
            area.lineTo(LEFT, y(base[0]));
            area.closePath();
            g.setColor(Theme.series(name(s)));
            g.fill(area);
            for (int i = 0; i < SLICES; i++) base[i] += total[s][i];
        }
        g.setColor(p.muted());
        double clear = 0;
        for (Clock.Mark mark : Clock.marks(span.from(), span.to(), (int) (wide / 105))) {
            int half = metrics.stringWidth(mark.label()) / 2;
            double x = x(mark.at());
            if (x - half < clear || x + half > getWidth()) continue;
            g.drawString(mark.label(), (float) x - half, PLOT + 16);
            clear = x + half + 12;
        }

        double top = 0;
        for (double[][] own : each) for (int i = 0; i < SLICES; i++) top = Math.max(top, sum(own, i));
        for (int l = 0; l < each.length; l++) {
            int y = LANES + l * (LANE + GAP);
            String label = Ui.clip(Sessions.brief(lanes.get(l)), metrics, LEFT - 12);
            g.setColor(p.muted());
            g.drawString(label, LEFT - 8 - metrics.stringWidth(label), y + 15);
            g.setColor(p.track());
            g.fill(new Rectangle2D.Double(LEFT, y, wide, LANE));
            for (int i = 0; i < SLICES; i++) {
                double sum = sum(each[l], i), up = y + LANE;
                if (sum <= 0) continue;
                double high = Math.sqrt(sum / top) * LANE; // Rooted, so a session that's mostly waiting on its client still shows.
                for (int s = 0; s < SERIES.length; s++) {
                    double part = each[l][s][i] / sum * high;
                    if (part <= 0) continue;
                    up -= part;
                    g.setColor(Theme.series(name(s)));
                    g.fill(new Rectangle2D.Double(LEFT + i * slice, up, slice + .15, part));
                }
            }
        }
    }
    private double y(double value) {
        return PLOT - value / most * (PLOT - TOP);
    }
    private static double step(double most) {
        double size = Math.pow(10, Math.floor(Math.log10(most / 4)));
        for (double each : new double[]{1, 2, 5}) if (most / (size * each) <= 4.5) return size * each;
        return size * 10;
    }
}
