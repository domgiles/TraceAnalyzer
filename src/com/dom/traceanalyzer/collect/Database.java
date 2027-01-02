package com.dom.traceanalyzer.collect;

/** A database to collect from. The password is null unless it was saved, and may be env(NAME). */
public record Database(String name, String connect, String user, String password) {
    /** The password to connect with, looked up when it's env(NAME). */
    public static String resolve(String password) {
        if (password == null || !password.startsWith("env(") || !password.endsWith(")")) return password;
        String variable = password.substring(4, password.length() - 1);
        String value = System.getenv(variable);
        if (value == null || value.isEmpty()) throw new IllegalArgumentException("The environment variable " + variable + " isn\u2019t set.");
        return value;
    }
    @Override public String toString() {
        return name; // Never the password.
    }
}
