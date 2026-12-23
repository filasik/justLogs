package me.skerik.justlogs.queue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Level;
import java.util.logging.Logger;
import me.skerik.justlogs.model.BlockRecord;
import me.skerik.justlogs.model.ChatRecord;
import me.skerik.justlogs.model.CommandRecord;
import me.skerik.justlogs.model.ContainerRecord;
import me.skerik.justlogs.model.EntityRecord;
import me.skerik.justlogs.model.InteractRecord;
import me.skerik.justlogs.model.ItemRecord;
import me.skerik.justlogs.model.SignRecord;
import me.skerik.justlogs.model.SessionRecord;
import me.skerik.justlogs.storage.EntityStore;
import me.skerik.justlogs.storage.InteractStore;
import me.skerik.justlogs.storage.ItemStore;
import me.skerik.justlogs.storage.SessionStore;
import me.skerik.justlogs.storage.SignStore;
import me.skerik.justlogs.storage.TextStore;
import me.skerik.justlogs.model.LogRecord;
import me.skerik.justlogs.storage.BlockStore;
import me.skerik.justlogs.storage.ContainerStore;
import me.skerik.justlogs.storage.Database;
import me.skerik.justlogs.storage.DbConfig;
import me.skerik.justlogs.storage.IdCache;
import me.skerik.justlogs.storage.Migrations;
import org.jspecify.annotations.Nullable;

/**
 * The only thread that writes log rows. Drains the {@link LogQueue} every flush interval (or immediately while a full
 * batch, flush waiter, spool replay or shutdown drain is pending), resolves dictionary ids, and inserts each batch in
 * one transaction on its own connection. When the database is down the batch stays in memory or spills to the
 * {@link Spool} and the write is retried with an exponential back-off (1 s up to 60 s).
 */
public final class BatchWriter {

    private static final class Waiter {
        private volatile long marker;
        private final CompletableFuture<Void> future = new CompletableFuture<>();

        Waiter(long marker) {
            this.marker = marker;
        }
    }

    private static final class Pending {
        private final List<LogRecord> records = new ArrayList<>();

        boolean isEmpty() {
            return records.isEmpty();
        }

        void clear() {
            records.clear();
        }
    }

    private final LogQueue queue;
    private final Database db;
    private IdCache ids;
    private final BlockStore blocks;
    private final ContainerStore containers = new ContainerStore();
    private final SignStore signs = new SignStore();
    private final TextStore texts = new TextStore();
    private final SessionStore sessions = new SessionStore();
    private final InteractStore interacts = new InteractStore();
    private final ItemStore items = new ItemStore();
    private final EntityStore entities = new EntityStore();
    private final @Nullable Spool spool;
    private final Logger log;
    private final Throughput throughput = new Throughput();
    private final ConcurrentLinkedQueue<Waiter> waiters = new ConcurrentLinkedQueue<>();
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong writtenThisRun = new AtomicLong();
    private final AtomicLong flushes = new AtomicLong();
    private volatile boolean startupReplayed;
    private volatile int flushIntervalMs;
    private volatile int batchSize;
    private volatile boolean running;
    private volatile boolean drainOnStop;
    private volatile long lastFlushMillis;
    private volatile int pendingRecords;
    private volatile @Nullable String lastError;
    private @Nullable Thread thread;

    public BatchWriter(LogQueue queue, Database db, IdCache ids, BlockStore blocks, int flushIntervalMs, int batchSize,
                       Logger log) {
        this(queue, db, ids, blocks, null, flushIntervalMs, batchSize, log);
    }

    public BatchWriter(LogQueue queue, Database db, IdCache ids, BlockStore blocks, @Nullable Spool spool,
                       int flushIntervalMs, int batchSize, Logger log) {
        this.queue = queue;
        this.db = db;
        this.ids = ids.emptyCopy();
        this.blocks = blocks;
        this.spool = spool;
        this.startupReplayed = spool == null || !spool.hasPreviousRun();
        this.flushIntervalMs = flushIntervalMs;
        this.batchSize = batchSize;
        this.log = log;
    }

