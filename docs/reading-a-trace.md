# Reading a trace

## Opening it

Start Trace Analyzer and click **Open traces…**, or drag some files onto the window. You can open one file, several, or a whole folder.
With a folder, it reads the `.trc` files directly inside it but doesn't look in the folders below. You can also name them when you start
it:

```sh
dist/traceanalyzer/traceanalyzer /path/to/traces
```

If you've got a set of files from the same run, open them all together. You'll see how the sessions affected each other, and the same SQL
is added up across all of them.

![Trace Analyzer with 18 files from a ten minute SwingBench run](images/main.png)

I'd work from the top of the window down: how much time was there, when did it happen, and which SQL was behind it?

## The figures along the top

| Figure | What it tells you |
|---|---|
| Period traced | From the first thing in the trace to the last |
| Elapsed in calls | Time the database spent on your SQL, added up over all of the sessions |
| CPU | How much of that was spent on a processor |
| Waiting | Time spent waiting for something, such as a disk or a commit. Idle time isn't included |
| Executions | How many times statements ran |
| Failed | How many ended in an error, and how many commits there were |

Start by comparing **Elapsed in calls** with **Period traced**. If a session was traced for ten minutes and only spent five seconds in
the database, tuning the SQL isn't going to help much. Look at the application or the network instead. Remember that elapsed is a total,
so 16 busy sessions can clock up a lot more than ten minutes between them.

If **Failed** is in red, find out why before you do anything else. Errors are often the real problem, and they can make a system look
slow when it's really just broken.

## What was going on

![The timeline, with the pointer on a spike](images/timeline.png)

The chart at the top shows the average number of active sessions. A 2 means that, on average, two sessions were busy at that moment. The
colours show what they were doing: green for CPU, blue for reading from disk, orange for commits, and so on. Move the pointer over it to
see the numbers.

Underneath, the busiest sessions each get a line of their own, up to 12 of them. If the same colour spikes on every line at the same
moment, they're all waiting for the same thing. If it's only on one line, it's that session's own problem. The height of these is
stretched so that quiet sessions still show up, so use them to see when things happened rather than to measure them.

**To look at one part of it, drag across the chart.** The figures and the table then only cover statements that started in that period.
Press Esc or click **show everything** to go back.

![A period picked out on the timeline](images/period.png)

One thing to know: the **Time spent** bars, and the plan, waits and phases for a statement, always cover the whole trace, even when
you've picked a period.

## Sessions

The list on the left has the busiest session first. Each one shows its file, its time in the database, how many statements it ran, and
any that failed. Click one and everything else changes to just that session. Click **All sessions** to go back. If you've picked a period,
it stays put while you move between sessions, which is handy for comparing them.

## Things worth a look

Sometimes you'll see up to three boxes between the chart and the table. They only appear when Trace Analyzer has spotted something:

- **Every execution fails**, or **Most executions fail**. A statement failed at least five times, and at least half the time.
- **Scans a whole table for a few rows.** It's reading 200 blocks or more each time to come back with five rows or fewer, and there's a
  full table scan in its plan. That often means there's an index missing.

Click one to go straight to the statement. They're hints rather than answers, and an empty space doesn't mean there's nothing wrong.

## The statements

![The statements table](images/statements.png)

There's one row for each different statement, with the most expensive first. Click a heading to sort by it, and click again to reverse
it. Rest the pointer on a heading for a reminder of what it means. In a narrow window some columns are hidden to leave room for the SQL.

| Column | What it is |
|---|---|
| Top five | Where it comes in the top five for each measure, if it does |
| Execs | How many times it ran |
| Elapsed | Total time, without any SQL that ran inside it |
| Each | The average for one execution |
| CPU | CPU time |
| Reads | Blocks read from disk |
| Gets | Blocks read from memory |
| Rows | Rows returned or changed |
| Time spent | A bar showing CPU, then waits by type. Grey is time that's not accounted for |

The badges are there so you can spot the important ones as you scroll: a **star** for elapsed time, a **circle** for CPU, a **triangle**
for disk reads and a **pentagon** for buffer gets. The number is its place.

Look at **Execs** and **Each** together, because they lead you to different fixes:

- **Runs a few times and takes ages each time?** Look at the SQL and its plan.
- **Quick, but runs hundreds of thousands of times?** Making it faster might not get you far. Ask why the application needs to run it so
  often.

### The strip down the side

