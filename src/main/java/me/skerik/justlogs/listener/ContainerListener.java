package me.skerik.justlogs.listener;

import java.util.ArrayList;
import java.util.List;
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
import org.bukkit.block.Block;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * Item moves in and out of containers. A snapshot taken just before a player click is compared after the server
 * applies the click. The net change per item type becomes one deposit or withdraw record.
 */
public final class ContainerListener implements Listener {

    private static final class Session {
        final Block block;
        ItemStack[] before;

        Session(Block block) {
            this.block = block;
        }
    }

    private record Tally(ItemStack one, int[] delta) {
    }

    private final Context ctx;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    public ContainerListener(Context ctx) {
        this.ctx = ctx;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!ctx.settings().logging().containers() || !(event.getPlayer() instanceof Player player)) return;
        Block block = Containers.blockOf(event.getInventory());
        if (block == null || !ctx.settings().logging().worldLogged(block.getWorld().getName())) return;
        if (!Containers.isDirectHolder(block.getType())) sessions.put(player.getUniqueId(), new Session(block));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        schedule(event.getWhoClicked(), event.getView().getTopInventory());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        schedule(event.getWhoClicked(), event.getView().getTopInventory());
    }

    private void schedule(HumanEntity who, Inventory top) {
        if (!(who instanceof Player player)) return;
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !Bukkit.isOwnedByCurrentRegion(session.block)
                || !session.block.equals(Containers.blockOf(top))) return;
        // Another click may arrive in the same tick. Finalize it before taking this click's snapshot.
        finishPending(top);
        session.before = copy(top.getContents());
        ctx.scheduler.runForEntity(player, () -> {
            if (sessions.get(player.getUniqueId()) == session) diff(player, session, top);
        }, null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        Session session = sessions.remove(player.getUniqueId());
        if (session != null) diff(player, session, event.getInventory());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    /** Settles a player's own pending click before vanilla automation or another player changes this inventory. */
    void finishPending(Inventory top) {
        if (sessions.isEmpty()) return;
        for (HumanEntity viewer : top.getViewers()) {
            if (viewer instanceof Player player && Bukkit.isOwnedByCurrentRegion(player)) {
                Session session = sessions.get(player.getUniqueId());
                if (session != null) diff(player, session, top);
            }
        }
    }

    private void diff(Player player, Session session, Inventory top) {
        if (session.before == null || !Bukkit.isOwnedByCurrentRegion(session.block)) return;
        Block block = Containers.blockOf(top);
        if (block == null || !block.equals(session.block)) return; // a different inventory is open now
        ItemStack[] after = copy(top.getContents());
        ItemStack[] before = session.before;
        session.before = null;
        recordChanges(Actor.player(player.getUniqueId(), player.getName()), block, before, after);
    }

    void recordChanges(Actor actor, Block block, ItemStack[] before, ItemStack[] after) {
        List<Tally> tallies = new ArrayList<>();
        for (ItemStack s : before) add(tallies, s, -1);
        for (ItemStack s : after) add(tallies, s, 1);
        int now = (int) (System.currentTimeMillis() / 1000);
        String holder = Keys.material(block.getType());
        for (Tally t : tallies) {
            int delta = t.delta()[0];
            if (delta == 0) continue;
            ctx.queue.offer(new ContainerRecord(now, actor, delta > 0 ? Action.DEPOSIT : Action.WITHDRAW,
                    block.getWorld().getName(), block.getX(), block.getY(), block.getZ(), holder,
                    Keys.material(t.one().getType()), Math.abs(delta), Items.dataOf(t.one())));
        }
    }

    /** Adds {@code sign * amount} to the tally of this item type (items that are "similar" count as one type). */
    private static void add(List<Tally> tallies, ItemStack stack, int sign) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) return;
        for (Tally t : tallies) {
            if (t.one().isSimilar(stack)) {
                t.delta()[0] += sign * stack.getAmount();
                return;
            }
        }
        tallies.add(new Tally(stack.asOne(), new int[] {sign * stack.getAmount()}));
    }

    static ItemStack[] copy(ItemStack[] contents) {
        ItemStack[] out = new ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) out[i] = contents[i] == null ? null : contents[i].clone();
        return out;
    }
}
