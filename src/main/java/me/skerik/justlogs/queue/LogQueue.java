package me.skerik.justlogs.queue;

import java.util.Collection;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import me.skerik.justlogs.model.LogRecord;

/**
 * Unbounded-looking, lock-free hand-over from listener threads to the single writer. {@code offer} never blocks and
 * does no I/O. On Folia many region threads offer concurrently, one thread drains.
 */
public final class LogQueue {

    private sealed interface Entry permits RecordEntry, FlushBarrier {
    }

    private record RecordEntry(LogRecord record) implements Entry {
    }

    private record FlushBarrier(LongConsumer mark) implements Entry {
    }

    private final ConcurrentLinkedQueue<Entry> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger size = new AtomicInteger();
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private volatile int softLimit;
    /** Number of log records seen by the single consumer, excluding flush barriers. */
    private long drained;

    /** @param softLimit low-priority records are dropped at this size, all records at twice this size */
    public LogQueue(int softLimit) {
        this.softLimit = softLimit;
    }

    public void setSoftLimit(int softLimit) {
        this.softLimit = softLimit;
    }

    /** @return false if the record was dropped because the writer cannot keep up */
    public boolean offer(LogRecord record) {
        int current;
        do {
            int limit = softLimit;
            current = size.get();
            if (current >= 2L * limit || (current >= limit && record.lowPriority())) {
                dropped.incrementAndGet();
                return false;
            }
        } while (!size.compareAndSet(current, current + 1));
        queue.add(new RecordEntry(record));
        accepted.incrementAndGet();
        return true;
    }

    /** Marks the FIFO boundary for a flush without competing with records for queue capacity. */
    void offerBarrier(LongConsumer onBoundary) {
        queue.add(new FlushBarrier(onBoundary));
    }

    /** Moves up to {@code max} records into {@code out}; returns how many. Writer thread only. */
    public int drainTo(Collection<? super LogRecord> out, int max) {
        int n = 0;
        Entry entry;
        while (n < max && (entry = queue.poll()) != null) {
            switch (entry) {
                case RecordEntry r -> {
                    out.add(r.record());
                    n++;
                    drained++;
                }
                case FlushBarrier barrier -> barrier.mark().accept(drained);
            }
        }
        if (n > 0) size.addAndGet(-n);
        return n;
    }

    public int size() {
        return size.get();
    }

    /** Records accepted since start; a marker for "everything offered up to now". */
    public long accepted() {
        return accepted.get();
    }

    public long dropped() {
        return dropped.get();
    }

    public int softLimit() {
        return softLimit;
    }
}
