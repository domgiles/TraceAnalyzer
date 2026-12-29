# The kernel

How Trace Analyzer reads trace files, and how I checked that its numbers are right. You only need this if you're planning to work on
the code. The figures are from December 2026, using eight traces from 10.2 and 11.1, and 26 files from a 40-second SwingBench run (Order
Entry and Sales History) against 26ai.

## How it's put together

`com.dom.traceanalyzer.kernel` has no dependencies and knows nothing about Swing.

```java
TraceSet traces = TraceSet.load(List.of(Path.of("/traces")), progress, cancelled);
```

- `SessionParser` reads bytes in one pass, without making a String per line. Every open cursor is followed, so interleaved records reach the right SQL.
- `TraceSet` reads several files or a folder, sessions side by side. It joins the segments a long trace is split into, and adds up the same SQL across sessions.
- `Statement` has figures by phase that leave out SQL run inside, like tkprof's, so they add up. `inclusive` keeps the caller's view.
- `Executions` holds every execution in columns, about 120 bytes each. It keeps each one's own share as well as what the caller saw, so any
  period can be added up without counting nested SQL twice.
- `Analysis` is what the window shows: all sessions or one, over all of the time or a period. It also finds statements that keep failing, and
  full scans that return next to nothing.
- `Timeline` holds CPU and each wait class over time. It's what the window's timeline draws.
- `RawTrace` goes back to the file for one execution's binds and raw lines, so they don't take up memory.
- `Plan` holds the row source figures; `WaitClass` groups events; `SqlId` works out SQL IDs for 10g traces, which don't have them.

It doesn't need much memory. 566 MB of trace, 9 million lines, reads in 1.2 seconds with a 256 MB heap. The biggest I've tried is 2.3 GB
from 18 sessions, 44 million lines, which took 0.7 seconds with 2 GB.

## How it was checked

Every trace was put through 26ai's `tkprof` with `sys=yes`. Counts, reads and rows had to match exactly, and times to within its rounding.

- For the 10g traces, whose `tkprof` output has no SQL IDs, only the totals were compared. They all match.
- For the others, 4,844 statement phases match and 19 don't, usually one per session.
- Six of the 19 were followed by hand. Each time, the parent's figure less the calls inside it gives what the kernel shows, and
  tkprof's is different. The other 13 weren't followed.

- A period covering a whole trace adds up to the same as the trace itself, apart from closing cursors, which isn't part of any execution.

## Limits

- 12c onwards is what it's for. The 10.2 and 11.1 traces above read correctly too.
- Plans, and the waits in the table's Time spent bars, are for the whole trace even when a period is picked.
- A shared server trace, or `trcsess` output with several sessions in one file, is treated as one session.
- A bind value or SQL text with a line that looks exactly like a trace record could mislead it. SQL text is only at risk from a line saying `END OF STMT`.
- Wait classes come from a list of common events, as traces don't name the class. Others show as Other.
