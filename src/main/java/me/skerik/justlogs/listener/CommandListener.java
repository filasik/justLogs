package me.skerik.justlogs.listener;

import java.util.Locale;
import java.util.Set;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.config.Settings;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.CommandRecord;
import org.bukkit.Location;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.RemoteServerCommandEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.jspecify.annotations.Nullable;

/**
 * Logs commands from players and server senders. Sensitive commands have their arguments removed before queueing.
 */
public final class CommandListener implements Listener {

    private static final Set<String> REDACT = Set.of(
            "login", "l", "register", "reg", "changepassword", "changepass", "cp", "unregister", "captcha",
            "2fa", "totp", "email", "auth", "justlogin", "jl",
            "msg", "tell", "w", "whisper", "r", "reply", "pm", "m", "message");
    private static final Actor RCON = Actor.source("#rcon");
    private static final Actor COMMAND_BLOCK = Actor.source("#commandblock");

    private final Context ctx;

    public CommandListener(Context ctx) {
        this.ctx = ctx;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        record(event.getPlayer(), event.getMessage(), Actor.CONSOLE);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onServerCommand(ServerCommandEvent event) {
        record(event.getSender(), event.getCommand(), Actor.CONSOLE);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onRemoteCommand(RemoteServerCommandEvent event) {
        record(event.getSender(), event.getCommand(), RCON);
    }

    private void record(CommandSender sender, String command, Actor serverActor) {
        Settings.Logging logging = ctx.settings().logging();
        if (!logging.commands()) return;
        String logged = sanitize(command, logging.commandBlacklist());
        if (logged == null) return;

        if (sender instanceof Player player) {
            offer(logged, Actor.player(player.getUniqueId(), player.getName()), player.getLocation(), logging);
        } else if (sender instanceof BlockCommandSender block) {
            offer(logged, COMMAND_BLOCK, block.getBlock().getLocation(), logging);
        } else {
            offer(logged, serverActor, null, logging);
        }
    }

    private void offer(String logged, Actor actor, @Nullable Location loc, Settings.Logging logging) {
        int time = (int) (System.currentTimeMillis() / 1000);
        if (loc == null) {
            // The empty world dictionary key represents a server command without a position.
            ctx.queue.offer(new CommandRecord(time, actor, "", 0, 0, 0, logged));
        } else {
            String world = loc.getWorld().getName();
            if (logging.worldLogged(world)) {
                ctx.queue.offer(new CommandRecord(time, actor, world, loc.getBlockX(), loc.getBlockY(), loc.getBlockZ(), logged));
            }
        }
    }

    static @Nullable String sanitize(String command, Set<String> blacklist) {
        String raw = command.strip();
        if (raw.startsWith("/")) raw = raw.substring(1).stripLeading();
        if (raw.isEmpty()) return null;
        int end = 0;
        while (end < raw.length() && !Character.isWhitespace(raw.charAt(end))) end++;
        String label = raw.substring(0, end).toLowerCase(Locale.ROOT);
        String base = label.substring(label.lastIndexOf(':') + 1);
        if (base.isEmpty() || blacklist.contains(base) || blacklist.contains(label)) return null;
        if (end < raw.length() && REDACT.contains(base)) return "/" + base + " ***";
        return "/" + raw;
    }
}
