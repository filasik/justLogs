package me.skerik.justlogs.inspect;

import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.listener.Containers;
import org.bukkit.Bukkit;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

/** Inspector clicks: left = the block itself, right = the spot next to it (where a block would be placed). */
public final class InspectListener implements Listener {

    private final Context ctx;
    private final Map<UUID, UUID> holderClicks = new ConcurrentHashMap<>();

    public InspectListener(Context ctx) {
        this.ctx = ctx;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.LEFT_CLICK_BLOCK && action != Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (!ctx.inspector.isInspecting(player.getUniqueId())) return;
        Block clicked = event.getClickedBlock();
        if (clicked == null) return;
        event.setCancelled(true); // never break, place or use anything while inspecting
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (action == Action.RIGHT_CLICK_BLOCK && Tag.ALL_SIGNS.isTagged(clicked.getType())) {
            ctx.lookup.inspectSign(player, clicked.getWorld().getName(), clicked.getX(), clicked.getY(), clicked.getZ());
            return;
        }
        if (action == Action.RIGHT_CLICK_BLOCK && Containers.isContainer(clicked)) {
            // A container shows what was put in and taken out, not the spot next to it
            Block home = Containers.normalize(clicked);
            ctx.lookup.inspectContainer(player, home.getWorld().getName(), home.getX(), home.getY(), home.getZ());
            return;
        }
        Block target = action == Action.LEFT_CLICK_BLOCK ? clicked : clicked.getRelative(event.getBlockFace());
        ctx.lookup.inspect(player, target.getWorld().getName(), target.getX(), target.getY(), target.getZ());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHolderInteract(PlayerInteractEntityEvent event) {
        inspectHolder(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHolderInteractAt(PlayerInteractAtEntityEvent event) {
        inspectHolder(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFrameChange(PlayerItemFrameChangeEvent event) {
        if (!ctx.inspector.isInspecting(event.getPlayer().getUniqueId())) return;
        event.setCancelled(true);
        inspectEntityHolder(event.getPlayer(), event.getItemFrame());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHolderDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player player)) return;
        if (!ctx.inspector.isInspecting(player.getUniqueId())) return;
        Entity entity = event.getEntity();
        if (!(entity instanceof ItemFrame) && !(entity instanceof ArmorStand)) return;
        event.setCancelled(true);
        inspectEntityHolder(player, entity);
    }

    private void inspectHolder(PlayerInteractEntityEvent event) {
        if (!ctx.inspector.isInspecting(event.getPlayer().getUniqueId())) return;
        Entity entity = event.getRightClicked();
        if (!(entity instanceof ItemFrame) && !(entity instanceof ArmorStand)) return;
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) return;
        inspectEntityHolder(event.getPlayer(), entity);
    }

    private void inspectEntityHolder(Player player, Entity entity) {
        if (!Bukkit.isOwnedByCurrentRegion(entity)) return;
        UUID playerId = player.getUniqueId();
        UUID holderId = entity.getUniqueId();
        if (holderId.equals(holderClicks.put(playerId, holderId))) return;
        Runnable clear = () -> holderClicks.remove(playerId, holderId);
        ctx.scheduler.runForEntity(player, clear, clear);
        var location = entity.getLocation();
        ctx.lookup.inspectHolder(player, location.getWorld().getName(), location.getBlockX(),
                location.getBlockY(), location.getBlockZ(), entity instanceof ItemFrame);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        holderClicks.remove(event.getPlayer().getUniqueId());
        ctx.inspector.remove(event.getPlayer().getUniqueId());
        ctx.results.remove(event.getPlayer().getUniqueId());
    }
}
