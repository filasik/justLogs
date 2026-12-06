package me.skerik.justlogs.listener;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.ContainerRecord;
import me.skerik.justlogs.util.Items;
import me.skerik.justlogs.util.Keys;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.Hopper;
import org.bukkit.entity.Entity;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.HopperInventorySearchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.jspecify.annotations.Nullable;

/** Opt-in accounting for inventory moves and item pickup by hoppers. */
public final class HopperListener implements Listener {

    private record BlockKey(UUID world, int x, int y, int z) {
    }

    private record Endpoint(Inventory inventory, Location location, String material, Object key,
                            @Nullable Block block, @Nullable Entity entity) {
    }

    private record Move(Endpoint destination, @Nullable Endpoint source, ItemStack item, int before, int time) {
    }

    private final Context ctx;
    private final ContainerListener players;
    private final HolderListener holders;
    private final Map<Object, Move> pending = new ConcurrentHashMap<>();
    private boolean registered;

    public HopperListener(Context ctx, ContainerListener players, HolderListener holders) {
        this.ctx = ctx;
        this.players = players;
        this.holders = holders;
    }

    /** Called on the global scheduler at startup and after reload. */
    public void refreshRegistration() {
        boolean enabled = ctx.settings().logging().hoppers();
        if (enabled == registered) return;
        if (enabled) ctx.plugin.getServer().getPluginManager().registerEvents(this, ctx.plugin);
        else HandlerList.unregisterAll(this);
        registered = enabled;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent event) {
        if (!ctx.settings().logging().hoppers() || event.getInitiator().getType() != InventoryType.HOPPER) return;
        observe(event.getDestination(), endpoint(event.getSource()), event.getItem());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(InventoryPickupItemEvent event) {
        if (!ctx.settings().logging().hoppers() || !Bukkit.isOwnedByCurrentRegion(event.getItem())) return;
        observe(event.getInventory(), null, event.getItem().getItemStack());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSearch(HopperInventorySearchEvent event) {
        if (!ctx.settings().logging().hoppers()) return;
        // This fires before the server temporarily changes a source stack in InventoryMoveItemEvent.
        if (Bukkit.isOwnedByCurrentRegion(event.getBlock()) && event.getBlock().getState(false) instanceof Hopper hopper) {
            settleBefore(hopper.getInventory());
        }
        Inventory found = event.getInventory();
        if (found != null) settleBefore(found);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void beforeClick(InventoryClickEvent event) {
        if (!pending.isEmpty()) settleBefore(event.getView().getTopInventory());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void beforeDrag(InventoryDragEvent event) {
        if (!pending.isEmpty()) settleBefore(event.getView().getTopInventory());
    }

    private void settleBefore(Inventory inventory) {
        Endpoint target = endpoint(inventory);
        if (target != null) settleEndpoint(target);
    }

    private void settleEndpoint(Endpoint target) {
        Move previous = pending.get(target.key());
        if (previous != null) settle(previous);
        players.finishPending(target.inventory());
        if (target.block() != null) holders.finishPending(target.block());
    }

    private void observe(Inventory inventory, @Nullable Endpoint source, ItemStack item) {
        if (item.getType().isAir() || item.getAmount() <= 0) return;
        Endpoint target = endpoint(inventory);
        if (target == null || (source != null && source.key().equals(target.key()))) return;
        if (!logged(target) && (source == null || !logged(source))) return;
        settleEndpoint(target);
        if (source != null) settleEndpoint(source);

        ItemStack snapshot = item.clone();
        Move move = new Move(target, source, snapshot, count(inventory, snapshot),
                (int) (System.currentTimeMillis() / 1000));
        pending.put(target.key(), move);
        if (target.entity() != null) {
            ctx.scheduler.runForEntity(target.entity(), () -> settle(move), () -> pending.remove(target.key(), move));
        } else {
            Location loc = target.location();
            ctx.scheduler.runAtRegion(loc.getWorld(), loc.getBlockX() >> 4, loc.getBlockZ() >> 4, () -> settle(move));
        }
    }

    private void settle(Move move) {
        Endpoint target = move.destination();
        if (!pending.remove(target.key(), move)) return;
        // Accepted attempts may still move zero items or only part of the stack.
        int moved = Math.min(move.item().getAmount(), count(target.inventory(), move.item()) - move.before());
        if (moved <= 0) return;
        byte[] data = Items.dataOf(move.item());
        if (logged(target)) record(move, target, Action.DEPOSIT, moved, data);
        Endpoint source = move.source();
        if (source != null && logged(source)) record(move, source, Action.WITHDRAW, moved, data);
    }

    private boolean logged(Endpoint endpoint) {
        return ctx.settings().logging().worldLogged(endpoint.location().getWorld().getName());
    }

    private void record(Move move, Endpoint holder, Action action, int amount, byte @Nullable [] data) {
        Location loc = holder.location();
        ctx.queue.offer(new ContainerRecord(move.time(), Actor.HOPPER, action, loc.getWorld().getName(),
                loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), holder.material(),
                Keys.material(move.item().getType()), amount, data));
    }

    private static int count(Inventory inventory, ItemStack item) {
        int count = 0;
        for (ItemStack slot : inventory.getContents()) {
            if (slot != null && slot.isSimilar(item)) count += slot.getAmount();
        }
        return count;
    }

    private static @Nullable Endpoint endpoint(Inventory inventory) {
        Block block = Containers.blockOf(inventory);
        if (block != null && Bukkit.isOwnedByCurrentRegion(block)) {
            Location loc = block.getLocation();
            return new Endpoint(inventory, loc, Keys.material(block.getType()),
                    new BlockKey(loc.getWorld().getUID(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()), block, null);
        }
        if (inventory.getHolder(false) instanceof HopperMinecart cart && Bukkit.isOwnedByCurrentRegion(cart)) {
            return new Endpoint(inventory, cart.getLocation(), Keys.entity(cart.getType()), cart.getUniqueId(), null, cart);
        }
        return null;
    }
}
