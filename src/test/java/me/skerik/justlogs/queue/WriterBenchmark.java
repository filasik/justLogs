package me.skerik.justlogs.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.BlockRecord;
import me.skerik.justlogs.query.LogQuery;
import me.skerik.justlogs.query.Origin;
import me.skerik.justlogs.query.Radius;
import me.skerik.justlogs.storage.BlockStore;
import me.skerik.justlogs.storage.Database;
import me.skerik.justlogs.storage.DbConfig;
import me.skerik.justlogs.storage.IdCache;
import me.skerik.justlogs.storage.Migrations;
import me.skerik.justlogs.storage.QueryCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** Opt-in baseline with a temporary on-disk database. Run via scripts/bench.sh. */
@EnabledIfEnvironmentVariable(named = "JL_BENCH_ROWS", matches = "[1-9][0-9]{0,6}")
class WriterBenchmark {

    private static final int WARMUP_ROWS = 5_000;
    private static final int POSITIONS = 8_192;
    private static final int BATCH_SIZE = 2_000;

    @TempDir Path dir;

    @Test
    void measureSqliteWriteAndPointLookup() throws Exception {
        int rows = Integer.parseInt(System.getenv("JL_BENCH_ROWS"));
        IdCache ids = new IdCache(DbConfig.Dialect.SQLITE, "");
        try (Database db = new Database(DbConfig.sqlite(dir.resolve("bench.db"), 3))) {
            Migrations.migrate(db);
            LogQueue queue = new LogQueue(500_000);
            BatchWriter writer = new BatchWriter(queue, db, ids, new BlockStore(), 250, BATCH_SIZE,
                    Logger.getLogger(WriterBenchmark.class.getName()));
            writer.start();
            try {
                writeRows(queue, writer, WARMUP_ROWS);
                long elapsed = writeRows(queue, writer, rows);
                System.out.printf(Locale.ROOT, "BENCH SQLite: %,d rows, batch %,d, %,.0f committed rows/s%n",
                        rows, BATCH_SIZE, rows * 1e9 / elapsed);
            } finally {
                assertEquals(0, writer.stop(true, 10_000));
            }
            long stored = db.call(c -> {
                try (var st = c.createStatement(); var result = st.executeQuery("SELECT COUNT(*) FROM jl_block")) {
                    result.next();
                    return result.getLong(1);
                }
            });
            assertEquals((long) rows + WARMUP_ROWS, stored);
            try (Connection c = db.openDedicated()) {
                measureLookup(c, new QueryCompiler(ids), Math.min(POSITIONS, Math.max(rows, WARMUP_ROWS)));
            }
        }
    }

    private static long writeRows(LogQueue queue, BatchWriter writer, int rows) throws Exception {
        long start = System.nanoTime();
        for (int i = 0; i < rows; i++) {
            // Bound memory for large runs and keep the benchmark's duration inclusive of queue and flush work.
            if (i > 0 && i % 50_000 == 0) writer.flushAll().get(60, TimeUnit.SECONDS);
            int position = i % POSITIONS;
            if (!queue.offer(new BlockRecord(100_000 + i, Actor.CONSOLE, Action.PLACE, "world",
                    position % 128, 64, position / 128, "air", "", "stone", ""))) {
                throw new AssertionError("benchmark queue rejected a record");
            }
        }
        writer.flushAll().get(60, TimeUnit.SECONDS);
        return System.nanoTime() - start;
    }

    private static void measureLookup(Connection c, QueryCompiler compiler, int positions) throws Exception {
        long[] samples = new long[256];
        for (int i = -64; i < samples.length; i++) {
            int position = Math.floorMod(i * 193, positions);
            LogQuery query = new LogQuery(List.of(), false, 0, 0, null, Radius.cube(0), Set.of(), List.of(), List.of(),
                    false, "world", new int[]{position % 128, 64, position / 128}, Set.of());
            long start = System.nanoTime();
            var result = compiler.lookup(c, query, Origin.NONE, null, 8);
            long elapsed = System.nanoTime() - start;
            assertFalse(result.rows().isEmpty());
            if (i >= 0) samples[i] = elapsed;
        }
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT, "BENCH SQLite point lookup: %d samples, p50 %.3f ms, p95 %.3f ms%n",
                samples.length, samples[127] / 1e6, samples[243] / 1e6);
    }
}
