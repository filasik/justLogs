package me.skerik.justlogs.command;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.config.Messages;
import me.skerik.justlogs.model.BlockEntry;
import me.skerik.justlogs.model.Category;
import me.skerik.justlogs.query.LogQuery;
import me.skerik.justlogs.query.Origin;
import me.skerik.justlogs.query.QueryParser;
import me.skerik.justlogs.query.QuerySyntaxException;
import me.skerik.justlogs.query.Radius;
import me.skerik.justlogs.storage.QueryCompiler;
import me.skerik.justlogs.util.Keys;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jspecify.annotations.Nullable;

/**
 * Runs lookups for commands and the inspector: parse, check scope and permissions, wait until the writer has caught
 * up, query on the database executor, and send the page back on the sender's own thread.
 */
public final class LookupService {

    private record Outcome(QueryCompiler.@Nullable Page page, int total, Map<Category, Integer> counts,
                           @Nullable QuerySyntaxException error) {
        Outcome(QueryCompiler.@Nullable Page page, int total, @Nullable QuerySyntaxException error) {
            this(page, total, Map.of(), error);
        }
    }

    private final Context ctx;

    public LookupService(Context ctx) {
        this.ctx = ctx;
    }

    // ── entry points ───────────────────────────────────────────────────────────────

    /** {@code /jo lookup <parameters>} (also used by {@code near}). Must be called on the sender's thread. */
    public void lookup(CommandSender sender, String raw) {
        Messages m = ctx.messages();
        Origin origin = origin(sender);
        LogQuery query;
        try {
            query = prepare(sender, raw, origin);
        } catch (QuerySyntaxException e) {
            sender.sendMessage(m.get("query.error." + e.code(), Messages.text("arg", e.arg())));
            return;
        }
        sender.sendMessage(m.get("lookup.searching"));
        run(sender, query, origin, false, "", 0, 0, 0);
    }

    /** Inspector click: the whole history of one block position, newest first. */
    public void inspect(Player player, String world, int x, int y, int z) {
        LogQuery query = new LogQuery(List.of(), false, 0, 0, null, Radius.cube(0), Set.of(), List.of(), List.of(), false,
                world, new int[] {x, y, z}, Set.of());
        if (allowed(player, query, true)) run(player, query, Origin.NONE, true, world, x, y, z);
    }

    /** Inspector click on a container: who put what in and took what out. */
    public void inspectContainer(Player player, String world, int x, int y, int z) {
        if (!player.hasPermission("justlogs.lookup.container")) {
            player.sendMessage(ctx.messages().get("error.no-permission"));
            return;
        }
        LogQuery query = new LogQuery(List.of(), false, 0, 0, null, Radius.cube(0),
                Set.of(me.skerik.justlogs.model.Action.DEPOSIT, me.skerik.justlogs.model.Action.WITHDRAW), List.of("container"),
                List.of(), false, world, new int[] {x, y, z}, Set.of());
        if (allowed(player, query, true)) run(player, query, Origin.NONE, true, world, x, y, z);
    }

    /** Inspector click on a sign: text history from both sides. */
    public void inspectSign(Player player, String world, int x, int y, int z) {
        LogQuery query = new LogQuery(List.of(), false, 0, 0, null, Radius.cube(0),
                Set.of(me.skerik.justlogs.model.Action.SIGN_PLACE, me.skerik.justlogs.model.Action.SIGN_EDIT,
                        me.skerik.justlogs.model.Action.SIGN_BREAK), List.of("sign"), List.of(), false,
                world, new int[] {x, y, z}, Set.of());
        if (allowed(player, query, true)) run(player, query, Origin.NONE, true, world, x, y, z);
    }

    /** Inspect changes to the contents of an item frame or armor stand at this position. */
    public void inspectHolder(Player player, String world, int x, int y, int z, boolean frame) {
        var put = frame ? me.skerik.justlogs.model.Action.FRAME_PUT : me.skerik.justlogs.model.Action.STAND_PUT;
        var take = frame ? me.skerik.justlogs.model.Action.FRAME_TAKE : me.skerik.justlogs.model.Action.STAND_TAKE;
        LogQuery query = new LogQuery(List.of(), false, 0, 0, null, Radius.cube(0), Set.of(put, take),
                List.of(put.key(), take.key()), List.of(), false, world, new int[] {x, y, z}, Set.of());
        if (allowed(player, query, true)) run(player, query, Origin.NONE, true, world, x, y, z);
    }

