package com.dom.traceanalyzer.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** Choices remembered between runs, kept in ~/.traceanalyzer. */
final class AppSettings {
    private final Path file;
    private final Properties values = new Properties();

    AppSettings(Path file) {
        this.file = file;
        if (!Files.exists(file)) return;
        try (InputStream in = Files.newInputStream(file)) {
            values.load(in);
        } catch (IOException | IllegalArgumentException e) {
            values.clear(); // An unreadable file means the defaults, never a failed start.
        }
    }

    /** The folder everything's remembered in. */
    Path home() { return file.toAbsolutePath().getParent(); }

    Theme.Appearance appearance() { return choice(Theme.Appearance.class, "appearance", Theme.Appearance.SYSTEM); }
    void setAppearance(Theme.Appearance appearance) { set("appearance", appearance.name()); }

    Units units() { return choice(Units.class, "units", Units.FIT); }
    void setUnits(Units units) { set("units", units.name()); }

    /** Where traces were last opened from, or null. */
    Path folder() {
        String folder = values.getProperty("folder");
        try {
            return folder != null && Files.isDirectory(Path.of(folder)) ? Path.of(folder) : null;
        } catch (java.nio.file.InvalidPathException e) {
            return null;
        }
    }
    void setFolder(Path folder) { set("folder", folder.toString()); }

    private <E extends Enum<E>> E choice(Class<E> type, String key, E otherwise) {
        try {
            return Enum.valueOf(type, values.getProperty(key, otherwise.name()));
        } catch (IllegalArgumentException e) {
            return otherwise;
        }
    }

    /** Not being able to save a preference is no reason to interrupt anyone. */
    private void set(String key, String value) {
        if (value.equals(values.put(key, value))) return;
        try {
            Path folder = file.toAbsolutePath().getParent();
            Files.createDirectories(folder);
            Path written = Files.createTempFile(folder, "preferences", ".tmp");
            try (OutputStream out = Files.newOutputStream(written)) {
                values.store(out, "Trace Analyzer preferences");
            }
            Files.move(written, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            System.err.println("Preferences weren't saved: " + e);
        }
    }
}
