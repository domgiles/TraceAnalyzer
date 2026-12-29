package com.dom.traceanalyzer;

import com.dom.traceanalyzer.ui.Launch;

/** Where the application starts. */
public class TraceAnalyzer {
    private static final String HELP = """
        usage: traceanalyzer [file or folder ...]
        Opens a window on Oracle SQL trace files. Name any to have them open already.
          -h, --help   print this message""";

    public static void main(String[] args) throws Exception {
        for (String each : args) {
            if (each.equals("-h") || each.equals("--help")) {
                System.out.println(HELP);
                return;
            }
            if (each.startsWith("-")) {
                System.err.println("Unknown option " + each + "\n" + HELP);
                System.exit(2);
            }
        }
        Launch.open(args);
    }
}
