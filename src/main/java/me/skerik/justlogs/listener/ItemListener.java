package me.skerik.justlogs.listener;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.ItemRecord;
import me.skerik.justlogs.util.Items;
import me.skerik.justlogs.util.Keys;
import org.bukkit.Location;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.InventoryView;
import org.jspecify.annotations.Nullable;

/** Logs items dropped, picked up and crafted by players. */
public final class ItemListener implements Listener {

    private static final class CraftAttempt {
        final InventoryView view;
        final Location location;
        @Nullable ItemStack output;

        CraftAttempt(InventoryView view, Location location, ItemStack output) {
            this.view = view;
            this.location = location;
            this.output = output;
        }
    }

    private final Context ctx;
    /** Only accessed on the crafting player's thread. Different players can craft in parallel. */
    private final Map<UUID, CraftAttempt> crafting = new ConcurrentHashMap<>();

    public ItemListener(Context ctx) {
        this.ctx = ctx;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (!ctx.settings().logging().itemDrops()) return;
        record(event.getPlayer(), Action.DROP, event.getItemDrop().getItemStack(), event.getItemDrop().getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!ctx.settings().logging().itemPickups()) return;
        if (!(event.getEntity() instanceof Player player)) return;
        UUID owner = event.getItem().getOwner();
        if (owner != null && !owner.equals(player.getUniqueId())) return;
        // Paper exposes the collectible portion during this event. getRemaining() is the separate amount left behind.
        record(player, Action.PICKUP, event.getItem().getItemStack(), event.getItem().getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!ctx.settings().logging().itemDrops()) return;
        Player player = event.getEntity();
        Location location = player.getLocation();
        for (ItemStack drop : event.getDrops()) record(player, Action.DEATH_DROP, drop, location);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void beforeClick(InventoryClickEvent event) {
        // The next click, even if cancelled, cannot belong to the previous craft.
        crafting.remove(event.getWhoClicked().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        if (!ctx.settings().logging().itemCrafts()) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;
        ItemStack result = event.getCurrentItem();
        if (event.getAction() == InventoryAction.NOTHING || result == null || result.getType().isAir()) return;
        UUID uuid = player.getUniqueId();
        CraftAttempt attempt = new CraftAttempt(event.getView(), player.getLocation(), result.clone());
        crafting.put(uuid, attempt);
        Runnable clear = () -> crafting.remove(uuid, attempt);
        ctx.scheduler.runForEntity(player, clear, clear);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPrepare(PrepareItemCraftEvent event) {
        CraftAttempt attempt = crafting.get(event.getView().getPlayer().getUniqueId());
        if (attempt == null || attempt.view != event.getView()) return;
        // Shift-click can recalculate the output between two crafts, including a different item variant.
        ItemStack result = event.getInventory().getResult();
        attempt.output = result == null ? null : result.clone();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCrafted(PlayerStatisticIncrementEvent event) {
        if (event.getStatistic() != Statistic.CRAFT_ITEM) return;
        Player player = event.getPlayer();
        CraftAttempt attempt = crafting.get(player.getUniqueId());
        if (attempt == null || attempt.view != player.getOpenInventory()) return;
        ItemStack result = attempt.output;
        if (result == null || result.getType() != event.getMaterial()) return;
        // A confirmed result take consumes one recipe. Shift-click can take several results, each with its own
        // statistic event. The entire output is crafted even when part of it overflows onto the ground.
        record(player, Action.CRAFT, result, attempt.location);
    }

    private void record(Player player, Action action, ItemStack stack, Location loc) {
        if (stack.getType().isAir() || stack.getAmount() <= 0) return;
        String world = loc.getWorld().getName();
        if (!ctx.settings().logging().worldLogged(world)) return;
        ctx.queue.offer(new ItemRecord((int) (System.currentTimeMillis() / 1000),
                Actor.player(player.getUniqueId(), player.getName()), action, world,
                loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(),
                Keys.material(stack.getType()), stack.getAmount(), Items.dataOf(stack)));
    }
}
