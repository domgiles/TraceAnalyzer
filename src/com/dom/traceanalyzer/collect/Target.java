package com.dom.traceanalyzer.collect;

import java.util.List;

/** What to trace. */
public sealed interface Target {
    record Sessions(List<Running> sessions) implements Target { }
    /** Everything that uses a service, or only one module of it when that isn't empty. */
    record Application(String service, String module) implements Target { }
    record Client(String id) implements Target { }

    /** Whether tracing it covers this session now. */
    default boolean covers(Running session) {
        if (this instanceof Sessions some) return some.sessions.stream().anyMatch(each -> each.sid() == session.sid() && each.serial() == session.serial());
        if (this instanceof Application all) return all.service.equals(session.service()) && (all.module.isEmpty() || all.module.equals(session.module()));
        return ((Client) this).id.equals(session.client());
    }

    /** The commands that switch it off, for when it has to be done by hand. */
    default List<String> off() {
        if (this instanceof Sessions some) return some.sessions.stream()
            .map(each -> "exec dbms_monitor.session_trace_disable(" + each.sid() + ", " + each.serial() + ");").toList();
        if (this instanceof Application all) return List.of("exec dbms_monitor.serv_mod_act_trace_disable(service_name => " + quote(all.service)
            + (all.module.isEmpty() ? "" : ", module_name => " + quote(all.module)) + ");");
        return List.of("exec dbms_monitor.client_id_trace_disable(client_id => " + quote(((Client) this).id) + ");");
    }
    private static String quote(String text) {
        return "'" + text.replace("'", "''") + "'";
    }
}
