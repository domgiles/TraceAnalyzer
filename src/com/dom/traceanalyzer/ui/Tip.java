package com.dom.traceanalyzer.ui;

import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import javax.swing.*;

/** What's under the pointer. One per window, drawn above everything else. */
final class Tip extends JComponent {
    /** The colour and value may be null. */
    record Line(Color swatch, String name, String value) {
        Line(String text) { this(null, text, null); }
    }

    private static final int WIDEST = 460, PAD = 11;
    private List<Line> lines = List.of();

    static void show(JComponent owner, Point at, List<Line> lines) {
        JRootPane root = SwingUtilities.getRootPane(owner);
        if (root == null) return;
        Tip tip = (Tip) root.getClientProperty(Tip.class);
        if (tip == null) {
            tip = new Tip();
            root.putClientProperty(Tip.class, tip);
            root.getLayeredPane().add(tip, JLayeredPane.POPUP_LAYER);
        }
        tip.lines = lines;
        Dimension size = tip.wanted();
        JLayeredPane pane = root.getLayeredPane();
        Point point = SwingUtilities.convertPoint(owner, at, pane);
        int x = point.x + 16;
        if (x + size.width > pane.getWidth() - 6) x = Math.max(6, point.x - 16 - size.width);
        tip.setBounds(x, Math.max(6, Math.min(pane.getHeight() - size.height - 6, point.y - size.height / 2)), size.width, size.height);
        tip.setVisible(true);
        tip.repaint();
    }

    static void hide(JComponent owner) {
        JRootPane root = SwingUtilities.getRootPane(owner);
        if (root != null && root.getClientProperty(Tip.class) instanceof Tip tip) tip.setVisible(false);
    }

    /** Never in the way of the mouse. */
    @Override public boolean contains(int x, int y) {
        return false;
    }

    private static Font face() {
        return Ui.font(-1, Font.PLAIN);
    }

    private Dimension wanted() {
        FontMetrics metrics = getFontMetrics(face());
        int width = 0;
        for (Line line : lines) width = Math.max(width, (line.swatch == null ? 0 : 17) + metrics.stringWidth(line.name) + (line.value == null ? 0 : 22 + metrics.stringWidth(line.value)));
        return new Dimension(Math.min(WIDEST, width + 2 * PAD), lines.size() * (metrics.getHeight() + 3) + 2 * PAD - 5);
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = Ui.smooth(graphics);
        Shape shape = new RoundRectangle2D.Float(.5f, .5f, getWidth() - 1f, getHeight() - 1f, 10, 10);
        g.setColor(Theme.now().card());
        g.fill(shape);
        g.setColor(Theme.now().border());
        g.draw(shape);
        g.setFont(face());
        FontMetrics metrics = g.getFontMetrics();
        int y = PAD - 2 + metrics.getAscent();
        for (Line line : lines) {
            int x = PAD, right = getWidth() - PAD;
            if (line.swatch != null) {
                g.setColor(line.swatch);
                g.fill(new RoundRectangle2D.Float(x, y - 9, 10, 10, 4, 4));
                x += 17;
            }
            g.setColor(Theme.now().text());
            if (line.value != null) {
                right -= metrics.stringWidth(line.value);
                g.drawString(line.value, right, y);
            }
            g.drawString(Ui.clip(line.name, metrics, right - x), x, y);
            y += metrics.getHeight() + 3;
        }
        g.dispose();
    }
}
