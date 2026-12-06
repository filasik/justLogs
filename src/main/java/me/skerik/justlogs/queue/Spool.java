package me.skerik.justlogs.queue;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UTFDataFormatException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.BlockRecord;
import me.skerik.justlogs.model.ChatRecord;
import me.skerik.justlogs.model.CommandRecord;
import me.skerik.justlogs.model.ContainerRecord;
import me.skerik.justlogs.model.EntityRecord;
import me.skerik.justlogs.model.InteractRecord;
import me.skerik.justlogs.model.ItemRecord;
import me.skerik.justlogs.model.SignRecord;
import me.skerik.justlogs.model.SessionRecord;
import me.skerik.justlogs.model.LogRecord;
import org.jspecify.annotations.Nullable;

/**
 * Disk overflow for {@link BatchWriter}: when the database is unreachable or shutdown times out, unsaved batches are
 * written as segment files ({@code spool-*.bin}) and replayed in order once the database comes back.
 *
 * <p>Each segment is written to a {@code .tmp} file and renamed atomically, so a crash mid-write never leaves a half
 * written segment behind.
 */
public final class Spool {

    public static final long DEFAULT_MAX_BYTES = 256L * 1024 * 1024;
    private static final int MAGIC = 0x4A4C5350; // "JLSP"
    private static final int VERSION = 1;
    private static final byte TYPE_BLOCK = 1;
    private static final byte TYPE_CONTAINER = 2;
    private static final byte TYPE_SIGN = 3;
    private static final byte TYPE_CHAT = 4;
    private static final byte TYPE_COMMAND = 5;
    private static final byte TYPE_SESSION = 6;
    private static final byte TYPE_INTERACT = 7;
    private static final byte TYPE_ITEM = 8;
    private static final byte TYPE_ENTITY = 9;

    public record Batch(Path file, List<LogRecord> records, long sizeBytes, boolean fromPreviousRun) {
    }

    private final Path dir;
    private final long maxBytes;
    private final Logger log;
    private final AtomicLong pendingRecords = new AtomicLong();
    private final AtomicLong pendingBytes = new AtomicLong();
    private final Set<Path> previousRun = ConcurrentHashMap.newKeySet();
    private final String legacyReceiptPrefix;
    private long lastTimestamp;
    private boolean fullWarned;

    public Spool(Path dir, Logger log) {
        this(dir, DEFAULT_MAX_BYTES, log);
    }

    public Spool(Path dir, long maxBytes, Logger log) {
        this.dir = dir;
        this.maxBytes = maxBytes;
        this.log = log;
        legacyReceiptPrefix = UUID.nameUUIDFromBytes(dir.toAbsolutePath().normalize().toString()
                .getBytes(StandardCharsets.UTF_8)).toString() + ':';
        scanExisting(true);
    }

    public long pendingCount() {
        return pendingRecords.get();
    }

    public long pendingBytes() {
        return pendingBytes.get();
    }

    public boolean hasPending() {
        return pendingRecords.get() > 0;
    }

    /** Identifies a segment in the replay receipt table, also for files written by old releases. */
    public String receipt(Batch batch) {
        String name = batch.file().getFileName().toString();
        // Old filenames used only a timestamp and process-local sequence number.
        return name.length() == "spool-0000000000000-000000.bin".length() ? legacyReceiptPrefix + name : name;
    }

    /** Writes a batch to disk. Returns {@code false} if the spool is full or an I/O error occurs. */
    public boolean write(List<LogRecord> records) {
        return write(nextSegment(), records);
    }

    String nextSegment() {
        lastTimestamp = Math.max(System.currentTimeMillis(), lastTimestamp + 1);
        return String.format(Locale.ROOT, "spool-%013d-%s.bin", lastTimestamp, UUID.randomUUID());
    }