    public void configure(int flushIntervalMs, int batchSize) {
        this.flushIntervalMs = flushIntervalMs;
        this.batchSize = batchSize;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        Thread t = new Thread(this::loop, "JustLogs-Writer");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    /**
     * Completes when everything offered before this call has been written. Lookups, inspection and rollbacks wait for
     * this so an admin sees a block broken 100 ms ago.
     */
    public CompletableFuture<Void> flushUpTo(long marker) {
        if (flushed(marker)) return CompletableFuture.completedFuture(null);
        if (!running) return CompletableFuture.failedFuture(shutdownError());
        return registerWaiter(new Waiter(marker));
    }

    public CompletableFuture<Void> flushAll() {
        if (!running) return flushUpTo(queue.accepted());
        // Publication of a record and incrementing the accepted counter can interleave across Folia producers.
        // An in-queue barrier captures the actual order of all records published before this call.
        Waiter waiter = new Waiter(Long.MAX_VALUE);
        queue.offerBarrier(marker -> waiter.marker = marker);
        return registerWaiter(waiter);
    }

    private CompletableFuture<Void> registerWaiter(Waiter waiter) {
        waiters.add(waiter);
        if (!running) failWaiters();
        wake();
        return waiter.future;
    }

    /**
     * Stops the writer. With {@code drain} the remaining queue is written first, but never longer than the timeout.
     *
     * @return records that could not be written
     */
    public synchronized long stop(boolean drain, long timeoutMillis) {
        Thread t = thread;
        if (t == null) return queue.size();
        drainOnStop = drain;
        running = false;
        LockSupport.unpark(t);
        try {
            t.join(timeoutMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            t.interrupt();
            try {
                t.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        thread = null;
        failWaiters();
        return (long) pendingRecords + queue.size();
    }

    public long spooledCount() {
        return spool == null ? 0 : spool.pendingCount();
    }

    public Throughput throughput() {
        return throughput;
    }

    public long lastFlushMillis() {
        return lastFlushMillis;
    }

    public @Nullable String lastError() {
        return lastError;
    }

    public long written() {
        return written.get();
    }

    long flushes() {
        return flushes.get();
    }

    private void wake() {
        Thread t = thread;
        if (t != null) LockSupport.unpark(t);
    }

    // ── writer thread ──────────────────────────────────────────────────────────────

    private void loop() {
        Connection conn = null;
        Pending pending = new Pending();
        long backoffMs = 1000;
        try {
            while (running || (drainOnStop && (!pending.isEmpty() || queue.size() > 0))) {
                Spool.Batch spooled = null;
                if (spool != null && spool.hasPending()) {
                    spooled = spool.peek().orElse(null);
                    if (spooled == null && spool.hasPending()) {
                        // Keep the replay order if an I/O error prevented reading the oldest segment.
                        if (!running) break;
                        parkWithSpill(pending, backoffMs, spillToDisk(pending));
                        if (Thread.currentThread().isInterrupted()) break;
                        backoffMs = Math.min(60_000, backoffMs * 2);
                        continue;
                    }
                }
                if (spool != null && !spool.hasPreviousRun()) startupReplayed = true;
                if (spooled == null && pending.isEmpty()) drainTo(pending);
                List<LogRecord> batch = spooled != null ? spooled.records() : pending.records;
                if (batch.isEmpty()) {
                    completeWaiters();
                    if (!running) break;
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(flushIntervalMs));
                    continue;
                }
                try {
                    if (conn == null) {
                        conn = db.openDedicated();
                        ids.preload(conn);
                        // Keep MariaDB/MySQL in explicit-commit mode to avoid two SET autocommit round-trips per batch.
                        // SQLite stays in auto-commit between batches so commit() does not immediately start BEGIN IMMEDIATE.
                        if (db.dialect() == DbConfig.Dialect.MARIADB) conn.setAutoCommit(false);
                    }
                    long started = System.nanoTime();
                    int completed = batch.size();
                    if (spooled != null && spool != null) {
                        String receipt = spool.receipt(spooled);
                        write(conn, batch, receipt);
                        if (!spool.ack(spooled)) {
                            if (!running) break;
                            parkWithSpill(pending, backoffMs, spillToDisk(pending));
                            if (Thread.currentThread().isInterrupted()) break;
                            backoffMs = Math.min(60_000, backoffMs * 2);
                            continue;
                        }
                        removeReceipt(conn, receipt);
                        if (!spool.hasPreviousRun()) startupReplayed = true;
                        if (!spooled.fromPreviousRun()) writtenThisRun.addAndGet(batch.size());
                    } else {
                        write(conn, batch, null);
                        writtenThisRun.addAndGet(batch.size());
                        pending.clear();
                        pendingRecords = 0;
                    }
                    long now = System.currentTimeMillis();
                    throughput.record(completed, now);
                    lastFlushMillis = (System.nanoTime() - started) / 1_000_000;
                    written.addAndGet(completed);
                    flushes.incrementAndGet();
                    lastError = null;
                    backoffMs = 1000;
                    completeWaiters();
                    if (running && shouldPace()) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(flushIntervalMs));
                    }
                } catch (SQLException | RuntimeException e) {
                    lastError = String.valueOf(e.getMessage());
                    log.log(Level.WARNING, "Cannot write " + batch.size() + " log records, retrying in "
                            + backoffMs / 1000 + " s (" + e.getMessage() + ")");
                    closeQuietly(conn);
                    conn = null;
                    // A dictionary ID resolved inside the failed transaction may have rolled back.
                    ids = ids.emptyCopy();
                    boolean canSpill = spillToDisk(pending);
                    if (!running && drainOnStop) break; // shutting down against a dead database: spooled or give up
                    parkWithSpill(pending, backoffMs, canSpill);
                    backoffMs = Math.min(60_000, backoffMs * 2);
                }
                if (Thread.currentThread().isInterrupted()) break;
            }
        } finally {
            if (drainOnStop) spillToDisk(pending);
            closeQuietly(conn);
            failWaiters();
        }
    }

    private void parkWithSpill(Pending pending, long backoffMs, boolean canSpill) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(backoffMs);
        while (running && !Thread.currentThread().isInterrupted()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return;
            long slice = Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(Math.min(Math.max(10, flushIntervalMs), 1000)));
            LockSupport.parkNanos(slice);
            if (!running || Thread.currentThread().isInterrupted()) return;
            if (canSpill && (!pending.isEmpty() || queue.size() > 0)) {
                canSpill = spillToDisk(pending);
            }
        }
    }

    private boolean shouldPace() {
        return waiters.isEmpty()
                && queue.size() < batchSize
                && (spool == null || !spool.hasPending());
    }

    private void drainTo(Pending pending) {
        pendingRecords = queue.drainTo(pending.records, batchSize);
    }

    private boolean spillToDisk(Pending pending) {
        if (spool == null) return false;
        if (pending.isEmpty()) drainTo(pending);
        while (!pending.isEmpty()) {
            if (!spool.write(pending.records)) return false;
            pending.clear();
            drainTo(pending);
        }
        return true;
    }

    void write(Connection conn, List<LogRecord> batch, @Nullable String receipt) throws SQLException {
        if (conn.getAutoCommit()) {
            Database.transaction(conn, tx -> {
                if (receipt == null || reserveReceipt(tx, receipt)) writeRows(tx, batch);
                return null;
            });
            return;
        }
        try {
            if (receipt == null || reserveReceipt(conn, receipt)) writeRows(conn, batch);
            conn.commit();
        } catch (SQLException | RuntimeException e) {
            try {
                conn.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    /** The receipt and all fact rows commit together so a spooled segment cannot duplicate rows on replay. */
    private boolean reserveReceipt(Connection conn, String receipt) throws SQLException {
        String table = Migrations.table("spool_applied");
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM " + table + " WHERE segment = ?")) {
            ps.setString(1, receipt);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return false;
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + table + " (segment) VALUES (?)")) {
            ps.setString(1, receipt);
            ps.executeUpdate();
            return true;
        }
    }

    void removeReceipt(Connection conn, String receipt) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + Migrations.table("spool_applied")
                + " WHERE segment = ?")) {
            ps.setString(1, receipt);
            ps.executeUpdate();
            if (!conn.getAutoCommit()) conn.commit();
        } catch (SQLException e) {
            rollbackQuietly(conn);
            log.log(Level.WARNING, "Cannot remove completed spool receipt " + receipt, e);
        }
    }

    private static void rollbackQuietly(Connection conn) {
        try {
            if (!conn.getAutoCommit()) conn.rollback();
        } catch (SQLException ignored) {
            // nothing useful to do
        }
    }

    private void writeRows(Connection conn, List<LogRecord> batch) throws SQLException {
        List<BlockRecord> blockRows = new ArrayList<>(batch.size());
        List<ContainerRecord> containerRows = new ArrayList<>();
        List<SignRecord> signRows = new ArrayList<>();
        List<ChatRecord> chatRows = new ArrayList<>();
        List<CommandRecord> commandRows = new ArrayList<>();
        List<SessionRecord> sessionRows = new ArrayList<>();
        List<InteractRecord> interactRows = new ArrayList<>();
        List<ItemRecord> itemRows = new ArrayList<>();
        List<EntityRecord> entityRows = new ArrayList<>();
        for (LogRecord r : batch) {
            switch (r) {
                case BlockRecord b -> blockRows.add(b);
                case ContainerRecord cr -> containerRows.add(cr);
                case SignRecord sr -> signRows.add(sr);
                case ChatRecord ch -> chatRows.add(ch);
                case CommandRecord cm -> commandRows.add(cm);
                case SessionRecord se -> sessionRows.add(se);
                case InteractRecord in -> interactRows.add(in);
                case ItemRecord it -> itemRows.add(it);
                case EntityRecord en -> entityRows.add(en);
            }
        }
        blocks.insert(conn, ids, blockRows);
        containers.insert(conn, ids, containerRows);
        signs.insert(conn, ids, signRows);
        texts.insertChat(conn, ids, chatRows);
        texts.insertCommand(conn, ids, commandRows);
        sessions.insert(conn, ids, sessionRows);
        interacts.insert(conn, ids, interactRows);
        items.insert(conn, ids, itemRows);
        entities.insert(conn, ids, entityRows);
    }

    private void completeWaiters() {
        // Waiters can be added slightly out of marker order by concurrent callers, so scan them all
        waiters.removeIf(w -> {
            if (!flushed(w.marker)) return false;
            w.future.complete(null);
            return true;
        });
    }

    private void failWaiters() {
        Waiter w;
        while ((w = waiters.poll()) != null) {
            if (flushed(w.marker)) w.future.complete(null);
            else w.future.completeExceptionally(shutdownError());
        }
    }

    private boolean flushed(long marker) {
        return startupReplayed && writtenThisRun.get() >= marker;
    }

    private static IllegalStateException shutdownError() {
        return new IllegalStateException("JustLogs is shutting down");
    }

    private static void closeQuietly(@Nullable Connection c) {
        if (c == null) return;
        try {
            c.close();
        } catch (SQLException ignored) {
            // nothing useful to do
        }
    }
}
