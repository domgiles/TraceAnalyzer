# Trace Analyzer

Trace Analyzer shows you where the time went in an Oracle Database SQL trace. Open a trace file, or a whole folder of them, and you can
see what was going on, which statements were behind it and what they were waiting for.

![Ten minutes of SwingBench Order Entry: 18 trace files, 2.9 million executions](docs/images/main.png)

A trace records nearly everything a session does, which makes it one of the best ways of finding out why something's slow. The trouble
is there's an awful lot of it. The picture above is ten minutes of [SwingBench](https://www.dominicgiles.com/swingbench/) with 16 users,
and that came to 2.3 GB and 44 million lines. Nobody's going to read that from top to bottom, so I wrote something to do it for me.

It's a small tool that I use myself, along with a few other people. If it's useful to you as well, help yourself.

## What you can do with it

**See when things happened.** The timeline shows how busy the sessions were and whether they were on the CPU, reading from disk,
committing or waiting for something else. If something looks odd, drag across it and everything else changes to show just that period.

![A period picked on the timeline](docs/images/period.png)

**Find the statements that matter.** Every statement is in one table, added up across all of the sessions. The badges mark the top five
for elapsed time, CPU, physical reads and buffer gets, and the strip down the side is a picture of the whole table at once.

![The statements table](docs/images/statements.png)

**Find out why.** Click a statement for its SQL, the plan it really used, its waits, and a chart of every time it ran. From there you can
go right down to the bind values and the original lines of trace for a single execution.

![The plan a statement used, with the rows expected and the rows found](docs/images/plan.png)

It'll also point out statements that keep failing, and ones that scan a whole table to find a few rows.

## Getting started

You'll need Java 17 or later. You don't need an Oracle client or a database connection, just the trace files.

Download the zip from the [latest release](https://github.com/domgiles/TraceAnalyzer/releases/latest), unzip it and start it:

```sh
cd traceanalyzer
./traceanalyzer /path/to/traces
```

On Windows, run `traceanalyzer.bat`. You can leave out the path and use **Open traces…**, or drop some files on the window.

If you haven't got a trace yet, this is the quickest way to make one. It works with Oracle Database 12c onwards.

```sql
alter session set tracefile_identifier = 'my_trace';
exec dbms_monitor.session_trace_enable(waits => true, binds => true);

-- run whatever's slow

exec dbms_monitor.session_trace_disable;
select value from v$diag_info where name = 'Default Trace File';
```

## Documentation

- [How it works](docs/how-it-works.md): what's in a trace file and what Trace Analyzer does with it
- [Collecting a trace](docs/collecting-a-trace.md): tracing your own session, somebody else's, or a whole application
- [Reading a trace](docs/reading-a-trace.md): what everything in the window means, with a worked example

## Building it

You'll need Ant as well as Java. Run `ant dist`, and `dist/traceanalyzer` will have everything in it, ready to copy wherever you like.

| Command | What it does |
|---|---|
| `ant` | Clean, compile and build `jar/traceanalyzer.jar` |
| `ant dist` | The same, then put it with its start scripts in `dist/traceanalyzer` |
| `ant test` | Run the tests. The window's own are skipped where there's no display |
| `ant run -Dtraces='/path/to/traces'` | Open the window without packaging it |
| `ant report -Dtraces='/path/to/traces'` | Print the figures instead of opening a window |
| `ant pictures -Dtraces=/path/to/traces` | Draw the window to `test/output/pictures` |

If you're going to work on the code, [the kernel notes](docs/kernel.md) explain how the files are read and how I checked the numbers.

## Be careful with your traces

A trace can hold SQL text, bind values, and host and user names, so think about who you share one with. `.gitignore` keeps `*.trc` out of
this repository, apart from some small ones made for the tests. Everything in the pictures comes from SwingBench, so none of it's real.
