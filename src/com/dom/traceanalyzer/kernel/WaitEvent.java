package com.dom.traceanalyzer.kernel;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** A named wait event. There is one instance per name, so ids match between files and compare by identity. */
public final class WaitEvent {
    private static final ConcurrentHashMap<String, WaitEvent> BY_NAME = new ConcurrentHashMap<>();
    private static final List<WaitEvent> BY_ID = new CopyOnWriteArrayList<>();

    public final String name;
    public final WaitClass waitClass;
    final int id;

    private WaitEvent(String name, int id) {
        this.name = name;
        this.waitClass = WaitClass.of(name);
        this.id = id;
    }

    static WaitEvent named(String name) {
        WaitEvent known = BY_NAME.get(name);
        if (known != null) return known;
        synchronized (BY_ID) {
            known = BY_NAME.get(name);
            if (known == null) {
                known = new WaitEvent(name, BY_ID.size());
                BY_ID.add(known);
                BY_NAME.put(name, known);
            }
            return known;
        }
    }

    static WaitEvent withId(int id) {
        return BY_ID.get(id);
    }
}
