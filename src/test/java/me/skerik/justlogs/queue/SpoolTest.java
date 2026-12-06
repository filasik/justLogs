package me.skerik.justlogs.queue;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.BlockRecord;
import me.skerik.justlogs.model.ChatRecord;
import me.skerik.justlogs.model.CommandRecord;
import me.skerik.justlogs.model.ContainerRecord;
import me.skerik.justlogs.model.EntityRecord;
import me.skerik.justlogs.model.InteractRecord;
import me.skerik.justlogs.model.ItemRecord;
import me.skerik.justlogs.model.LogRecord;
import me.skerik.justlogs.model.SessionRecord;
import me.skerik.justlogs.model.SignRecord;
import me.skerik.justlogs.storage.BlockStore;
import me.skerik.justlogs.storage.Database;
import me.skerik.justlogs.storage.DbConfig;
import me.skerik.justlogs.storage.IdCache;
import me.skerik.justlogs.storage.Migrations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpoolTest {

    private static final Logger LOG = Logger.getLogger("SpoolTest");

    @TempDir Path dir;

    @Test
    void roundTripsBlockAndContainerRecords() {
        Spool spool = new Spool(dir.resolve("spool"), LOG);
        Actor player = Actor.player(UUID.randomUUID(), "Steve");
        BlockRecord b1 = new BlockRecord(1000, player, Action.BREAK, "world", 1, 64, -2,
                "chest", "facing=north", "air", "", new byte[]{1, 2, 3, 4});
        BlockRecord b2 = new BlockRecord(1001, Actor.TNT, Action.EXPLODE, "world_nether", 5, 30, 8,
                "netherrack", "", "air", "");
        ContainerRecord c1 = new ContainerRecord(1002, player, Action.DEPOSIT, "world", 10, 64, 10,
                "chest", "diamond_sword", 1, new byte[]{9, 8, 7});
        ContainerRecord c2 = new ContainerRecord(1003, player, Action.WITHDRAW, "world", 10, 64, 10,
                "barrel", "cobblestone", 64, null);

        assertTrue(spool.write(List.of(b1, b2)));
        assertTrue(spool.write(List.of(c1, c2)));
        assertEquals(4, spool.pendingCount());
        assertTrue(spool.pendingBytes() > 0);

        // Simulate restart: new Spool instance scans existing files
        Spool reopened = new Spool(dir.resolve("spool"), LOG);
        assertEquals(4, reopened.pendingCount());

        Spool.Batch first = reopened.peek().orElseThrow();
        assertEquals(2, first.records().size());
        BlockRecord rb1 = (BlockRecord) first.records().get(0);
        assertEquals(b1.actor(), rb1.actor());
        assertEquals(b1.action(), rb1.action());
        assertEquals("chest", rb1.oldMaterial());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, rb1.oldNbt());
        BlockRecord rb2 = (BlockRecord) first.records().get(1);
        assertEquals(Actor.TNT, rb2.actor());
        assertEquals(null, rb2.oldNbt());
        reopened.ack(first);
        assertEquals(2, reopened.pendingCount());

        Spool.Batch second = reopened.peek().orElseThrow();
        assertEquals(2, second.records().size());
        ContainerRecord rc1 = (ContainerRecord) second.records().get(0);
        assertEquals("diamond_sword", rc1.material());
        assertArrayEquals(new byte[]{9, 8, 7}, rc1.itemData());
        ContainerRecord rc2 = (ContainerRecord) second.records().get(1);
        assertEquals(64, rc2.amount());
        assertEquals(null, rc2.itemData());
        reopened.ack(second);

        assertEquals(0, reopened.pendingCount());
        assertEquals(0, reopened.pendingBytes());
        assertTrue(reopened.peek().isEmpty());
    }

    @Test
    void discardsCorruptAndTempFilesWithoutLosingValidOnes() throws Exception {
        Path spoolDir = dir.resolve("spool");
        Files.createDirectories(spoolDir);
        Files.writeString(spoolDir.resolve("spool-0000000000001-000001.bin"), "not-a-spool");
        Files.writeString(spoolDir.resolve("spool-0000000000002-000002.tmp"), "partial");

        Spool spool = new Spool(spoolDir, LOG);
        BlockRecord b = new BlockRecord(2000, Actor.FIRE, Action.BURN, "world", 0, 64, 0, "oak_log", "", "air", "");
        assertTrue(spool.write(List.of(b)));
        assertEquals(1, spool.pendingCount());

        Spool.Batch batch = spool.peek().orElseThrow();
        assertEquals(1, batch.records().size());
        spool.ack(batch);
        assertFalse(Files.exists(spoolDir.resolve("spool-0000000000002-000002.tmp")));
    }

    @Test
    void keepsSegmentsFromANewerVersionPending() throws Exception {
        Path spoolDir = dir.resolve("spool");
        Spool spool = new Spool(spoolDir, LOG);
        BlockRecord block = new BlockRecord(2000, Actor.FIRE, Action.BURN, "world", 0, 64, 0,
                "oak_log", "", "air", "");
        assertTrue(spool.write(List.of(block)));
        Path file = spool.peek().orElseThrow().file();
        byte[] bytes = Files.readAllBytes(file);
        java.nio.ByteBuffer.wrap(bytes).putInt(Integer.BYTES, Integer.MAX_VALUE);
        Files.write(file, bytes);

        Spool reopened = new Spool(spoolDir, LOG);
        assertTrue(reopened.hasPreviousRun());
        assertTrue(reopened.peek().isEmpty());
        assertTrue(reopened.hasPending());
        assertTrue(Files.exists(file));
    }

    @Test
    void respectsMaxBytesLimit() {
        BlockRecord b = new BlockRecord(2000, Actor.FIRE, Action.BURN, "world", 0, 64, 0, "oak_log", "", "air", "");
        Spool probe = new Spool(dir.resolve("probe"), LOG);
        assertTrue(probe.write(List.of(b)));
        long size = probe.pendingBytes();
        Spool tooSmall = new Spool(dir.resolve("too-small"), size - 1, LOG);
        assertFalse(tooSmall.write(List.of(b)));
        assertEquals(0, tooSmall.pendingBytes());
        Spool spool = new Spool(dir.resolve("spool"), size, LOG);
        assertTrue(spool.write(List.of(b)));
        assertFalse(spool.write(List.of(b)));
        assertEquals(size, spool.pendingBytes());
    }

    @Test
    void startupSpoolDoesNotSatisfyAFlushForNewRowsAndFullSpoolKeepsUnwrittenRows() throws Exception {
        try (Database db = new Database(DbConfig.sqlite(dir.resolve("flush.db"), 3))) {
            Migrations.migrate(db);
            Path spoolDir = dir.resolve("spool");
            Spool original = new Spool(spoolDir, LOG);
            BlockRecord block = new BlockRecord(3000, Actor.FIRE, Action.BURN, "world", 1, 64, 0, "oak_log", "", "air", "");
            assertTrue(original.write(List.of(block)));
            // The replayed block succeeds, but the new chat write must wait while it cannot spill or commit.
            Spool spool = new Spool(spoolDir, original.pendingBytes(), LOG);
            db.call(c -> {
                c.createStatement().execute("ALTER TABLE jl_chat RENAME TO jl_chat_away");
                return null;
            });
            LogQueue queue = new LogQueue(10);
            Actor actor = Actor.player(UUID.randomUUID(), "Steve");
            queue.offer(new ChatRecord(3001, actor, "world", 1, 64, 0, "x".repeat(200)));
            BatchWriter writer = new BatchWriter(queue, db, new IdCache(DbConfig.Dialect.SQLITE, ""), new BlockStore(), spool,
                    20, 1, LOG);
            writer.start();
            try {
                var flushed = writer.flushAll();
                for (int i = 0; i < 100 && writer.lastError() == null; i++) Thread.sleep(30);
                assertEquals(1, rows(db, "jl_block"));
                assertFalse(flushed.isDone(), "dequeued startup rows are unrelated to the current flush marker");
                assertEquals(0, spool.pendingCount());
                db.call(c -> {
                    c.createStatement().execute("ALTER TABLE jl_chat_away RENAME TO jl_chat");
                    return null;
                });
                flushed.get(10, TimeUnit.SECONDS);
                assertEquals(1, rows(db, "jl_chat"));
            } finally {
                writer.stop(true, 2000);
            }
        }
    }

    @Test
    void replayRemovesAnAlreadyCommittedSegmentWithoutDuplicatingItsRows() throws Exception {
        try (Database db = new Database(DbConfig.sqlite(dir.resolve("receipt.db"), 3))) {
            Migrations.migrate(db);
            Path spoolDir = dir.resolve("spool");
            Spool spool = new Spool(spoolDir, LOG);
            BlockRecord block = new BlockRecord(3000, Actor.FIRE, Action.BURN, "world", 1, 64, 0, "oak_log", "", "air", "");
            assertTrue(spool.write(List.of(block)));
            IdCache ids = new IdCache(DbConfig.Dialect.SQLITE, "");
            BlockStore blocks = new BlockStore();
            String receipt = spool.receipt(spool.peek().orElseThrow());
            db.call(c -> Database.transaction(c, tx -> {
                blocks.insert(tx, ids, List.of(block));
                try (var ps = tx.prepareStatement("INSERT INTO jl_spool_applied (segment) VALUES (?)")) {
                    ps.setString(1, receipt);
                    ps.executeUpdate();
                }
                return null;
            }));
            Spool reopened = new Spool(spoolDir, LOG);
            BatchWriter writer = new BatchWriter(new LogQueue(10), db, ids, blocks, reopened, 20, 100, LOG);
            writer.start();
            try {
                writer.flushAll().get(5, TimeUnit.SECONDS);
                assertEquals(1, rows(db, "jl_block"));
                assertEquals(0, rows(db, "jl_spool_applied"));
                assertEquals(0, reopened.pendingCount());
            } finally {
                writer.stop(false, 2000);
            }
        }
    }

    private static long rows(Database db, String table) throws Exception {
        return db.call(c -> {
            try (var st = c.createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    @Test
    void batchWriterSpoolsOnOutageAndReplaysOnRecovery() throws Exception {
        Database db = new Database(DbConfig.sqlite(dir.resolve("test.db"), 3));
        try {
            Migrations.migrate(db);
            Path spoolDir = dir.resolve("spool");
            Spool spool = new Spool(spoolDir, LOG);
            LogQueue queue = new LogQueue(1000);
            BatchWriter writer = new BatchWriter(queue, db, new IdCache(DbConfig.Dialect.SQLITE, ""),
                    new BlockStore(), spool, 20, 100, LOG);
            writer.start();

            // Break DB so writes fail and spool to disk
            db.call(c -> {
                c.createStatement().execute("ALTER TABLE jl_block RENAME TO jl_block_away");
                return null;
            });
            for (int i = 0; i < 15; i++) {
                queue.offer(new BlockRecord(3000 + i, Actor.FIRE, Action.BURN, "world", i, 64, 0, "oak_log", "", "air", ""));
            }
            for (int i = 0; i < 100 && writer.spooledCount() < 15; i++) Thread.sleep(25);
            assertEquals(15, writer.spooledCount());
            assertEquals(0, queue.size());

            // Restore DB and stop/restart writer to replay immediately without waiting for 1s backoff
            writer.stop(true, 2000);
            db.call(c -> {
                c.createStatement().execute("ALTER TABLE jl_block_away RENAME TO jl_block");
                return null;
            });

            Spool restartedSpool = new Spool(spoolDir, LOG);
            assertEquals(15, restartedSpool.pendingCount());
            BatchWriter restarted = new BatchWriter(new LogQueue(1000), db, new IdCache(DbConfig.Dialect.SQLITE, ""),
                    new BlockStore(), restartedSpool, 20, 100, LOG);
            restarted.start();
            for (int i = 0; i < 100 && restarted.spooledCount() > 0; i++) Thread.sleep(25);
            restarted.flushAll().get(5, TimeUnit.SECONDS);

            assertEquals(0, restarted.spooledCount());
            long count = db.call(c -> {
                try (var st = c.createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM jl_block")) {
                    rs.next();
                    return rs.getLong(1);
                }
            });
            assertEquals(15, count);
            restarted.stop(false, 2000);
        } finally {
            db.close();
        }
    }

    @Test
    void spillsRecordsOfferedDuringBackoffWithoutWaitingForRetry() throws Exception {
        try (Database db = new Database(DbConfig.sqlite(dir.resolve("backoff-spill.db"), 3))) {
            Migrations.migrate(db);
            db.call(c -> {
                c.createStatement().execute("ALTER TABLE jl_block RENAME TO jl_block_away");
                return null;
            });
            Spool spool = new Spool(dir.resolve("spool-backoff"), LOG);
            LogQueue queue = new LogQueue(100);
            BatchWriter writer = new BatchWriter(queue, db, new IdCache(DbConfig.Dialect.SQLITE, ""),
                    new BlockStore(), spool, 20, 10, LOG);
            writer.start();
            try {
                queue.offer(new BlockRecord(4000, Actor.FIRE, Action.BURN, "world", 0, 64, 0, "oak_log", "", "air", ""));
                for (int i = 0; i < 100 && writer.spooledCount() < 1; i++) Thread.sleep(15);
                assertEquals(1, writer.spooledCount());

                // Writer is now inside its 1000 ms backoff window. New records must still spill quickly.
                long start = System.nanoTime();
                for (int i = 1; i <= 20; i++) {
                    assertTrue(queue.offer(new BlockRecord(4000 + i, Actor.FIRE, Action.BURN, "world", i, 64, 0,
                            "oak_log", "", "air", "")));
                }
                for (int i = 0; i < 40 && writer.spooledCount() < 21; i++) Thread.sleep(15);
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                assertEquals(21, writer.spooledCount());
                assertEquals(0, queue.size());
                assertTrue(elapsedMs < 800, "expected spill during backoff before 1s retry, took " + elapsedMs + " ms");
            } finally {
                writer.stop(true, 2000);
            }
        }
    }

    @Test
    void roundTripsExtendedRecordTypes() {
        Spool spool = new Spool(dir.resolve("ext"), LOG);
        Actor steve = Actor.player(UUID.randomUUID(), "Steve");
        List<LogRecord> all = List.of(
                new SignRecord(100, steve, Action.SIGN_EDIT, "world", 1, 64, 1, 1, "old", "new"),
                new ChatRecord(101, steve, "world", 1, 64, 1, "hi there"),
                new CommandRecord(102, steve, "world", 1, 64, 1, "/spawn"),
                new SessionRecord(103, steve, Action.LOGIN, "world", 1, 64, 1, "hash", null),
                new InteractRecord(104, steve, Action.CLICK, "world", 2, 64, 2, "oak_button"),
                new ItemRecord(105, steve, Action.DROP, "world", 2, 64, 2, "diamond", 3, new byte[]{7, 8}),
                new EntityRecord(106, steve, Action.PLAYER_DEATH, "world", 3, 64, 3, "player", steve, 5, "Steve", "fall")
        );
        assertTrue(spool.write(all));
        Spool.Batch batch = spool.peek().orElseThrow();
        assertEquals(all.size(), batch.records().size());
        assertEquals("hi there", ((ChatRecord) batch.records().get(1)).message());
        assertEquals("hash", ((SessionRecord) batch.records().get(3)).ipHash());
        assertArrayEquals(new byte[]{7, 8}, ((ItemRecord) batch.records().get(5)).itemData());
        assertEquals("fall", ((EntityRecord) batch.records().get(6)).detail());
        spool.ack(batch);
    }
}
