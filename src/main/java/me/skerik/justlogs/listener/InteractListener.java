package me.skerik.justlogs.listener;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.InteractRecord;
import me.skerik.justlogs.util.Keys;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.data.type.Bell;
import org.bukkit.block.data.type.NoteBlock;
import org.bukkit.block.data.type.Switch;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/**
 * Logs player interactions with doors, buttons, levers, pressure plates, note blocks and bells, debounced per
 * player and block position so holding right-click or standing on a plate does not flood the database.
 */
public final class InteractListener implements Listener {

    private static final long DEBOUNCE_NANOS = TimeUnit.SECONDS.toNanos(1);

    private record Key(UUID player, String world, int x, int y, int z) {
    }

    private record Seen(long nanos) {
    }

    private final Context ctx;
    private final Map<Key, Seen> recent = new ConcurrentHashMap<>();
    private final AtomicLong lastCleanup = new AtomicLong(System.nanoTime());

    public InteractListener(Context ctx) {
        this.ctx = ctx;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (!ctx.settings().logging().interactions()) return;
        if (event.useInteractedBlock() == Event.Result.DENY) return;
        Block block = event.getClickedBlock();
        if (block == null) return;
        boolean tracked = switch (event.getAction()) {
            case RIGHT_CLICK_BLOCK -> isInteractive(block.getBlockData());
            case PHYSICAL -> Tag.PRESSURE_PLATES.isTagged(block.getType());
            default -> false;
        };
        if (tracked) record(event.getPlayer(), block, Action.CLICK);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!ctx.settings().logging().interactions() || !(event.getPlayer() instanceof Player player)) return;
        Block block = Containers.blockOf(event.getInventory());
        if (block != null) record(player, block, Action.CONTAINER_OPEN);
    }

    private void record(Player player, Block block, Action action) {
        if (ctx.inspector.isInspecting(player.getUniqueId())) return;
        String world = block.getWorld().getName();
        if (!ctx.settings().logging().worldLogged(world)) return;

        long now = System.nanoTime();
        long previousCleanup = lastCleanup.get();
        if (now - previousCleanup >= DEBOUNCE_NANOS && lastCleanup.compareAndSet(previousCleanup, now)) {
            recent.forEach((key, previous) -> {
                if (now - previous.nanos() >= DEBOUNCE_NANOS) recent.remove(key, previous);
            });
        }
        Key key = new Key(player.getUniqueId(), world, block.getX(), block.getY(), block.getZ());
        Seen seen = new Seen(now);
        Seen latest = recent.compute(key, (ignored, previous) ->
                previous == null || now - previous.nanos() >= DEBOUNCE_NANOS ? seen : previous);
        if (latest != seen) return;

        ctx.queue.offer(new InteractRecord((int) (System.currentTimeMillis() / 1000),
                Actor.player(player.getUniqueId(), player.getName()), action, world,
                block.getX(), block.getY(), block.getZ(), Keys.material(block.getType())));
    }

    private static boolean isInteractive(BlockData data) {
        return data instanceof Openable || data instanceof Switch || data instanceof Powerable
                || data instanceof NoteBlock || data instanceof Bell;
    }
}
