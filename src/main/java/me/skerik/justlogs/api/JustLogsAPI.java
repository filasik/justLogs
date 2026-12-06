package me.skerik.justlogs.api;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import me.skerik.justlogs.model.LogEntry;
import me.skerik.justlogs.query.LogQuery;
import me.skerik.justlogs.query.QuerySyntaxException;
import org.bukkit.Location;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;

/** History queries for installed plugins. Load this service from Bukkit's ServicesManager after JustLogs is ready. */
public interface JustLogsAPI {
    record Page(List<LogEntry> rows, @Nullable String nextCursor) {
        public Page {
            rows = List.copyOf(rows);
        }
    }

    int apiVersion();

    boolean isEnabled();

    LogQuery parse(String query) throws QuerySyntaxException;

    LogQuery.Builder query();

    CompletableFuture<Page> lookup(LogQuery query, @Nullable String cursor, int limit);

    CompletableFuture<List<LogEntry>> blockHistory(Location location, int limit);

    CompletableFuture<Long> count(LogQuery query);

    /** Enqueues a custom block change. The source is a stable name beginning with {@code #}. */
    void logBlockChange(String source, Location location, BlockData before, BlockData after);

    /** Enqueues an item transfer. Call on the region owning the holder. */
    void logContainer(String source, Location location, ItemStack item, boolean deposit);
}
