package com.dom.traceanalyzer.ui;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JComponent;
import javax.swing.JWindow;
import javax.swing.Timer;

/** What's shown while the window is being made, in the style of SwingBench's. It's drawn, not an image, so it's sharp on any screen. */
final class Splash {
    /** Long enough to be read, for when the window is ready sooner than that. */
    private static final int LEAST_MS = 1500;

    private final JWindow window = new JWindow();
    private final long shown = System.currentTimeMillis();
    private Timer wait;

    /** Puts it up, drawn. Call on the Swing event thread. */
    Splash() {
        GraphicsDevice screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        boolean round = screen.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT);
        if (round) window.setBackground(new Color(0, 0, 0, 0));
        Art art = new Art(round, built());
        window.setContentPane(art);
        window.pack();
        window.setLocationRelativeTo(null);
        window.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) { hurry(); }
        });
        window.setVisible(true);
        art.paintImmediately(0, 0, art.getWidth(), art.getHeight());
    }

    /** Opens the program's window in place of this one, once there's been time to read it or it's been clicked. */
    void giveWayTo(Runnable open) {
        wait = new Timer((int) Math.max(1, LEAST_MS - (System.currentTimeMillis() - shown)), event -> {
            try { open.run(); } finally { close(); }
        });
        wait.setRepeats(false);
        wait.start();
    }
    private void hurry() {
        if (wait == null || !wait.isRunning()) return;
        wait.setInitialDelay(0);
        wait.restart();
    }
    void close() {
        window.dispose();
    }

    /** The day the jar was built, or null when it isn't running from one. */
    private static String built() {
        return Splash.class.getPackage().getImplementationVersion();
    }

    /** The name on the left, and on the right lines of trace becoming a timeline and the statements behind it. */
    static final class Art extends JComponent {
        private static final int[] BUSY = {12, 20, 17, 24, 20, 46, 22, 18, 26, 21, 24, 19, 62, 27, 22, 25, 20, 31, 23};
        private static final int[] TIMES = {102, 76, 50, 34, 20};
        private final boolean round;
        private final String built;

        Art(boolean round, String built) {
            this.round = round;
            this.built = built;
            setPreferredSize(new Dimension(680, 380));
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = Ui.smooth(graphics);
            Theme.Palette p = Theme.now();
            int w = getWidth(), h = getHeight(), corner = round ? 22 : 0;
            RoundRectangle2D edge = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, corner, corner);
            g.setPaint(new GradientPaint(0, 0, p.card(), w, h, tint(0.13)));
            g.fill(edge);

            arrow(g, 426, 158, 202);
            arrow(g, 580, 158, 202);
            trace(g, 364, 46, 278, 112);
            timeline(g, 364, 206, 132, 124);
            statements(g, 510, 206, 132, 124);

            g.setColor(p.accent());
            g.fill(new RoundRectangle2D.Float(40, 96, 36, 4, 4, 4));
            text(g, "Trace Analyzer", Font.BOLD, 34, p.text(), 38, 146);
            text(g, "See where the time went", Font.PLAIN, 16, p.muted(), 40, 174);
            if (built != null) text(g, built, Font.BOLD, 14, p.accent(), 40, 210);
            text(g, "Dominic Giles", Font.BOLD, 14, p.text(), 40, h - 38);

            g.setColor(p.border());
            g.setStroke(new BasicStroke(1));
            g.draw(edge);
            g.dispose();
        }

        private static Color tint(double share) {
            Color from = Theme.now().card(), to = Theme.now().accent();
            return new Color((int) (from.getRed() + (to.getRed() - from.getRed()) * share), (int) (from.getGreen() + (to.getGreen() - from.getGreen()) * share),
                (int) (from.getBlue() + (to.getBlue() - from.getBlue()) * share));
        }
        private static void text(Graphics2D g, String text, int style, float size, Color colour, int x, int y) {
            g.setFont(Ui.font(0, style).deriveFont(size));
            g.setColor(colour);
            g.drawString(text, x, y);
        }
        private static void bar(Graphics2D g, Color colour, double x, double y, double w, double h) {
            g.setColor(colour);
            g.fill(new RoundRectangle2D.Double(x, y, w, h, 4, 4));
        }
        private static void arrow(Graphics2D g, int x, int from, int to) {
            g.setColor(Theme.now().accent());
            g.setStroke(new BasicStroke(2.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
            g.drawLine(x, from, x, to - 8);
            g.fillPolygon(new int[] {x - 4, x + 4, x}, new int[] {to - 8, to - 8, to}, 3);
        }

        /** A card with a border, a little shadow and a title. */
        private static void card(Graphics2D g, String title, int x, int y, int w, int h) {
            g.setColor(new Color(0, 0, 0, 14));
            g.fill(new RoundRectangle2D.Float(x, y + 3, w, h, 10, 10));
            g.setColor(Theme.now().card());
            g.fill(new RoundRectangle2D.Float(x, y, w, h, 10, 10));
            g.setColor(Theme.now().border());
            g.setStroke(new BasicStroke(1));
            g.draw(new RoundRectangle2D.Float(x, y, w, h, 10, 10));
            g.setFont(Ui.mono(11).deriveFont(Font.BOLD));
            g.setColor(Theme.now().text());
            g.drawString(title, x + 10, y + 20);
        }
        private static void trace(Graphics2D g, int x, int y, int w, int h) {
            card(g, "TRACE FILE", x, y, w, h);
            String[] lines = {"PARSE #4: c=112, e=185, mis=1", "EXEC #4: c=96, e=142, r=1", "WAIT #4: 'db file sequential read' ela=311", "FETCH #4: c=54, e=377, p=1, r=15"};
            g.setFont(Ui.mono(10));
            for (int i = 0; i < lines.length; i++) {
                int top = y + 28 + i * 20, split = lines[i].indexOf(' ');
                g.setColor(Theme.now().line());
                g.drawLine(x + 1, top, x + w - 1, top);
                g.setColor(Theme.now().accent());
                g.drawString(lines[i].substring(0, split), x + 10, top + 14);
                g.setColor(Theme.now().muted());
                g.drawString(lines[i].substring(split), x + 10 + g.getFontMetrics().stringWidth(lines[i].substring(0, split)), top + 14);
            }
        }
        private static void timeline(Graphics2D g, int x, int y, int w, int h) {
            card(g, "TIMELINE", x, y, w, h);
            int bottom = y + h - 12;
            g.setColor(Theme.now().line());
            for (int i = 0; i < 4; i++) g.drawLine(x + 10, bottom - i * 24, x + w - 10, bottom - i * 24);
            Path2D busy = new Path2D.Double();
            double step = (w - 20d) / (BUSY.length - 1);
            for (int i = 0; i < BUSY.length; i++) {
                if (i == 0) busy.moveTo(x + 10, bottom - BUSY[i]);
                else busy.lineTo(x + 10 + i * step, bottom - BUSY[i]);
            }
            Path2D area = new Path2D.Double(busy);
            area.lineTo(x + w - 10, bottom);
            area.lineTo(x + 10, bottom);
            area.closePath();
            Color accent = Theme.now().accent();
            g.setPaint(new GradientPaint(0, bottom - 64, new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 110), 0, bottom,
                new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 24)));
            g.fill(area);
            g.setColor(accent);
            g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(busy);
        }
        /** The longest first. The darker part of each is its CPU. */
        private static void statements(Graphics2D g, int x, int y, int w, int h) {
            card(g, "STATEMENTS", x, y, w, h);
            for (int i = 0; i < TIMES.length; i++) {
                bar(g, tint(0.25), x + 10, y + 32 + i * 17, TIMES[i], 11);
                bar(g, Theme.now().accent(), x + 10, y + 32 + i * 17, TIMES[i] * (i % 2 == 0 ? 0.62 : 0.4), 11);
            }
        }
    }
}
