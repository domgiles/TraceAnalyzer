package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Analysis.Measure;
import java.awt.*;
import java.awt.geom.*;

/** How each measure looks: its name, colour, and the badge that marks its top five. */
final class Measures {
    private Measures() { }

    static String name(Measure measure) {
        return switch (measure) {
            case ELAPSED -> "Elapsed";
            case CPU -> "CPU";
            case DISK -> "Physical reads";
            case GETS -> "Buffer gets";
        };
    }
    static Color colour(Measure measure) {
        return Theme.series(name(measure));
    }
    static String say(Measure measure, long value, Units units) {
        return measure == Measure.ELAPSED || measure == Measure.CPU ? units.time(value) : Units.count(value);
    }

    /** A star, circle, triangle or pentagon 18 across, with a place in it unless that's 0. */
    static void badge(Graphics2D g, Measure measure, int place, double x, double y) {
        Shape shape = switch (measure) {
            case ELAPSED -> polygon(5, .5, 10.2);
            case CPU -> new Ellipse2D.Double(1, 1, 17, 17);
            case DISK -> polygon(3, 1, 11);
            case GETS -> polygon(5, 1, 9.7);
        };
        Graphics2D at = (Graphics2D) g.create();
        at.translate(x, y);
        at.setColor(colour(measure));
        at.fill(shape);
        if (place > 0) {
            at.setColor(Color.WHITE);
            at.setFont(Ui.font(0, Font.BOLD).deriveFont(10f));
            FontMetrics metrics = at.getFontMetrics();
            String text = Integer.toString(place);
            at.drawString(text, 9.5f - metrics.stringWidth(text) / 2f, measure == Measure.DISK ? 15.5f : 13.4f);
        }
        at.dispose();
    }
    /** Every other corner pulled in by a share of the radius; 1 for none. */
    private static Shape polygon(int corners, double inner, double radius) {
        Path2D path = new Path2D.Double();
        double centre = corners == 3 ? 11.2 : 10;
        for (int i = 0; i < corners * 2; i++) {
            if (inner == 1 && i % 2 == 1) continue;
            double angle = -Math.PI / 2 + i * Math.PI / corners, size = i % 2 == 0 ? radius : radius * inner;
            double x = 9.5 + Math.cos(angle) * size, y = centre + Math.sin(angle) * size;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.closePath();
        return path;
    }
}
