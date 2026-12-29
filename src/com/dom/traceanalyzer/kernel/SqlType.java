package com.dom.traceanalyzer.kernel;

/** What a statement does, from the oct= command code in the trace. */
public enum SqlType {
    SELECT, INSERT, UPDATE, DELETE, MERGE, PLSQL, TRANSACTION, SESSION, OTHER;

    static SqlType of(int oct) {
        return switch (oct) {
            case 2 -> INSERT;
            case 3 -> SELECT;
            case 6 -> UPDATE;
            case 7 -> DELETE;
            case 47, 170 -> PLSQL;
            case 189 -> MERGE;
            case 44, 45, 46, 48 -> TRANSACTION;
            case 42 -> SESSION;
            default -> OTHER;
        };
    }
}
