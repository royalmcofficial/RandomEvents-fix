package com.adri1711.randomevents.stats;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Local, asynchronous statistics store used when RandomEvents MySQL is disabled. */
public final class RoyalLocalStats implements AutoCloseable {
    private static final String HEADER = "ROYAL-LOCAL-STATS\t1";
    private static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final int MAX_ROWS = 100_000;
    private static final int TOP_LIMIT = 15;
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_]{1,32}");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,25}");

    private record Row(UUID uuid, String name, long wins, long tries) {}
    private record Totals(long wins, long tries) {}
    private record CodedRow(String code, Row row) {}
    private record Snapshot(long generation, List<CodedRow> rows) {}

    private final Path file;
    private final Logger logger;
    private final ConcurrentHashMap<String, ConcurrentHashMap<UUID, Row>> rows = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Totals> totals = new ConcurrentHashMap<>();
    private final AtomicLong generation = new AtomicLong();
    private final AtomicInteger recordCount = new AtomicInteger();
    private final ScheduledThreadPoolExecutor writer;
    private volatile Map<String, List<Map<String, String>>> leaderboards = Map.of();
    private volatile long revision;
    private volatile long persistedGeneration;
    private volatile boolean closed;
    private volatile long lastErrorLog;
    private volatile long lastLimitLog;

    public RoyalLocalStats(Path file, Logger logger) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        this.logger = logger;
        load();
        rebuildSnapshot();
        persistedGeneration = generation.get();
        writer = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "RandomEvents-RoyalStats");
            thread.setDaemon(true);
            return thread;
        });
        writer.setRemoveOnCancelPolicy(true);
        writer.scheduleWithFixedDelay(this::refreshAndPersist, 1, 1, TimeUnit.SECONDS);
    }

    public void recordTry(UUID uuid, String name, String code) {
        record(uuid, name, code, false);
    }

    public void recordWin(UUID uuid, String name, String code) {
        record(uuid, name, code, true);
    }

    private void record(UUID uuid, String name, String code, boolean win) {
        if (closed || uuid == null || !validName(name) || !validCode(code)) return;
        String normalizedCode = code.toUpperCase(java.util.Locale.ROOT);
        ConcurrentHashMap<UUID, Row> game = rows.computeIfAbsent(normalizedCode, ignored -> new ConcurrentHashMap<>());
        final long[] deltas = new long[2];
        final boolean[] accepted = new boolean[1];
        game.compute(uuid, (id, prior) -> {
            if (prior == null && !reserveRow()) return null;
            long wins = prior == null ? 0 : prior.wins();
            long tries = prior == null ? 0 : prior.tries();
            if (win) {
                wins = increment(wins);
                if (tries == 0) tries = 1;
            } else {
                tries = increment(tries);
            }
            deltas[0] = wins - (prior == null ? 0 : prior.wins());
            deltas[1] = tries - (prior == null ? 0 : prior.tries());
            Row next = new Row(id, name, wins, tries);
            accepted[0] = true;
            return next;
        });
        if (!accepted[0]) return;
        // The per-game map update above is atomic; aggregate counters are maintained separately and monotonically.
        // Read the prior totals before applying the same event delta.
        totals.compute(uuid, (id, old) -> {
            long oldWins = old == null ? 0 : old.wins();
            long oldTries = old == null ? 0 : old.tries();
            return new Totals(incrementBy(oldWins, deltas[0]), incrementBy(oldTries, deltas[1]));
        });
        generation.incrementAndGet();
    }

    public long stat(UUID uuid, String codeOrNull, boolean wins) {
        if (uuid == null) return 0;
        if (codeOrNull == null || codeOrNull.isBlank()) {
            Totals total = totals.get(uuid);
            return total == null ? 0 : wins ? total.wins() : total.tries();
        }
        Map<UUID, Row> game = rows.get(codeOrNull.toUpperCase(java.util.Locale.ROOT));
        Row row = game == null ? null : game.get(uuid);
        return row == null ? 0 : wins ? row.wins() : row.tries();
    }

    public List<Map<String, String>> leaderboard(String code) {
        if (!validCode(code)) return List.of();
        return leaderboards.getOrDefault(code.toUpperCase(java.util.Locale.ROOT), List.of());
    }

    public long revision() { return revision; }
    public boolean isReady() { return !closed; }

    private void refreshAndPersist() {
        if (closed) return;
        try {
            long target = generation.get();
            if (target != persistedGeneration) {
                Snapshot snapshot = snapshot(target);
                publish(snapshot);
                persist(snapshot);
                persistedGeneration = target;
            }
        } catch (Exception error) {
            logFailure(error);
        }
    }

    private Snapshot snapshot(long target) {
        ArrayList<CodedRow> copy = new ArrayList<>();
        for (Map.Entry<String, ConcurrentHashMap<UUID, Row>> game : rows.entrySet())
            for (Row row : game.getValue().values()) copy.add(new CodedRow(game.getKey(), row));
        return new Snapshot(target, List.copyOf(copy));
    }

    private void rebuildSnapshot() { publish(snapshot(generation.get())); }

    private void publish(Snapshot snapshot) {
        Comparator<Row> rank = Comparator.comparingLong(Row::wins).reversed()
                .thenComparing(Comparator.comparingLong(Row::tries).reversed())
                .thenComparing(Row::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(row -> row.uuid().toString());
        Map<String, List<Map<String, String>>> next = new HashMap<>();
        Map<String, List<Row>> grouped = new HashMap<>();
        for (CodedRow coded : snapshot.rows()) if (coded.row().tries() > 0) grouped.computeIfAbsent(coded.code(), ignored -> new ArrayList<>()).add(coded.row());
        for (Map.Entry<String, List<Row>> entry : grouped.entrySet()) {
            entry.getValue().sort(rank);
            List<Map<String, String>> top = entry.getValue().stream().limit(TOP_LIMIT)
                    .map(row -> Map.of("uuid", row.uuid().toString(), "name", row.name(), "wins", Long.toString(row.wins()), "tries", Long.toString(row.tries())))
                    .toList();
            next.put(entry.getKey(), List.copyOf(top));
        }
        leaderboards = Map.copyOf(next);
        revision++;
    }

    private void load() throws IOException {
        if (!Files.exists(file)) return;
        long size = Files.size(file);
        if (size < HEADER.length() || size > MAX_FILE_BYTES) throw new IOException("Royal local stats file size outside allowed bounds: " + size);
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        if (lines.isEmpty() || !HEADER.equals(lines.get(0))) throw new IOException("Royal local stats file has an unsupported or missing version header.");
        if (lines.size() - 1 > MAX_ROWS) throw new IOException("Royal local stats file contains too many rows.");
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isEmpty()) continue;
            String[] fields = line.split("\\t", -1);
            if (fields.length != 5 || !validCode(fields[0]) || !validName(fields[2])) throw new IOException("Malformed royal stats row " + (i + 1) + ".");
            UUID uuid;
            long wins, tries;
            try { uuid = UUID.fromString(fields[1]); wins = Long.parseLong(fields[3]); tries = Long.parseLong(fields[4]); }
            catch (IllegalArgumentException invalid) { throw new IOException("Malformed UUID or counter in royal stats row " + (i + 1) + ".", invalid); }
            if (wins < 0 || tries < 0) throw new IOException("Negative counter in royal stats row " + (i + 1) + ".");
            String code = fields[0].toUpperCase(java.util.Locale.ROOT);
            ConcurrentHashMap<UUID, Row> game = rows.computeIfAbsent(code, ignored -> new ConcurrentHashMap<>());
            Row row = new Row(uuid, fields[2], wins, tries);
            if (game.putIfAbsent(uuid, row) != null) throw new IOException("Duplicate game/player row in royal stats file at row " + (i + 1) + ".");
            recordCount.incrementAndGet();
            totals.compute(uuid, (ignored, prior) -> new Totals(incrementBy(prior == null ? 0 : prior.wins(), wins), incrementBy(prior == null ? 0 : prior.tries(), tries)));
        }
    }

    private void persist(Snapshot snapshot) throws IOException {
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        StringBuilder text = new StringBuilder(HEADER).append('\n');
        snapshot.rows().stream().sorted(Comparator.comparing(CodedRow::code).thenComparing(row -> row.row().uuid().toString()))
                .forEach(coded -> {
                    Row row = coded.row();
                    text.append(coded.code()).append('\t').append(row.uuid()).append('\t').append(row.name()).append('\t').append(row.wins()).append('\t').append(row.tries()).append('\n');
                });
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("Royal local stats snapshot exceeds the 16 MiB limit.");
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temp, bytes);
        try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (AtomicMoveNotSupportedException unsupported) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
    }

    private void logFailure(Exception error) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLog >= 30_000) {
            lastErrorLog = now;
            logger.log(Level.SEVERE, "RoyalEvents local stats persistence failed; it will retry on the next interval.", error);
        }
    }

    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        java.util.concurrent.Future<?> flush = writer.submit(() -> {
            try {
                Snapshot snapshot = snapshot(generation.get());
                publish(snapshot);
                persist(snapshot);
                persistedGeneration = snapshot.generation();
            } catch (IOException error) { throw new java.util.concurrent.CompletionException(error); }
        });
        writer.shutdown();
        try { flush.get(5, TimeUnit.SECONDS); }
        catch (Exception error) {
            writer.shutdownNow();
            throw new IOException("Timed out or failed to flush Royal local stats during disable.", error);
        }
        writer.shutdownNow();
    }

    private static boolean validCode(String value) { return value != null && CODE.matcher(value).matches(); }
    private static boolean validName(String value) { return value != null && NAME.matcher(value).matches(); }
    private boolean reserveRow() {
        while (true) {
            int current = recordCount.get();
            if (current >= MAX_ROWS) {
                long now = System.currentTimeMillis();
                if (now - lastLimitLog >= 30_000) {
                    lastLimitLog = now;
                    logger.warning("Royal local stats reached the 100000-row safety limit; new player/game rows are being skipped.");
                }
                return false;
            }
            if (recordCount.compareAndSet(current, current + 1)) return true;
        }
    }
    private static long increment(long value) { return value == Long.MAX_VALUE ? Long.MAX_VALUE : value + 1; }
    private static long incrementBy(long value, long delta) { return delta <= 0 || value > Long.MAX_VALUE - delta ? delta <= 0 ? value : Long.MAX_VALUE : value + delta; }
}
