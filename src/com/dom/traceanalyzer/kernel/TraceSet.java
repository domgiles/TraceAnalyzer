package com.dom.traceanalyzer.kernel;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Everything read from a choice of trace files, with the same SQL in different sessions added together. */
public final class TraceSet {
    private static final Pattern CONTINUED = Pattern.compile("\\*\\*\\* TRACE CONTINUED FROM FILE (.+?) \\*\\*\\*");

    public final List<Session> sessions;
    /** One per distinct statement, most of its own elapsed time first. */
    public final List<Statement> statements;
    /** Files given that hold no SQL trace, such as deadlock dumps. */
    public final List<Path> ignored;
    /** For each session, its statements' counterparts in {@link #statements}. */
    private final Map<Session, Statement[]> combined = new IdentityHashMap<>();

    private TraceSet(List<Session> sessions, List<Path> ignored) {
        this.sessions = sessions;
        this.ignored = ignored;
        Map<String, Statement> merged = new LinkedHashMap<>();
        for (Session session : sessions) {
            Statement[] counterparts = new Statement[session.statements.size()];
            combined.put(session, counterparts);
            for (int i = 0; i < counterparts.length; i++) {
                Statement statement = session.statements.get(i);
                // Statements the trace never named are only the same thing within one session.
                String key = statement.id.startsWith("cursor:") ? session.name() + statement.id : statement.id;
                counterparts[i] = merged.computeIfAbsent(key, k -> statement.emptyCopy());
                counterparts[i].add(statement);
            }
        }
        statements = new ArrayList<>(merged.values());
        statements.sort(Comparator.comparingLong((Statement s) -> s.self().elapsed).reversed());
    }

    /** The statement in {@link #statements} that a session's own one was added into. */
    public Statement combined(Session session, int statement) {
        return combined.get(session)[statement];
    }

    public static TraceSet load(Collection<Path> filesOrDirectories) throws IOException {
        return load(filesOrDirectories, done -> { }, () -> false);
    }

    /**
     * Reads .trc files, and those directly inside any directory. Sessions are read side by side.
     * Progress goes from 0 to 1 and is reported from several threads. Cancelling throws CancellationException.
     */
    public static TraceSet load(Collection<Path> filesOrDirectories, DoubleConsumer progress, BooleanSupplier cancelled) throws IOException {
        List<List<Path>> chains = chains(expand(filesOrDirectories));
        long size = 0;
        for (List<Path> chain : chains) for (Path file : chain) size += Files.size(file);
        long total = Math.max(1, size);
        AtomicLong done = new AtomicLong();
        List<Session> sessions = new ArrayList<>();
        List<Path> ignored = new ArrayList<>();
        int threads = Math.max(1, Math.min(chains.size(), Runtime.getRuntime().availableProcessors() - 1));
        ExecutorService pool = Executors.newFixedThreadPool(threads, task -> {
            Thread thread = new Thread(task, "Trace reader");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Future<Session>> results = new ArrayList<>();
            for (List<Path> chain : chains)
                results.add(pool.submit(() -> SessionParser.parse(chain, read -> progress.accept(done.addAndGet(read) / (double) total), cancelled)));
            for (int i = 0; i < results.size(); i++) {
                Session session = results.get(i).get();
                if (session == null) throw new CancellationException();
                if (session.statements.isEmpty()) ignored.addAll(chains.get(i));
                else sessions.add(session);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException problem) throw problem;
            throw new IllegalStateException(e.getCause());
        } finally {
            pool.shutdownNow();
        }
        return new TraceSet(sessions, ignored);
    }

    private static Set<Path> expand(Collection<Path> filesOrDirectories) throws IOException {
        Set<Path> files = new LinkedHashSet<>();
        for (Path path : filesOrDirectories) {
            if (Files.isDirectory(path)) {
                try (Stream<Path> inside = Files.list(path)) {
                    inside.filter(file -> file.getFileName().toString().endsWith(".trc") && Files.isRegularFile(file)).sorted()
                            .forEach(file -> files.add(file.toAbsolutePath().normalize()));
                } catch (UncheckedIOException e) {
                    throw e.getCause();
                }
            } else files.add(path.toAbsolutePath().normalize());
        }
        return files;
    }

    /**
     * Puts the segments of each split trace together in order. From 12c a long trace is split, and each segment names the one before it.
     * Names are compared without directories, as traces have usually been copied off the server.
     */
    static List<List<Path>> chains(Collection<Path> files) throws IOException {
        Map<String, Path> byName = new HashMap<>();
        for (Path file : files) byName.put(file.getParent() + "/" + file.getFileName(), file);
        Map<Path, Path> previous = new HashMap<>();
        Set<Path> continued = new LinkedHashSet<>();
        for (Path file : files) {
            String name = continues(file);
            Path before = name == null ? null : byName.get(file.getParent() + "/" + name);
            if (before != null && !before.equals(file) && continued.add(before)) previous.put(file, before);
        }
        List<List<Path>> chains = new ArrayList<>();
        for (Path file : files) {
            if (continued.contains(file)) continue;
            List<Path> chain = new ArrayList<>();
            for (Path segment = file; segment != null; segment = previous.get(segment)) chain.add(0, segment);
            chains.add(chain);
        }
        return chains;
    }

    private static String continues(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            Matcher matcher = CONTINUED.matcher(new String(in.readNBytes(8192), StandardCharsets.ISO_8859_1));
            if (!matcher.find()) return null;
            String path = matcher.group(1);
            return path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
        }
    }

    public Metrics total() {
        Metrics total = new Metrics();
        for (Statement statement : statements) total.add(statement.self());
        return total;
    }

    public Waits waits() {
        Waits all = new Waits();
        for (Session session : sessions) all.add(session.waits());
        return all;
    }
}
