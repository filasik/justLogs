package me.skerik.justlogs.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.BlockRecord;
import me.skerik.justlogs.model.ChatRecord;
import me.skerik.justlogs.model.ContainerRecord;
import me.skerik.justlogs.model.ItemRecord;
import me.skerik.justlogs.storage.BlockStore;
import me.skerik.justlogs.storage.Database;
import me.skerik.justlogs.storage.DbConfig;
import me.skerik.justlogs.storage.IdCache;
import me.skerik.justlogs.storage.Migrations;
import me.skerik.justlogs.storage.Purger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WriterTest {

    @TempDir Path dir;
    Database db;
    LogQueue queue;
    BatchWriter writer;

    @BeforeEach
    void setUp() throws Exception {
        db = new Database(DbConfig.sqlite(dir.resolve("t.db"), 3));
        Migrations.migrate(db);
        queue = new LogQueue(1000);
        writer = new BatchWriter(queue, db, new IdCache(DbConfig.Dialect.SQLITE, ""), new BlockStore(), 20, 100,
                Logger.getLogger("test"));
        writer.start();
    }

    @AfterEach
    void tearDown() {
        writer.stop(false, 2000);
        db.close();
    }

    private static BlockRecord record(String name, int i) {
        return new BlockRecord(1_000 + i, Actor.player(UUID.nameUUIDFromBytes(name.getBytes()), name), Action.BREAK,
                "world", i, 64, -i, "stone", "", "air", "");
    }

    private long rows(String table) throws Exception {
        return db.call(c -> {
            try (var st = c.createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    @Test
    void writesEverythingInOrderAndFlushWaitsForIt() throws Exception {
        for (int i = 0; i < 350; i++) queue.offer(record(i % 2 == 0 ? "Notch" : "jeb_", i));
        writer.flushAll().get(10, TimeUnit.SECONDS);
        assertEquals(350, rows("jl_block"));
        assertEquals(2, rows("jl_users"));
        assertEquals(1, rows("jl_worlds"));
        assertEquals(2, rows("jl_materials")); // stone and air, deduplicated
        assertEquals(350, writer.written());
        assertTrue(writer.throughput().perSecond(System.currentTimeMillis()) > 0);
    }

    @Test
    void flushOnAnEmptyQueueReturnsAtOnce() throws Exception {
        writer.flushAll().get(2, TimeUnit.SECONDS);
        assertEquals(0, rows("jl_block"));
    }

    @Test
    void aPlayerRenameIsRecordedAndKeepsTheSameUserRow() throws Exception {
        UUID id = UUID.randomUUID();
        queue.offer(new BlockRecord(5_000, Actor.player(id, "OldName"), Action.PLACE, "world", 0, 0, 0, "air", "", "stone", ""));
        queue.offer(new BlockRecord(6_000, Actor.player(id, "NewName"), Action.PLACE, "world", 1, 0, 0, "air", "", "stone", ""));
        writer.flushAll().get(10, TimeUnit.SECONDS);
        assertEquals(1, rows("jl_users"));
        assertEquals(2, rows("jl_user_names"));
        String name = db.call(c -> {
            try (var st = c.createStatement(); var rs = st.executeQuery("SELECT name FROM jl_users")) {
                rs.next();
                return rs.getString(1);
            }
        });
        assertEquals("NewName", name);
    }

    @Test
    void survivesAnUnavailableDatabaseAndWritesLaterWithoutLosingRecords() throws Exception {
        db.call(c -> {
            c.createStatement().execute("ALTER TABLE jl_block RENAME TO jl_block_away");
            return null;
        });
        for (int i = 0; i < 20; i++) queue.offer(record("Notch", i));
        for (int i = 0; i < 100 && writer.lastError() == null; i++) Thread.sleep(50);
        assertNotNull(writer.lastError(), "the failure should be visible in /jo status");
        db.call(c -> {
            c.createStatement().execute("ALTER TABLE jl_block_away RENAME TO jl_block");
            return null;
        });
        writer.flushAll().get(15, TimeUnit.SECONDS);
        assertEquals(20, rows("jl_block"));
        assertEquals(null, writer.lastError());
    }

    @Test
    void retriesAMixedBatchWithoutDuplicatingRowsFromAnEarlierStore() throws Exception {
        writer.stop(false, 2000);
        db.call(c -> {
            c.createStatement().execute("ALTER TABLE jl_chat RENAME TO jl_chat_away");
            return null;
        });
        BlockRecord block = record("Steve", 1);
        queue.offer(block);
        queue.offer(new ChatRecord(1002, block.actor(), "world", 1, 64, -1, "hello"));
        writer.start();
        for (int i = 0; i < 100 && writer.lastError() == null; i++) Thread.sleep(30);
        assertNotNull(writer.lastError());
        assertEquals(0, rows("jl_block"), "the preceding store must roll back with the chat store");
        db.call(c -> {
            c.createStatement().execute("ALTER TABLE jl_chat_away RENAME TO jl_chat");
            return null;
        });
        writer.flushAll().get(10, TimeUnit.SECONDS);
        assertEquals(1, rows("jl_block"));
        assertEquals(1, rows("jl_chat"));
        assertEquals(1, rows("jl_users"), "retry must resolve IDs from the rolled-back transaction again");
    }

    @Test
    void recreatesPurgedItemDataWhenTheSameItemIsSeenAgain() throws Exception {
        Actor actor = Actor.player(UUID.randomUUID(), "Steve");
        byte[] metadata = {1, 2, 3};
        queue.offer(new ContainerRecord(1000, actor, Action.DEPOSIT, "world", 1, 64, 0,
                "barrel", "diamond_sword", 1, metadata));
        queue.offer(new ItemRecord(1000, actor, Action.DROP, "world", 1, 64, 0, "diamond_sword", 1, metadata));
        writer.flushAll().get(10, TimeUnit.SECONDS);
        assertEquals(1, rows("jl_item_data"), "both categories deduplicate the same attachment");
        var result = db.call(c -> Purger.purge(c, new IdCache(DbConfig.Dialect.SQLITE, ""),
                DbConfig.Dialect.SQLITE, 1001, List.of(), null, false));
        assertEquals(2, result.deleted());
        assertEquals(0, rows("jl_item_data"));

        queue.offer(new ContainerRecord(1002, actor, Action.DEPOSIT, "world", 1, 64, 0,
                "barrel", "diamond_sword", 1, metadata));
        queue.offer(new ItemRecord(1002, actor, Action.DROP, "world", 1, 64, 0, "diamond_sword", 1, metadata));
        writer.flushAll().get(10, TimeUnit.SECONDS);
        assertEquals(1, rows("jl_item_data"));
        assertEquals(1, rows("jl_container a JOIN jl_item_data d ON d.id = a.item_data_id"));
        assertEquals(1, rows("jl_item a JOIN jl_item_data d ON d.id = a.item_data_id"));
    }

    @Test
    void shutdownWritesWhatIsStillQueued() throws Exception {
        for (int i = 0; i < 500; i++) queue.offer(record("Notch", i));
        assertEquals(0, writer.stop(true, 10_000));
        assertEquals(500, rows("jl_block"));
    }

    @Test
    void aFullQueueDropsLowPriorityRecordsFirstAndEverythingFarPastTheLimit() {
        LogQueue small = new LogQueue(10);
        BlockRecord normal = record("Notch", 1);
        BlockRecord flow = new BlockRecord(1, Actor.WATER, Action.FLOW, "world", 0, 0, 0, "air", "", "water", "level=1");
        for (int i = 0; i < 10; i++) assertTrue(small.offer(normal));
        assertFalse(small.offer(flow), "low priority is dropped at the limit");
        assertTrue(small.offer(normal), "normal records still fit up to twice the limit");
        for (int i = 0; i < 9; i++) small.offer(normal);
        assertFalse(small.offer(normal), "everything is dropped at twice the limit");
        assertEquals(2, small.dropped());
        assertEquals(20, small.size());
    }

    @Test
    void steadyTrafficCoalescesIntoBatchesInsteadOfFlushingEveryRecord() throws Exception {
        writer.stop(false, 2000);
        BatchWriter paced = new BatchWriter(queue, db, new IdCache(DbConfig.Dialect.SQLITE, ""), new BlockStore(),
                120, 100, Logger.getLogger("test"));
        paced.start();
        try {
            for (int i = 0; i < 20; i++) {
                queue.offer(record("Notch", i));
                Thread.sleep(15);
            }
            paced.flushAll().get(5, TimeUnit.SECONDS);
            assertEquals(20, rows("jl_block"));
            assertEquals(20, paced.written());
            assertTrue(paced.flushes() <= 8,
                    "expected steady trickle to coalesce into a few batches, got " + paced.flushes());
        } finally {
            paced.stop(false, 2000);
        }
    }

    @Test
    void flushAllWakesPacedWriterImmediatelyAndDoesNotHoldSqliteWriteLock() throws Exception {
        writer.stop(false, 2000);
        BatchWriter slow = new BatchWriter(queue, db, new IdCache(DbConfig.Dialect.SQLITE, ""), new BlockStore(),
                5_000, 100, Logger.getLogger("test"));
        slow.start();
        try {
            queue.offer(record("Notch", 1));
            slow.flushAll().get(2, TimeUnit.SECONDS);
            assertEquals(1, rows("jl_block"));

            // While the writer is parked for its 5s flush interval, another connection must still be able to write.
            var purged = db.call(c -> Purger.purge(c, new IdCache(DbConfig.Dialect.SQLITE, ""),
                    DbConfig.Dialect.SQLITE, 500, List.of(), null, false));
            assertEquals(0, purged.deleted());

            long started = System.nanoTime();
            for (int i = 2; i <= 6; i++) queue.offer(record("Notch", i));
            slow.flushAll().get(2, TimeUnit.SECONDS);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertEquals(6, rows("jl_block"));
            assertTrue(elapsedMs < 1_500, "flushAll should wake a paced writer immediately, took " + elapsedMs + " ms");
        } finally {
            slow.stop(false, 2000);
        }
    }

    @Test
    void ramBatchesSkipSpoolReceiptsAndExplicitCommitModeAvoidsAutoCommitToggles() throws Exception {
        writer.stop(false, 2000);
        BatchWriter manual = new BatchWriter(new LogQueue(100), db, new IdCache(DbConfig.Dialect.SQLITE, ""),
                new BlockStore(), 1000, 100, Logger.getLogger("test"));
        AtomicInteger setAutoCommitCalls = new AtomicInteger();
        AtomicInteger commitCalls = new AtomicInteger();
        AtomicInteger spoolReceiptSqlCalls = new AtomicInteger();

        try (Connection raw = db.openDedicated()) {
            raw.setAutoCommit(false);
            Connection proxy = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (ignored, method, args) -> {
                        switch (method.getName()) {
                            case "setAutoCommit" -> setAutoCommitCalls.incrementAndGet();
                            case "commit" -> commitCalls.incrementAndGet();
                            case "prepareStatement" -> {
                                if (args != null && args.length > 0 && String.valueOf(args[0]).contains("spool_applied")) {
                                    spoolReceiptSqlCalls.incrementAndGet();
                                }
                            }
                            default -> {
                            }
                        }
                        try {
                            return method.invoke(raw, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getTargetException();
                        }
                    });

            // Two normal RAM batches: no setAutoCommit toggling, no jl_spool_applied SQL, one commit each.
            manual.write(proxy, List.of(record("Notch", 1), record("Notch", 2)), null);
            manual.write(proxy, List.of(record("Notch", 3), record("Notch", 4)), null);
            assertEquals(0, setAutoCommitCalls.get(), "explicit-commit writer must not toggle autocommit per batch");
            assertEquals(2, commitCalls.get(), "each RAM batch should commit once");
            assertEquals(0, spoolReceiptSqlCalls.get(), "RAM batches must not touch jl_spool_applied");

            // Spooled replay still uses jl_spool_applied, prevents duplicate replay, and commits receipt cleanup.
            manual.write(proxy, List.of(record("Notch", 5)), "spool-test.bin");
            manual.write(proxy, List.of(record("Notch", 5)), "spool-test.bin");
            manual.removeReceipt(proxy, "spool-test.bin");
            assertEquals(0, setAutoCommitCalls.get());
            assertEquals(5, commitCalls.get());
            assertTrue(spoolReceiptSqlCalls.get() >= 4);
        }

        assertEquals(5, rows("jl_block"));
        assertEquals(0, rows("jl_spool_applied"));
    }
}
