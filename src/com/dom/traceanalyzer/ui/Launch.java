package com.dom.traceanalyzer.ui;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import javax.swing.JFrame;

/** Puts the window up. */
public final class Launch {
    private Launch() { }

    public static void open(String... traces) throws Exception {
        List<Path> paths = Stream.of(traces).map(Path::of).toList();
        AppSettings settings = new AppSettings(Path.of(System.getProperty("user.home"), ".traceanalyzer", "preferences.properties"));
        boolean systemDark = settings.appearance() == Theme.Appearance.SYSTEM && Theme.systemIsDark();
        System.setProperty("apple.awt.application.name", "Trace Analyzer");
        AppIcon.putInDock();
        SwingStartup.run(() -> {
            Theme.apply(settings.appearance(), systemDark);
            Splash splash = new Splash();
            try {
                TraceFrame frame = new TraceFrame(settings, systemDark);
                frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
                frame.load(paths); // Gets on with reading them in the meantime.
                splash.giveWayTo(frame::open);
            } catch (RuntimeException | Error e) {
                splash.close(); // Or it would stay up, and keep the program running.
                throw e;
            }
        });
    }
}