This is every statement in the table squeezed into one picture, in the same order. The wider the bar, the more it used, and the colours
match the badges. It's a quick way to see whether you've got one or two bad statements or a lot of middling ones. Click on it to jump to
that part of the table. Sort by something else and the shape changes, so a wide bar a long way down is worth a look: it's cheap by the
measure you've sorted on, but expensive by another.

Small values are stretched so you can see them, so don't read the widths as exact.

### Finding something

Type some SQL or a SQL ID in the search box, or choose one type of statement. SQL that Oracle runs for itself is hidden until you tick
**Oracle's own SQL**. It's still counted in the figures along the top, so the table can add up to a bit less.

## Looking at one statement

Click a row and everything about that statement opens on the right. You can use the up and down arrow keys to move through the table with
it open.

### SQL

![The SQL page](images/sql.png)

The full text, with a button to copy it, and the figures for parse, execute and fetch. This will be familiar if you've used `tkprof`.
Check the note at the bottom:

- **Lots of hard parses** often means values are being put straight into the SQL instead of using binds.
- **As many parses as executions** means the application isn't reusing its cursors.
- **Lots of gets for very few rows** means it's doing a lot of work to find not very much.

### Plan

![The Plan page](images/plan.png)

This is the plan that really ran, not an estimate. **Expected** is how many rows the optimizer thought it would get, and **Actual** is
how many one execution really found. If they're miles apart, start there, because the rest of the plan was built on that guess.

Each step includes the ones indented under it, so follow the long bars down until they suddenly get shorter. That's where the time's
going. The heading tells you how many executions these numbers came from, which is often just the first one in each session. If the
statement used more than one plan, you'll see all of them.

### Waits

![The Waits page](images/waits.png)

Where the time went, biggest first. **Longest** is worth checking against the total: lots of short waits and one very long one are quite
different problems. If it says there was a lot of idle time as well, that was the database waiting for your application.

### Executions

![The Executions page](images/executions.png)

There's a dot for every execution. Further right is later, and higher up is slower. Failed ones are red. It's a log scale, so each line
is ten times slower than the one below it.

An average can hide a lot, and this is where you'll see it:

- **A flat band** means it takes about the same time whenever it runs.
- **Two separate bands** usually means two kinds of work, such as small customers and big ones, or data that's in memory and data that isn't.
- **A slope going up** means it's getting slower as it goes.
- **A few dots well above the rest** are the ones your users complain about. Click one to find out what was different.

### Raw trace

![The Raw trace page](images/raw.png)

The bind values that execution used, and the original lines from the trace file. If you didn't click on a dot first, you'll get the
slowest one. It goes back to the file for this, so don't move or delete your traces while you've got them open.

## A worked example

The pictures on this page are all from a ten minute SwingBench Order Entry run with 16 users. This is how I'd go through it.

1. **The figures.** 436 seconds in the database over ten minutes, and nothing failed. So less than one session was busy on average, and
   this system isn't under much pressure.
2. **The timeline.** There's a steady layer of green, and regular orange spikes that hit every session at once. Orange is commits, so
   something slows down writing the redo log for all of them every so often. No amount of SQL tuning will fix that. I'd go and look at the
   storage.
3. **The start.** There's more blue in the first few seconds, which then fades away. That's what you'd expect to see as data gets read
   into memory.
4. **The table.** The top statement took 120 seconds, but it ran 726,805 times at 165 µs each. There's nothing wrong with the SQL. If I
   wanted that time back, I'd look at how often the application asks for product details, and whether it could remember them.
5. **Its executions.** Half of them took 111 µs or less, and the slowest took 14 ms. Click on that one and the raw trace shows a single
   disk read taking nearly all of it. That's one slow read, not a bad query.

That took five steps, and it points at the storage and the application rather than at any one piece of SQL.

## Odds and ends

- **Times in** changes the units everywhere. "Whatever fits" picks something sensible for each number. Choose a fixed unit if you want to
  compare columns.
- **Black** and **White** change the look. Until you choose, it follows your system.
- **"Things to know"**, at the bottom right, appears if a trace was cut short, starts part way through, or had no SQL in it. Click it for
  the details.
- **Running out of memory?** Give it more when you start it: `JAVA_OPTS=-Xmx8g dist/traceanalyzer/traceanalyzer /path/to/traces`

| Key | What it does |
|---|---|
| Cmd+O, or Ctrl+O | Open traces |
| Cmd+F, or Ctrl+F | Find SQL |
| Up and down | Move through the statements |
| Enter | Open the one that's selected |
| Esc | Close the statement, then clear the period |
