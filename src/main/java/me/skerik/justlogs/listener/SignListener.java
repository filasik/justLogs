package me.skerik.justlogs.listener;

import java.util.List;
import me.skerik.justlogs.Context;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.SignRecord;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.block.Block;
import org.bukkit.Tag;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;

/** Player placements, breaks and text edits for both sign sides. */
public final class SignListener implements Listener {

    private final Context ctx;

    public SignListener(Context ctx) {
        this.ctx = ctx;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        Block block = event.getBlock();
        if (!enabled(block)) return;
        Side side = event.getSide();
        String oldText = "";
        BlockState state = block.getState(false);
        if (state instanceof Sign sign) oldText = join(sign.getSide(side).lines());
        String newText = join(event.lines());
        if (oldText.equals(newText)) return;
        record(block, event.getPlayer(), Action.SIGN_EDIT, side, oldText, newText);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event.canBuild()) recordLifecycle(event.getBlockPlaced(), event.getPlayer(), Action.SIGN_PLACE);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        recordLifecycle(event.getBlock(), event.getPlayer(), Action.SIGN_BREAK);
    }

    private void recordLifecycle(Block block, Player player, Action action) {
        if (!Tag.ALL_SIGNS.isTagged(block.getType()) || !enabled(block)
                || !(block.getState(false) instanceof Sign sign)) return;
        for (Side side : Side.values()) {
            String text = join(sign.getSide(side).lines());
            record(block, player, action, side, action == Action.SIGN_BREAK ? text : "",
                    action == Action.SIGN_PLACE ? text : "");
        }
    }

    private boolean enabled(Block block) {
        var logging = ctx.settings().logging();
        return logging.signs() && logging.worldLogged(block.getWorld().getName());
    }

    private void record(Block block, Player player, Action action, Side side, String oldText, String newText) {
        ctx.queue.offer(new SignRecord((int) (System.currentTimeMillis() / 1000),
                Actor.player(player.getUniqueId(), player.getName()), action, block.getWorld().getName(),
                block.getX(), block.getY(), block.getZ(), side == Side.BACK ? 1 : 0, oldText, newText));
    }

    private static String join(List<Component> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(PlainTextComponentSerializer.plainText().serialize(lines.get(i)));
        }
        String s = sb.toString();
        return s.chars().allMatch(c -> c == '\n') ? "" : s;
    }
}
