# How it works

## What's in a trace file

When you switch on SQL trace, Oracle writes a line to a text file for nearly everything a session does. Here's one query, tidied up a
little:

```
PARSING IN CURSOR #281472795276528 len=50 dep=0 uid=139 ... sqlid='9w2ud5g1hz35y'
select count(*) from orders where customer_id = :c
END OF STMT
PARSE #281472795276528:c=250,e=250,p=0,cr=0,cu=0,mis=1,r=0,dep=0, ...
EXEC #281472795276528:c=577,e=835,p=0,cr=1,cu=0,mis=1,r=0,dep=0, ...
WAIT #281472795276528: nam='db file sequential read' ela=34 file#=87 block#=145459 blocks=1 ...
FETCH #281472795276528:c=0,e=189,p=1,cr=3,cu=0,mis=0,r=1,dep=0, ...
```

It looks like hard work, but there isn't much to it. The long number is the cursor, which ties the lines for one statement together.
After that:

| In the trace | Means |
|---|---|
| `c`, `e` | CPU and elapsed time, in microseconds |
| `p` | Blocks read from disk |
| `cr`, `cu` | Blocks read from memory: consistent and current gets |
| `mis` | 1 if it was a hard parse |
| `r` | Rows |
| `dep` | 0 if your application ran it, 1 or more if it ran inside something else |
| `ela` | How long a wait took, in microseconds |

So everything you need to explain where the time went is in there. The problem is that there's an awful lot of it. A ten minute
SwingBench run with 16 users gave me 2.3 GB of trace and 44 million lines, and nobody's going to read that from top to bottom.

## What Trace Analyzer does with it

It reads the files from start to finish and keeps track of every open cursor, so each line gets added to the right statement even when
several are on the go at once. Then it adds things up:

- **By statement.** All the executions of the same SQL are put together, across every session you've opened.
- **By session.** Each trace file is normally one session. If Oracle split a long trace into several files, they're joined back up.
- **By time.** CPU and waits are placed on a clock, so you can see what was going on and when.

It also remembers when every single execution ran and where it is in the file. That's what lets you pick out a few seconds, or go from
a dot on a chart to the original lines of trace.

Your files are only ever read, never changed, and nothing in them leaves your machine. It only connects to a database if you ask it to
[collect a trace](collecting-a-trace.md#letting-trace-analyzer-do-it), and then only to that one.

## A few things that catch people out

**SQL that runs SQL.** If a PL/SQL block takes ten seconds and nine of those are spent in a query it calls, the block gets one second
and the query gets nine. That way you can add up the whole table without counting anything twice. `tkprof` does the same. If you want to
know how long the block took from start to finish, open it and look at the note at the bottom of its SQL page.

**Idle time.** `SQL*Net message from client` means the database was waiting for your application to ask for something. It's left out of
the timeline and the totals. If it's huge and everything else is small, the database probably isn't your problem.

**Time that isn't accounted for.** Take the elapsed time, subtract the CPU and the waits, and there's often something left. It's shown
in grey. Usually it's time spent queuing for a processor, or you'll see a lot of it if you didn't trace waits.

**Commits.** Oracle doesn't charge the wait for a commit to any statement. You'll see it on the timeline and in the Waiting figure,
but not against a row in the table. It also means CPU and Waiting can add up to more than Elapsed.
