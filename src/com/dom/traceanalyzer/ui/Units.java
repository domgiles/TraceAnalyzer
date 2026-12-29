package com.dom.traceanalyzer.ui;

import java.util.Locale;

/** How times are written. They are microseconds everywhere else. */
enum Units {
    FIT("whatever fits"), SECONDS("seconds"), MILLIS("milliseconds"), MICROS("microseconds");

    final String label;

    Units(String label) {
        this.label = label;
    }

    @Override public String toString() {
        return label;
    }

    String time(double micros) {
        return switch (this) {
            case SECONDS -> String.format(Locale.UK, "%,.3f", micros / 1e6);
            case MILLIS -> String.format(Locale.UK, "%,.1f", micros / 1e3);
            case MICROS -> String.format(Locale.UK, "%,.0f", micros);
            case FIT -> fit(micros);
        };
    }

    private static String fit(double micros) {
        double size = Math.abs(micros);
        if (size >= 2 * 86400e6) return String.format(Locale.UK, "%,.0f days", micros / 86400e6);
        if (size >= 3600e6) return String.format(Locale.UK, "%d h %02d m", (long) (micros / 3600e6), (long) (size / 60e6) % 60);
        if (size >= 600e6) return String.format(Locale.UK, "%d m %02d s", (long) (micros / 60e6), (long) (size / 1e6) % 60);
        if (size >= 999.5e3) return String.format(Locale.UK, size >= 100e6 ? "%,.0f s" : "%.2f s", micros / 1e6);
        if (size >= 999.5) return String.format(Locale.UK, size < 9950 ? "%.1f ms" : "%.0f ms", micros / 1e3);
        return String.format(Locale.UK, "%.0f \u00b5s", micros);
    }

    static String count(double number) {
        return String.format(Locale.UK, "%,.0f", number);
    }

    /** One decimal place where it says something. */
    static String few(double number) {
        return number < 10 && Math.abs(number - Math.rint(number)) >= .05 ? String.format(Locale.UK, "%.1f", number) : count(number);
    }
}
