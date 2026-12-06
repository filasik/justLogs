package me.skerik.justlogs.listener;

import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.ItemRecord;
import me.skerik.justlogs.util.Items;
import me.skerik.justlogs.util.Keys;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;

/** Item moves in direct-use block holders, frames, and armor stand equipment slots. */
public final class HolderListener implements Listener {

    private record BlockAttempt(Actor actor, Material holder, ItemStack[] before) {
    }

    private record StandSlot(UUID entity, EquipmentSlot slot) {
    }

    private final Context ctx;
    private final ContainerListener containers;
    private final Map<Location, BlockAttempt> blockAttempts = new ConcurrentHashMap<>();
    private final Map<StandSlot, Runnable> standAttempts = new ConcurrentHashMap<>();

    public HolderListener(Context ctx, ContainerListener containers) {
        this.ctx = ctx;
        this.containers = containers;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFrameChange(PlayerItemFrameChangeEvent event) {
        var frame = event.getItemFrame();
        if (!Bukkit.isOwnedByCurrentRegion(frame)) return;
        Location location = frame.getLocation();
        if (!enabled(location)) return;
        switch (event.getAction()) {
            case PLACE -> recordFrame(event, Action.FRAME_PUT, location, event.getItemStack());
            case REMOVE -> recordFrame(event, Action.FRAME_TAKE, location, frame.getItem());
            case ROTATE -> { }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStandChange(PlayerArmorStandManipulateEvent event) {
        var stand = event.getRightClicked();
        if (!Bukkit.isOwnedByCurrentRegion(stand)) return;
        Location location = stand.getLocation();
        if (!enabled(location)) return;
        EquipmentSlot slot = event.getSlot();
        StandSlot key = new StandSlot(stand.getUniqueId(), slot);
        Runnable previous = standAttempts.remove(key);
        if (previous != null) previous.run();

        ItemStack before = stand.getItem(slot).clone();
        Actor actor = actor(event.getPlayer());
        Runnable attempt = () -> {
            ItemStack after = stand.getItem(slot);
            if (before.equals(after)) return;
            record(actor, Action.STAND_TAKE, location, before);
            record(actor, Action.STAND_PUT, location, after);
        };
        standAttempts.put(key, attempt);
        ctx.scheduler.runForEntity(stand, () -> {
            if (standAttempts.remove(key, attempt)) attempt.run();
        }, () -> standAttempts.remove(key, attempt));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBlockUse(PlayerInteractEvent event) {
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK
                || event.useInteractedBlock() == Event.Result.DENY) return;
        Block block = event.getClickedBlock();
        if (block != null) track(event.getPlayer(), block);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLecternTake(PlayerTakeLecternBookEvent event) {
        track(event.getPlayer(), event.getLectern().getBlock());
    }

    private void track(Player player, Block block) {
        if (!Bukkit.isOwnedByCurrentRegion(block) || !Containers.isDirectHolder(block.getType())) return;
        Location location = block.getLocation();
        if (!enabled(location)) return;
        Inventory inventory = Containers.inventory(block);
        if (inventory == null) return;
        BlockAttempt previous = blockAttempts.remove(location);
        if (previous != null) finish(block, previous, inventory);
        BlockAttempt attempt = new BlockAttempt(actor(player), block.getType(), ContainerListener.copy(inventory.getContents()));
        blockAttempts.put(location, attempt);
        ctx.scheduler.runAtRegion(block.getWorld(), block.getX() >> 4, block.getZ() >> 4, () -> {
            if (!blockAttempts.remove(location, attempt) || !block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) return;
            Inventory current = Containers.inventory(block);
            if (current != null) finish(block, attempt, current);
        });
    }

    private void finish(Block block, BlockAttempt attempt, Inventory inventory) {
        if (block.getType() == attempt.holder()) {
            containers.recordChanges(attempt.actor(), block, attempt.before(), inventory.getContents());
        }
    }

    /** Settles a pending player interaction on this direct block holder before automation changes its inventory. */
    void finishPending(Block block) {
        if (blockAttempts.isEmpty() || !Containers.isDirectHolder(block.getType())
                || !Bukkit.isOwnedByCurrentRegion(block)) return;
        BlockAttempt attempt = blockAttempts.remove(block.getLocation());
        if (attempt == null) return;
        Inventory inventory = Containers.inventory(block);
        if (inventory != null) finish(block, attempt, inventory);
    }

    private boolean enabled(Location location) {
        var logging = ctx.settings().logging();
        return logging.containers() && logging.worldLogged(location.getWorld().getName());
    }

    private static Actor actor(Player player) {
        return Actor.player(player.getUniqueId(), player.getName());
    }

    private void recordFrame(PlayerItemFrameChangeEvent event, Action action, Location location, @Nullable ItemStack item) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) return;
        record(actor(event.getPlayer()), action, location, item.asOne());
    }

    private void record(Actor actor, Action action, Location location, ItemStack item) {
        if (item.getType().isAir() || item.getAmount() <= 0) return;
        ctx.queue.offer(new ItemRecord((int) (System.currentTimeMillis() / 1000), actor, action, location.getWorld().getName(),
                location.getBlockX(), location.getBlockY(), location.getBlockZ(), Keys.material(item.getType()),
                item.getAmount(), Items.dataOf(item)));
    }
}
