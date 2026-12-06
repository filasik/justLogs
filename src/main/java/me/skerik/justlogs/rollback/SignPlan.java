package me.skerik.justlogs.rollback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import me.skerik.justlogs.Scheduler;
import me.skerik.justlogs.model.Category;
import me.skerik.justlogs.model.SignEntry;
import net.kyori.adventure.text.Component;
import org.bukkit.World;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;

/** A text change per sign side, grouped by chunk for region-safe application. */
final class SignPlan implements Plan {
    private record Position(String world, int x, int y, int z, int side) {
    }

    private record Chunk(String world, int x, int z) {
    }

    private record Change(Position position, String text, List<Long> rowIds) {
        boolean apply(World world) {
            int y = position.y();
            if (y < world.getMinHeight() || y >= world.getMaxHeight()) return false;
            if (!(world.getBlockAt(position.x(), y, position.z()).getState() instanceof Sign sign)) return false;
            var side = sign.getSide(position.side() == 1 ? Side.BACK : Side.FRONT);
            String[] lines = text.split("\\n", 4);
            for (int i = 0; i < 4; i++) {
                side.line(i, i < lines.length ? Component.text(lines[i]) : Component.empty());
            }
            return sign.update(false, false);
        }
    }

    private final Map<Chunk, List<Change>> byChunk;
    private final List<Long> rowIds;
    private final int sides;

    private SignPlan(Map<Chunk, List<Change>> byChunk, List<Long> rowIds, int sides) {
        this.byChunk = byChunk;
        this.rowIds = List.copyOf(rowIds);
        this.sides = sides;
    }

    static SignPlan build(List<SignEntry> rows, boolean restore) {
        Map<Position, String> text = new LinkedHashMap<>();
        Map<Position, List<Long>> positionIds = new LinkedHashMap<>();
        List<Long> ids = new ArrayList<>(rows.size());
        for (SignEntry row : rows) {
            ids.add(row.id());
            Position pos = new Position(row.world(), row.x(), row.y(), row.z(), row.side());
            positionIds.computeIfAbsent(pos, key -> new ArrayList<>()).add(row.id());
            if (restore) text.put(pos, row.newText());
            else text.putIfAbsent(pos, row.oldText());
        }
        Map<Chunk, List<Change>> byChunk = new LinkedHashMap<>();
        text.forEach((pos, value) -> byChunk
                .computeIfAbsent(new Chunk(pos.world(), pos.x() >> 4, pos.z() >> 4), key -> new ArrayList<>())
                .add(new Change(pos, value, positionIds.get(pos))));
        return new SignPlan(byChunk, ids, text.size());
    }

    @Override
    public int blocks() {
        return sides;
    }

    @Override
    public int chunkCount() {
        return byChunk.size();
    }

    @Override
    public List<Long> rowIds() {
        return rowIds;
    }

    @Override
    public Category category() {
        return Category.SIGN;
    }

    @Override
    public CompletableFuture<ApplyResult> apply(Scheduler scheduler, int msPerTick) {
        List<Long> applied = Collections.synchronizedList(new ArrayList<>());
        List<ChunkRunner.Job> jobs = new ArrayList<>(byChunk.size());
        byChunk.forEach((chunk, changes) -> jobs.add(new ChunkRunner.Job(chunk.world(), chunk.x(), chunk.z(), changes.size(),
                (world, changed, skipped) -> {
                    for (Change change : changes) {
                        if (change.apply(world)) {
                            changed.incrementAndGet();
                            applied.addAll(change.rowIds());
                        } else {
                            skipped.incrementAndGet();
                        }
                    }
                })));
        return ChunkRunner.run(scheduler, msPerTick, jobs)
                .thenApply(result -> {
                    synchronized (applied) {
                        return new ApplyResult(result.changed(), result.skipped(), result.chunks(), List.copyOf(applied));
                    }
                });
    }
}