    boolean write(String segment, List<LogRecord> records) {
        if (records.isEmpty()) return true;
        if (pendingBytes.get() >= maxBytes) return spoolFull();
        Path tmp = dir.resolve(segment + ".tmp");
        try {
            Files.createDirectories(dir);
            Path bin = dir.resolve(segment);
            try (DataOutputStream out = new DataOutputStream(new LimitedOutput(
                    new BufferedOutputStream(Files.newOutputStream(tmp)), maxBytes - pendingBytes.get()))) {
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeInt(records.size());
                for (LogRecord r : records) writeRecord(out, r);
            }
            long bytes = Files.size(tmp);
            if (bytes > maxBytes - pendingBytes.get()) return spoolFull();
            moveAtomic(tmp, bin);
            pendingRecords.addAndGet(records.size());
            pendingBytes.addAndGet(bytes);
            fullWarned = false;
            return true;
        } catch (CapacityExceeded e) {
            return spoolFull();
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to write spool batch to " + dir, e);
            return false;
        } finally {
            if (Files.exists(tmp)) deleteQuietly(tmp);
        }
    }

    private static final class CapacityExceeded extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private static final class LimitedOutput extends FilterOutputStream {
        private long remaining;

        LimitedOutput(OutputStream out, long remaining) {
            super(out);
            this.remaining = remaining;
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
        }

        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            reserve(length);
            out.write(data, offset, length);
        }

