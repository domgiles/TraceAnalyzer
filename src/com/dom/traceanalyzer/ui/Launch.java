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
        SwingStartup.run(() -> {
            Theme.apply(settings.appearance(), systemDark);
            TraceFrame frame = new TraceFrame(settings, systemDark);
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.open();
            frame.load(paths);
        });
    }
}