    /** {@code /jo page n}: continues the sender's last result. */
    public void page(CommandSender sender, int page) {
        Messages m = ctx.messages();
        long ttl = ctx.settings().lookup().resultTtlSeconds() * 1000L;
        ResultCache.Entry entry = ctx.results.get(key(sender), ttl);
        if (entry == null) {
            sender.sendMessage(m.get("lookup.page-expired"));
            return;
        }
        if (!allowed(sender, entry.query(), entry.spot())) return;
        if (page < 1 || (!entry.capped() && page > entry.pages())) {
            sender.sendMessage(m.get("lookup.page-range", Messages.text("pages", String.valueOf(entry.pages()))));
            return;
        }
        String cursorText = page == 1 ? null : entry.cursors().get(page);
        if (page > 1 && cursorText == null) {
            sender.sendMessage(m.get("lookup.page-unknown", Messages.text("page", String.valueOf(page))));
            return;
        }
        QueryCompiler.Cursor cursor = QueryCompiler.Cursor.decode(cursorText);
        ctx.writer.flushAll()
                .thenCompose(v -> ctx.db.supply(c -> {
                    try {
                        return new Outcome(ctx.compiler.lookup(c, entry.query(), entry.origin(), cursor, entry.pageSize()), entry.total(), null);
                    } catch (QuerySyntaxException e) {
                        return new Outcome(null, 0, e);
                    }
                }))
                .whenComplete((outcome, error) -> {
                    if (error != null || outcome == null || outcome.page() == null) {
                        failed(sender, error, outcome);
                        return;
                    }
                    QueryCompiler.Page result = outcome.page();
                    if (result.next() != null) entry.cursors().put(page + 1, result.next().encode());
                    sendPage(sender, entry, result, page);
                });
    }

    // ── internals ──────────────────────────────────────────────────────────────────

    private LogQuery prepare(CommandSender sender, String raw, Origin origin) throws QuerySyntaxException {
        Settings lookupSettings = new Settings(ctx);
        LogQuery q = QueryParser.parse(raw, nowSec(), LookupService::tag, lookupSettings.defaultTime());
        boolean unscoped = q.radius().kind() == Radius.Kind.NONE && q.users().isEmpty() && q.materials().isEmpty()
                && q.entities().isEmpty() && q.keyword() == null && q.world() == null && q.at() == null;
        if (unscoped) {
            if (!(sender instanceof Player)) throw new QuerySyntaxException("need-scope", q.canonical());
            q = q.withRadius(Radius.cube(lookupSettings.defaultRadius()));
        }
        checkPermissions(sender, q, lookupSettings.maxRadius());
        if (q.radius().kind() == Radius.Kind.CUBE && q.at() == null && !origin.hasWorld()) {
            throw new QuerySyntaxException("need-position", q.canonical());
        }
        return q;
    }

    private static void checkPermissions(CommandSender sender, LogQuery q, int maxRadius) throws QuerySyntaxException {
        for (me.skerik.justlogs.model.Category cat : QueryCompiler.categoriesOf(q)) {
            switch (cat) {
                case CONTAINER -> {
                    if (!sender.hasPermission("justlogs.lookup.container")) {
                        throw new QuerySyntaxException("no-container", q.canonical());
                    }
                }
                case CHAT, COMMAND, SESSION, ENTITY, ITEM, INTERACT -> {
                    String perm = "justlogs.lookup." + cat.table();
                    if (!sender.hasPermission(perm)) {
                        throw new QuerySyntaxException("no-category", cat.table());
                    }
                }
                case BLOCK, SIGN -> {
                }
            }
        }
        boolean global = sender.hasPermission("justlogs.lookup.global");
        if (q.radius().kind() == Radius.Kind.GLOBAL && !global) throw new QuerySyntaxException("no-global", q.canonical());
        if (q.radius().kind() == Radius.Kind.CUBE && q.radius().size() > maxRadius && !global) {
            throw new QuerySyntaxException("radius-too-large", String.valueOf(maxRadius));
        }
    }

    private boolean allowed(CommandSender sender, LogQuery query, boolean spot) {
        Messages m = ctx.messages();
        if (!sender.hasPermission(spot ? "justlogs.inspect" : "justlogs.lookup")) {
            sender.sendMessage(m.get("error.no-permission"));
            return false;
        }
        try {
            checkPermissions(sender, query, ctx.settings().lookup().maxRadius());
            return true;
        } catch (QuerySyntaxException e) {
            sender.sendMessage(m.get("query.error." + e.code(), Messages.text("arg", e.arg())));
            return false;
        }
    }

    /** Tiny view of the lookup settings, read once per command. */
    private record Settings(long defaultTime, int defaultRadius, int maxRadius) {
        Settings(Context ctx) {
            this(ctx.settings().lookup().defaultTimeSeconds(), ctx.settings().lookup().defaultRadius(),
                    ctx.settings().lookup().maxRadius());
        }
    }

