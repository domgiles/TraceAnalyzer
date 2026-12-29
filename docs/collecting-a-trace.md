# Collecting a trace

There are three steps: switch tracing on for the right session, let it do whatever's slow, and switch it off again. Then you go and
find the file.

These examples are for Oracle Database 12c onwards, which is what Trace Analyzer is aimed at.

## Before you start

- **Trace as little as you can.** One slow session for a few minutes is far more useful than the whole database for an hour. Tracing
  slows things down a bit, and the files get big. Mine came to 2.3 GB for 16 users over ten minutes.
- **Check there's room** on the disk where the trace files go.
- **You'll need the privilege to do it.** `DBMS_MONITOR` is normally for DBAs, so you may have to ask for `EXECUTE` on it. For your own
  session, `ALTER SESSION` is enough if you use `DBMS_SESSION`, as shown below.
- **If you're using pluggable databases**, connect to the one your application uses first.
- **Bind values are real data.** If you trace them, the file could hold customer names, account numbers, anything. Leave them out if
  that's a problem, and be careful who you send it to.

## What to ask for

All of these take the same three options:

| Option | What I'd use | Why |
|---|---|---|
| `waits` | `TRUE` | Without it you only get CPU, and can't see what the rest of the time was spent on |
| `binds` | `TRUE`, unless the data's sensitive | Shows you the values behind a slow execution |
| `plan_stat` | Leave it out | You get the plan from each cursor's first execution. `'all_executions'` gives you all of them, and a much bigger file |

## Your own session

This is the easiest one, and a good place to start. Giving the file a name of its own makes it much easier to find.

```sql
alter session set tracefile_identifier = 'slow_report';

exec dbms_monitor.session_trace_enable(waits => true, binds => true);

-- run whatever's slow

exec dbms_monitor.session_trace_disable;
```

If you can't use `DBMS_MONITOR`, `exec dbms_session.session_trace_enable(waits => true, binds => true);` does the same job. Use
`dbms_session.session_trace_disable` to stop it.

## Somebody else's session

Find it first:

```sql
select sid, serial#, username, module, program
from   v$session
where  type = 'USER' and username is not null;
```

Then switch tracing on for it, using its `SID` and `SERIAL#`:

```sql
exec dbms_monitor.session_trace_enable(session_id => 216, serial_num => 22779, waits => true, binds => true);

-- give it a few minutes

exec dbms_monitor.session_trace_disable(session_id => 216, serial_num => 22779);
```

## An application with a connection pool

With a connection pool there's no one session to trace, because the work moves around between them. Trace the service your application
connects to instead. Every session using it gets its own file, and you can open the lot together.

```sql
exec dbms_monitor.serv_mod_act_trace_enable(service_name => 'soe', waits => true, binds => true);

-- run the workload

exec dbms_monitor.serv_mod_act_trace_disable(service_name => 'soe');
```

If your application sets a module, you can narrow it down. Whatever you switch on with a module, you have to switch off with the same
one.

```sql
exec dbms_monitor.serv_mod_act_trace_enable(service_name => 'soe', module_name => 'New Order', waits => true, binds => true);
exec dbms_monitor.serv_mod_act_trace_disable(service_name => 'soe', module_name => 'New Order');
```

Or if it sets a client identifier, you can follow one user around:

```sql
exec dbms_monitor.client_id_trace_enable(client_id => 'jsmith', waits => true, binds => true);
exec dbms_monitor.client_id_trace_disable(client_id => 'jsmith');
```

## Check that it's off

Please don't skip this. Tracing by service, module or client carries on until somebody stops it, even if the database is restarted. This
shows anything that's still on:

```sql
select trace_type, primary_id, qualifier_id1, waits, binds
from   dba_enabled_traces;
```

You want `no rows selected`. It doesn't list tracing you switched on for a single session, but that stops when the session disconnects.

## Finding the file

For your own session, just ask:

```sql
select value from v$diag_info where name = 'Default Trace File';
```

For somebody else's, while they're still connected:

```sql
select p.tracefile
from   v$session s join v$process p on p.addr = s.paddr
where  s.sid = 216 and s.serial# = 22779;
```

If you traced a service, look in the trace directory for files changed since you started. They'll be called something like
`FREE_ora_15110.trc`. On RAC, each instance writes its own files, so look on every node.

```sql
select value from v$diag_info where name = 'Diag Trace';
```

Copy the `.trc` files to your machine. You don't need the `.trm` files next to them. Keep the original names, because that's how files
that belong together are matched up.

### If you can't log on to the server

From 12.2 you can read a trace file with a query, as long as you've got access to the view. In SQL*Plus:

```sql
set heading off feedback off pagesize 0 linesize 32767 trimspool on long 1000000 longchunksize 32767 termout off
spool FREE_ora_17770_slow_report.trc
select payload
from   v$diag_trace_file_contents
where  trace_filename = 'FREE_ora_17770_slow_report.trc'
order  by line_number;
spool off
```

Put it in a script and run it with `@`, otherwise `termout off` doesn't do anything and SQL*Plus will add its prompts to your file. It's
fine for small files. For anything big, get somebody to copy it for you.

## If something's missing

**The trace was cut short.** `max_dump_file_size` limits how big a trace can get. You can raise it for your own session before you
start:

```sql
alter session set max_dump_file_size = unlimited;
```

To do it for a service you'd need `alter system`. Make a note of the old value and put it back afterwards.

**"It continues an earlier file that isn't here."** Oracle has split a long trace into several files and you haven't got the first part,
so go back and look for it. You'll also see this if you set `tracefile_identifier` after you'd switched tracing on, because Oracle starts
a new file when the name changes. Set it first and everything ends up in one place.

**There's no SQL text.** The statement was already open when you switched tracing on. Start tracing before the application connects if
you can.

**There's no plan.** Oracle writes the plan after the first execution or when the cursor's closed, so a statement that was already
running may not have one. Again, tracing from the start sorts it out.
