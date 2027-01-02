package com.dom.traceanalyzer.ui;

import com.dom.traceanalyzer.collect.*;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

/** Draws the collecting dialogs over a made-up database, without opening one. */
public final class CollectPictures {
    private static File folder;
    private static CollectDialog dialog;
    private static CollectDialogTest.Fake fake;

    public static void main(String[] args) throws Exception {
        folder = new File(args[0]);
        folder.mkdirs();
        for (Theme.Appearance look : List.of(Theme.Appearance.WHITE, Theme.Appearance.BLACK)) {
            String dark = look == Theme.Appearance.BLACK ? "-black" : "";
            open(look, false);
            shoot("collect-add" + dark);
            open(look, true);
            shoot("collect-connect" + dark);
            go();
            shoot("collect-choose" + dark);
            SwingUtilities.invokeAndWait(() -> dialog.sessions().toggle(3));
            shoot("collect-pool" + dark);
            press("Trace the whole application");
            Thread.sleep(300);
            shoot("collect-application" + dark);
            press("One user");
            shoot("collect-client" + dark);
            press("Sessions");
            SwingUtilities.invokeAndWait(() -> dialog.sessions().toggle(0));
            go();
            shoot("collect-run" + dark);
            SwingUtilities.invokeAndWait(dialog::leave);
            shoot("collect-leave" + dark);
            SwingUtilities.invokeAndWait(dialog::leave);
            fake.stopFails = new java.sql.SQLException("No more data to read from socket");
            go();
            shoot("collect-stuck" + dark);
            open(look, true);
            fake.missing = List.of("grant execute on sys.dbms_monitor to trace_user;", "grant select on sys.dba_enabled_traces to trace_user;");
            go();
            shoot("collect-missing" + dark);
            open(look, true);
            fake.leftovers = List.of(new Collector.Leftover("Service orders, module New order", new Target.Application("orders", "New order")));
            go();
            shoot("collect-leftover" + dark);
        }
        System.exit(0);
    }
    private static void open(Theme.Appearance look, boolean any) throws Exception {
        Path home = Files.createTempDirectory("traceanalyzer-pictures");
        Databases databases = new Databases(home);
        if (any) databases.put(new Database("Order entry", "//db1.example.com:1521/orders", "trace_user", "not-a-password"));
        fake = new CollectDialogTest.Fake();
        CollectDialogTest.Fake mine = fake;
        SwingUtilities.invokeAndWait(() -> {
            Theme.apply(look, false);
            dialog = new CollectDialog(null, databases, home, (database, password) -> mine, path -> { });
        });
    }
    private static void go() throws Exception {
        SwingUtilities.invokeAndWait(() -> dialog.main().doClick());
        Thread.sleep(500);
    }
    private static void press(String text) throws Exception {
        SwingUtilities.invokeAndWait(() -> find(dialog.getContentPane(), text).doClick());
    }
    private static javax.swing.AbstractButton find(Container in, String text) {
        for (java.awt.Component each : in.getComponents()) {
            if (each instanceof javax.swing.AbstractButton button && text.equals(button.getText())) return button;
            if (each instanceof Container inner && find(inner, text) != null) return find(inner, text);
        }
        return null;
    }
    private static void shoot(String name) throws Exception {
        for (int i = 0; i < 3; i++) SwingUtilities.invokeAndWait(() -> dialog.validate());
        SwingUtilities.invokeAndWait(() -> {
            Container view = dialog.getLayeredPane();
            BufferedImage image = new BufferedImage(view.getWidth() * 2, view.getHeight() * 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            g.scale(2, 2);
            view.printAll(g);
            g.dispose();
            try { ImageIO.write(image, "png", new File(folder, name + ".png")); }
            catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        });
    }
}