        private void reserve(int length) throws CapacityExceeded {
            if (length > remaining) throw new CapacityExceeded();
            remaining -= length;
        }
    }

    private boolean spoolFull() {
        if (!fullWarned) {
            fullWarned = true;
            log.warning("Spool directory " + dir + " has insufficient capacity within its " + maxBytes + " byte limit");
        }
        return false;
    }

    /** Reads the oldest pending spool segment without removing it. Call {@link #ack(Batch)} after DB commit. */
    public Optional<Batch> peek() {
        if (!Files.isDirectory(dir)) return Optional.empty();
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith("spool-") && n.endsWith(".bin");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            log.log(Level.WARNING, "Cannot list spool directory " + dir, e);
            return Optional.empty();
        }
        for (Path file : files) {
            try {
                long bytes = Files.size(file);
                List<LogRecord> records = readFile(file);
                return Optional.of(new Batch(file, records, bytes, previousRun.contains(file)));
            } catch (CorruptSegment | EOFException | UTFDataFormatException e) {
                log.log(Level.WARNING, "Discarding corrupt spool file " + file.getFileName() + ": " + e.getMessage());
                deleteQuietly(file);
                previousRun.remove(file);
            } catch (IOException e) {
                log.log(Level.WARNING, "Cannot read spool file " + file.getFileName() + "; will retry", e);
                return Optional.empty();
            }
        }
        recount();
        return Optional.empty();
    }

    /** Deletes a replayed spool segment and updates counters. */
    public boolean ack(Batch batch) {
        try {
            Files.deleteIfExists(batch.file());
        } catch (IOException e) {
            log.log(Level.WARNING, "Cannot remove committed spool segment " + batch.file(), e);
            return false;
        }
        previousRun.remove(batch.file());
        pendingRecords.updateAndGet(v -> Math.max(0, v - batch.records().size()));
        pendingBytes.updateAndGet(v -> Math.max(0, v - batch.sizeBytes()));
        fullWarned = false;
        return true;
    }

    boolean hasPreviousRun() {
        return !previousRun.isEmpty();
    }

    private void scanExisting(boolean startup) {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> files = s.toList();
            previousRun.retainAll(files);
            for (Path p : files) {
                String name = p.getFileName().toString();
                if (name.endsWith(".tmp")) {
                    deleteQuietly(p);
                } else if (name.startsWith("spool-") && name.endsWith(".bin")) {
                    if (startup) previousRun.add(p);
                    rememberTimestamp(name);
                    try {
                        int count = readHeaderCount(p);
                        pendingBytes.addAndGet(Files.size(p));
                        pendingRecords.addAndGet(count);
                    } catch (CorruptSegment | EOFException e) {
                        log.log(Level.WARNING, "Discarding corrupt spool file " + name + ": " + e.getMessage());
                        deleteQuietly(p);
                        previousRun.remove(p);
                    } catch (IOException e) {
                        log.log(Level.WARNING, "Cannot scan spool file " + name + "; will retry", e);
                        pendingRecords.incrementAndGet();
                    }
                }
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "Cannot scan spool directory " + dir, e);
        }
    }

    private void rememberTimestamp(String name) {
        // The original and current formats both start with a fixed-width timestamp.
        if (name.length() < 20) return;
        try {
            lastTimestamp = Math.max(lastTimestamp, Long.parseLong(name.substring(6, 19)));
        } catch (NumberFormatException ignored) {
            // A valid segment from another version can still be replayed.
        }
    }

    private void recount() {
        pendingRecords.set(0);
        pendingBytes.set(0);
        scanExisting(false);
    }

    private static int readHeaderCount(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int magic = in.readInt();
            int version = in.readInt();
            int count = in.readInt();
            if (magic != MAGIC || count < 0) {
                throw new CorruptSegment("invalid spool header");
            }
            if (version != VERSION) throw new IOException("unsupported spool format " + version);
            return count;
        }
    }

    private static List<LogRecord> readFile(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int magic = in.readInt();
            int version = in.readInt();
            int count = in.readInt();
            if (magic != MAGIC || count < 0) {
                throw new CorruptSegment("invalid spool header");
            }
            if (version != VERSION) throw new IOException("unsupported spool format " + version);
            List<LogRecord> out = new ArrayList<>(Math.min(count, 1024));
            for (int i = 0; i < count; i++) out.add(readRecord(in));
            if (in.read() != -1) throw new CorruptSegment("trailing data in spool file");
            return out;
        }
    }

    private static final class CorruptSegment extends IOException {
        private static final long serialVersionUID = 1L;

        CorruptSegment(String message) {
            super(message);
        }
    }

    private static void writeRecord(DataOutputStream out, LogRecord record) throws IOException {
        switch (record) {
            case BlockRecord b -> {
                out.writeByte(TYPE_BLOCK);
                writeCommon(out, b);
                out.writeUTF(b.oldMaterial());
                out.writeUTF(b.oldData());
                out.writeUTF(b.newMaterial());
                out.writeUTF(b.newData());
                writeBytes(out, b.oldNbt());
            }
            case ContainerRecord c -> {
                out.writeByte(TYPE_CONTAINER);
                writeCommon(out, c);
                out.writeUTF(c.holderMaterial());
                out.writeUTF(c.material());
                out.writeInt(c.amount());
                writeBytes(out, c.itemData());
            }
            case SignRecord s -> {
                out.writeByte(TYPE_SIGN);
                writeCommon(out, s);
                out.writeInt(s.side());
                out.writeUTF(s.oldText());
                out.writeUTF(s.newText());
            }
            case ChatRecord ch -> {
                out.writeByte(TYPE_CHAT);
                writeCommon(out, ch);
                out.writeUTF(ch.message());
            }
            case CommandRecord cm -> {
                out.writeByte(TYPE_COMMAND);
                writeCommon(out, cm);
                out.writeUTF(cm.message());
            }
            case SessionRecord se -> {
                out.writeByte(TYPE_SESSION);
                writeCommon(out, se);
                writeNullable(out, se.ipHash());
                writeNullable(out, se.ip());
            }
            case InteractRecord in -> {
                out.writeByte(TYPE_INTERACT);
                writeCommon(out, in);
                out.writeUTF(in.material());
            }
            case ItemRecord it -> {
                out.writeByte(TYPE_ITEM);
                writeCommon(out, it);
                out.writeUTF(it.material());
                out.writeInt(it.amount());
                writeBytes(out, it.itemData());
            }
            case EntityRecord en -> {
                out.writeByte(TYPE_ENTITY);
                writeCommon(out, en);
                out.writeUTF(en.entityType());
                writeActor(out, en.victim());
                out.writeInt(en.cause());
                writeNullable(out, en.name());
                writeNullable(out, en.detail());
            }
        }
    }

    private static void writeCommon(DataOutputStream out, LogRecord r) throws IOException {
        out.writeInt(r.time());
        out.writeUTF(r.actor().ident());
        out.writeUTF(r.actor().name());
        out.writeBoolean(r.actor().player());
        out.writeInt(r.action().id());
        out.writeUTF(r.world());
        out.writeInt(r.x());
        out.writeInt(r.y());
        out.writeInt(r.z());
    }

    private static LogRecord readRecord(DataInputStream in) throws IOException {
        byte type = in.readByte();
        int time = in.readInt();
        String ident = in.readUTF();
        String name = in.readUTF();
        boolean player = in.readBoolean();
        Actor actor = new Actor(ident, name, player);
        int actionId = in.readInt();
        Action action = Action.byId(actionId)
                .orElseThrow(() -> new IOException("unknown action id " + actionId));
        String world = in.readUTF();
        int x = in.readInt();
        int y = in.readInt();
        int z = in.readInt();
        return switch (type) {
            case TYPE_BLOCK -> new BlockRecord(time, actor, action, world, x, y, z,
                    in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF(), readBytes(in));
            case TYPE_CONTAINER -> new ContainerRecord(time, actor, action, world, x, y, z,
                    in.readUTF(), in.readUTF(), in.readInt(), readBytes(in));
            case TYPE_SIGN -> new SignRecord(time, actor, action, world, x, y, z,
                    in.readInt(), in.readUTF(), in.readUTF());
            case TYPE_CHAT -> new ChatRecord(time, actor, world, x, y, z, in.readUTF());
            case TYPE_COMMAND -> new CommandRecord(time, actor, world, x, y, z, in.readUTF());
            case TYPE_SESSION -> new SessionRecord(time, actor, action, world, x, y, z,
                    readNullable(in), readNullable(in));
            case TYPE_INTERACT -> new InteractRecord(time, actor, action, world, x, y, z, in.readUTF());
            case TYPE_ITEM -> new ItemRecord(time, actor, action, world, x, y, z,
                    in.readUTF(), in.readInt(), readBytes(in));
            case TYPE_ENTITY -> new EntityRecord(time, actor, action, world, x, y, z,
                    in.readUTF(), readActor(in), in.readInt(), readNullable(in), readNullable(in));
            default -> throw new CorruptSegment("unknown record type " + type);
        };
    }

    private static void writeNullable(DataOutputStream out, @Nullable String s) throws IOException {
        if (s == null) {
            out.writeBoolean(false);
        } else {
            out.writeBoolean(true);
            out.writeUTF(s);
        }
    }

    private static @Nullable String readNullable(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static void writeActor(DataOutputStream out, @Nullable Actor a) throws IOException {
        if (a == null) {
            out.writeBoolean(false);
        } else {
            out.writeBoolean(true);
            out.writeUTF(a.ident());
            out.writeUTF(a.name());
            out.writeBoolean(a.player());
        }
    }

    private static @Nullable Actor readActor(DataInputStream in) throws IOException {
        if (!in.readBoolean()) return null;
        return new Actor(in.readUTF(), in.readUTF(), in.readBoolean());
    }

    private static void writeBytes(DataOutputStream out, byte @Nullable [] data) throws IOException {
        if (data == null) {
            out.writeInt(-1);
        } else {
            out.writeInt(data.length);
            out.write(data);
        }
    }

    private static byte @Nullable [] readBytes(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0) return null;
        byte[] data = in.readNBytes(len);
        if (data.length != len) throw new EOFException("truncated spool attachment");
        return data;
    }

    private static void moveAtomic(Path src, Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean deleteQuietly(Path file) {
        try {
            return Files.deleteIfExists(file);
        } catch (IOException ignored) {
            return false;
        }
    }
}
