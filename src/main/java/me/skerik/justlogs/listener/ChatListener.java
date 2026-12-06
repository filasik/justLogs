package me.skerik.justlogs.listener;

import io.papermc.paper.event.player.AsyncChatEvent;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.config.Settings;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.ChatRecord;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/** Logs player chat messages via Paper's {@link AsyncChatEvent}. */
public final class ChatListener implements Listener {

    private final Context ctx;

    public ChatListener(Context ctx) {
        this.ctx = ctx;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Settings.Logging logging = ctx.settings().logging();
        if (!logging.chat()) return;
        Player player = event.getPlayer();
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (text.isEmpty()) return;
        int time = (int) (System.currentTimeMillis() / 1000);
        Runnable record = () -> {
            Location loc = player.getLocation();
            String world = loc.getWorld().getName();
            if (!logging.worldLogged(world)) return;
            ctx.queue.offer(new ChatRecord(time, Actor.player(player.getUniqueId(), player.getName()), world,
                    loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), text));
        };
        if (!event.isAsynchronous() && Bukkit.isOwnedByCurrentRegion(player)) record.run();
        else ctx.scheduler.runForEntity(player, record, null);
    }
}