    private void run(CommandSender sender, LogQuery query, Origin origin, boolean spot, String world, int x, int y, int z) {
        int pageSize = ctx.settings().lookup().pageSize();
        int cap = ctx.settings().lookup().countCap();
        boolean countOnly = query.has(LogQuery.Flag.COUNT);
        ctx.writer.flushAll()
                .thenCompose(v -> ctx.db.supply(c -> {
                    try {
                        if (countOnly) {
                            var counts = ctx.compiler.countsByCategory(c, query, origin, cap);
                            int total = (int) Math.min(cap, counts.values().stream().mapToLong(Integer::longValue).sum());
                            return new Outcome(new QueryCompiler.Page(List.of(), null), total, counts, null);
                        }
                        int total = ctx.compiler.count(c, query, origin, cap);
                        if (total == 0) return new Outcome(new QueryCompiler.Page(List.of(), null), total, Map.of(), null);
                        return new Outcome(ctx.compiler.lookup(c, query, origin, null, pageSize), total, Map.of(), null);
                    } catch (QuerySyntaxException e) {
                        return new Outcome(null, 0, Map.of(), e);
                    }
                }))
                .whenComplete((outcome, error) -> {
                    if (error != null || outcome == null || outcome.page() == null) {
                        failed(sender, error, outcome);
                        return;
                    }
                    Messages m = ctx.messages();
                    QueryCompiler.Page page = outcome.page();
                    if (countOnly) {
                        var lines = new java.util.ArrayList<Component>();
                        lines.add(m.get("lookup.count", Messages.text("count", countLabel(outcome.total(), cap)),
                                Messages.text("query", query.canonical())));
                        if (outcome.counts().size() > 1) {
                            outcome.counts().forEach((category, count) -> lines.add(m.get("lookup.count-category",
                                    Messages.text("category", m.raw("category." + category.table())),
                                    Messages.text("count", countLabel(count, cap)))));
                        }
                        sendResult(sender, query, spot, lines.toArray(Component[]::new));
                        return;
                    }
                    if (page.rows().isEmpty()) {
                        sendResult(sender, query, spot, spot
                                ? m.get("lookup.none-spot", Messages.text("x", String.valueOf(x)), Messages.text("y", String.valueOf(y)),
                                        Messages.text("z", String.valueOf(z)))
                                : m.get("lookup.none", Messages.text("query", query.canonical())));
                        return;
                    }
                    ResultCache.Entry entry = new ResultCache.Entry(query, origin, outcome.total(), outcome.total() >= cap, pageSize,
                            spot, world, x, y, z, new ConcurrentHashMap<>(), System.currentTimeMillis());
                    if (page.next() != null) entry.cursors().put(2, page.next().encode());
                    ctx.results.put(key(sender), entry);
                    sendPage(sender, entry, page, 1);
                });
    }

    private void failed(CommandSender sender, @Nullable Throwable error, @Nullable Outcome outcome) {
        Messages m = ctx.messages();
        if (outcome != null && outcome.error() != null) {
            send(sender, List.of(m.get("query.error." + outcome.error().code(), Messages.text("arg", outcome.error().arg()))));
            return;
        }
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof IllegalStateException) {
            send(sender, List.of(m.get("error.shutting-down")));
            return;
        }
        ctx.log.log(Level.WARNING, "Lookup failed", cause);
        send(sender, List.of(m.get("error.generic")));
    }

    /** Delivers on the thread that owns the recipient (Folia safe). */
    private void send(CommandSender sender, List<Component> lines) {
        runForSender(sender, () -> lines.forEach(sender::sendMessage));
    }

    private static String countLabel(int count, int cap) {
        return count + (count >= cap ? "+" : "");
    }

    private void sendResult(CommandSender sender, LogQuery query, boolean spot, Component... messages) {
        runForSender(sender, () -> {
            if (allowed(sender, query, spot)) {
                for (Component message : messages) sender.sendMessage(message);
            }
        });
    }

    private void sendPage(CommandSender sender, ResultCache.Entry entry, QueryCompiler.Page result, int page) {
        runForSender(sender, () -> {
            if (!allowed(sender, entry.query(), entry.spot())) return;
            boolean showIp = ctx.settings().logging().logRawIp() && sender.hasPermission("justlogs.lookup.ip");
            LookupRenderer.page(ctx.messages(), entry, result.rows(), page, result.next() != null, nowSec(),
                    entry.query().has(LogQuery.Flag.VERBOSE), showIp).forEach(sender::sendMessage);
        });
    }

    private void runForSender(CommandSender sender, Runnable task) {
        if (sender instanceof Player p) ctx.scheduler.runForEntity(p, task, null);
        else ctx.scheduler.runGlobal(task);
    }

    public static Origin origin(CommandSender sender) {
        if (sender instanceof Player p) {
            org.bukkit.Location l = p.getLocation();
            return new Origin(l.getWorld().getName(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
        }
        return Origin.NONE;
    }

    public static UUID key(CommandSender sender) {
        return sender instanceof Player p ? p.getUniqueId() : ResultCache.CONSOLE;
    }

    private static long nowSec() {
        return System.currentTimeMillis() / 1000;
    }

    /** {@code b:#tag}: block tags first, then item tags. Material keys of the members. */
    public static Optional<Set<String>> tag(String name) {
        NamespacedKey key;
        try {
            key = NamespacedKey.minecraft(name);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_BLOCKS, key, Material.class);
        if (tag == null) tag = Bukkit.getTag(Tag.REGISTRY_ITEMS, key, Material.class);
        if (tag == null) return Optional.empty();
        Set<String> keys = new java.util.LinkedHashSet<>();
        for (Material m : tag.getValues()) keys.add(Keys.material(m));
        return Optional.of(keys);
    }
}
