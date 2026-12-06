package me.skerik.justlogs.api;

import java.sql.Connection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.command.LookupService;
import me.skerik.justlogs.listener.Containers;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.BlockRecord;
import me.skerik.justlogs.model.ContainerRecord;
import me.skerik.justlogs.model.LogEntry;
import me.skerik.justlogs.model.SessionEntry;
import me.skerik.justlogs.query.LogQuery;
import me.skerik.justlogs.query.Origin;
import me.skerik.justlogs.query.QueryParser;
import me.skerik.justlogs.query.QuerySyntaxException;
import me.skerik.justlogs.query.Radius;
import me.skerik.justlogs.storage.SqlFunction;
import me.skerik.justlogs.storage.QueryCompiler.Cursor;
import me.skerik.justlogs.util.Items;
import me.skerik.justlogs.util.Keys;
import org.bukkit.Location;
import org.bukkit.Bukkit;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;

/** Exposes the same database queries used by lookup and inspection. */
public final class HistoryService implements JustLogsAPI {
    private final Context ctx;

    public HistoryService(Context ctx) {
        this.ctx = ctx;
    }

    @Override
    public int apiVersion() {
        return 1;
    }

    @Override
    public boolean isEnabled() {
        return ctx.plugin.context() == ctx && ctx.plugin.isEnabled();
    }

    @Override
    public LogQuery parse(String query) throws QuerySyntaxException {
        return QueryParser.parse(query, System.currentTimeMillis() / 1000, LookupService::tag, 0);
    }

    @Override
    public LogQuery.Builder query() {
        return new LogQuery.Builder();
    }

    @Override
    public CompletableFuture<Page> lookup(LogQuery query, @Nullable String cursor, int limit) {
        if (limit < 1 || limit > 500) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Page size must be between 1 and 500"));
        }
        Cursor after = Cursor.decode(cursor);
        if (cursor != null && after == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid page cursor"));
        }
        return read(c -> {
            try {
                var page = ctx.compiler.lookup(c, query, Origin.NONE, after, limit);
                return new Page(page.rows().stream().map(HistoryService::hideNetworkAddress).toList(),
                        page.next() == null ? null : page.next().encode());
            } catch (QuerySyntaxException e) {
                throw new CompletionException(e);
            }
        });
    }

    @Override
    public CompletableFuture<List<LogEntry>> blockHistory(Location location, int limit) {
        if (!location.isWorldLoaded()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Location has no loaded world"));
        }
        try {
            var query = query().world(location.getWorld().getName()).radius(Radius.cube(0))
                    .at(location.getBlockX(), location.getBlockY(), location.getBlockZ()).build();
            return lookup(query, null, limit).thenApply(Page::rows);
        } catch (QuerySyntaxException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public CompletableFuture<Long> count(LogQuery query) {
        return read(c -> {
            try {
                return (long) ctx.compiler.count(c, query, Origin.NONE, ctx.settings().lookup().countCap());
            } catch (QuerySyntaxException e) {
                throw new CompletionException(e);
            }
        });
    }

    @Override
    public void logBlockChange(String source, Location location, BlockData before, BlockData after) {
        if (!isEnabled() || !location.isWorldLoaded() || before.equals(after)) return;
        String world = location.getWorld().getName();
        if (!ctx.settings().logging().worldLogged(world)) return;
        Action action = after.getMaterial().isAir() ? Action.BREAK : Action.PLACE;
        ctx.queue.offer(new BlockRecord(now(), Actor.source(source), action, world, location.getBlockX(),
                location.getBlockY(), location.getBlockZ(), Keys.material(before.getMaterial()), Keys.state(before),
                Keys.material(after.getMaterial()), Keys.state(after)));
    }

    @Override
    public void logContainer(String source, Location location, ItemStack item, boolean deposit) {
        if (!isEnabled() || !location.isWorldLoaded() || item.getType().isAir() || item.getAmount() < 1) return;
        if (!Bukkit.isOwnedByCurrentRegion(location)) throw new IllegalStateException("Container is in another region");
        String world = location.getWorld().getName();
        if (!ctx.settings().logging().worldLogged(world)) return;
        var block = Containers.normalize(location.getBlock());
        ctx.queue.offer(new ContainerRecord(now(), Actor.source(source), deposit ? Action.DEPOSIT : Action.WITHDRAW, world,
                block.getX(), block.getY(), block.getZ(), Keys.material(block.getType()),
                Keys.material(item.getType()), item.getAmount(), Items.dataOf(item.asOne())));
    }

    private static int now() {
        return (int) (System.currentTimeMillis() / 1000);
    }

    private <T> CompletableFuture<T> read(SqlFunction<Connection, T> operation) {
        if (!isEnabled()) {
            return CompletableFuture.failedFuture(new IllegalStateException("JustLogs is not available"));
        }
        return ctx.writer.flushAll().thenCompose(ignored -> ctx.db.supply(operation));
    }

    private static LogEntry hideNetworkAddress(LogEntry entry) {
        if (entry instanceof SessionEntry s) {
            return new SessionEntry(s.id(), s.time(), s.user(), s.userIsPlayer(), s.action(), s.world(), s.x(),
                    s.y(), s.z(), null, null);
        }
        return entry;
    }
}
