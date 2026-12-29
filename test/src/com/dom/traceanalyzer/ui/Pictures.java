package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.kernel.Analysis;
import com.dom.traceanalyzer.kernel.TraceSet;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

/** Draws the window at twice its size, without opening one. Run with "ant pictures -Dtraces=folder". */
public final class Pictures {
    private static File folder;

    public static void main(String[] args) throws Exception {
        folder = new File(args[0]);
        folder.mkdirs();
        TraceSet traces = TraceSet.load(List.of(Path.of(args[1])));
        AppSettings settings = new AppSettings(Files.createTempDirectory("traceanalyzer-pictures").resolve("preferences.properties"));
        TraceFrame[] frame = new TraceFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            Theme.apply(Theme.Appearance.WHITE, false);
            frame[0] = new TraceFrame(settings, false);
            frame[0].addNotify();
            shoot(frame[0], "empty", 1360, 700);
            frame[0].show(traces);
            shoot(frame[0], "main", 1360, 980);
            mouse(frame[0].timeline(), MouseEvent.MOUSE_MOVED, 160, 60);
            shoot(frame[0], "pointer", 1360, 980);
            mouse(frame[0].timeline(), MouseEvent.MOUSE_EXITED, -1, -1);
            Analysis.Period span = frame[0].analysis().span;
            frame[0].pick(new Analysis.Period(span.from(), span.from() + span.length() / 7));
            shoot(frame[0], "period", 1360, 1080);
            frame[0].pick(null);
            shoot(frame[0], "narrow", 1000, 700);
        });
        for (Drawer.Page page : Drawer.Page.values()) {
            SwingUtilities.invokeAndWait(() -> {
                frame[0].open(frame[0].table().rows().get(0), page);
                shoot(frame[0], "", 1360, 980);
            });
            Thread.sleep(300); // Raw trace is read in the background.
            SwingUtilities.invokeAndWait(() -> shoot(frame[0], page.name().toLowerCase(), 1360, 980));
        }
        SwingUtilities.invokeAndWait(() -> {
            Theme.apply(Theme.Appearance.BLACK, false);
            TraceFrame black = new TraceFrame(settings, true);
            black.addNotify();
            black.show(traces);
            black.choose(traces.sessions.stream().max(java.util.Comparator.comparingLong(each -> each.total().elapsed)).orElseThrow());
            shoot(black, "black", 1360, 980);
            black.open(black.table().rows().get(0), Drawer.Page.SQL);
            shoot(black, "black-sql", 1360, 980);
        });
        System.exit(0);
    }

    static void mouse(Component on, int kind, int x, int y) {
        int button = kind == MouseEvent.MOUSE_MOVED || kind == MouseEvent.MOUSE_EXITED ? 0 : MouseEvent.BUTTON1;
        on.dispatchEvent(new MouseEvent(on, kind, 0, button == 0 ? 0 : MouseEvent.BUTTON1_DOWN_MASK, x, y, 1, false, button));
    }
    static void size(TraceFrame frame, int width, int height) {
        Insets in = frame.getInsets();
        frame.setSize(width + in.left + in.right, height + in.top + in.bottom);
        for (int i = 0; i < 4; i++) { // Wrapped text and keys settle once their width is known.
            invalidate(frame);
            frame.validate();
        }
    }
    private static void invalidate(Container container) {
        container.invalidate();
        for (Component child : container.getComponents()) if (child instanceof Container inner) invalidate(inner);
    }
    static BufferedImage draw(TraceFrame frame) {
        Container view = frame.getLayeredPane();
        BufferedImage image = new BufferedImage(view.getWidth() * 2, view.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.scale(2, 2);
        view.printAll(g);
        g.dispose();
        return image;
    }
    private static void shoot(TraceFrame frame, String name, int width, int height) {
        size(frame, width, height);
        if (name.isEmpty()) return;
        BufferedImage image = draw(frame);
        try {
            ImageIO.write(image, "png", new File(folder, name + ".png"));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
