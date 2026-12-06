package me.skerik.justlogs.rollback;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import me.skerik.justlogs.listener.Containers;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.DyeColor;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.jspecify.annotations.Nullable;

/** Captures supported tile state before a block disappears and restores it after its block data. */
public final class BlockSnapshots {
    private static final int SIGN_V1 = 0x4A4C5301;
    private static final GsonComponentSerializer JSON = GsonComponentSerializer.gson();

    private BlockSnapshots() {
    }

    public static byte @Nullable [] capture(Block block, boolean signs) {
        if (!Tag.ALL_SIGNS.isTagged(block.getType())) return Containers.snapshot(block);
        if (!signs || !(block.getState(false) instanceof Sign sign)) return null;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(SIGN_V1);
            out.writeBoolean(sign.isWaxed());
            for (Side side : Side.values()) {
                var state = sign.getSide(side);
                out.writeUTF(state.getColor().name());
                out.writeBoolean(state.isGlowingText());
                for (int i = 0; i < 4; i++) out.writeUTF(JSON.serialize(state.line(i)));
            }
            return bytes.toByteArray();
        } catch (IOException e) {
            // A component supplied by another plugin can exceed the snapshot's per-line size limit.
            return null;
        }
    }

    static void restore(Block block, byte[] snapshot) {
        if (!Tag.ALL_SIGNS.isTagged(block.getType())) {
            Containers.restore(block, snapshot); // preserves existing untagged inventory snapshots
            return;
        }
        if (!(block.getState() instanceof Sign sign)) return;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(snapshot))) {
            if (in.readInt() != SIGN_V1) return;
            sign.setWaxed(in.readBoolean());
            for (Side side : Side.values()) {
                var state = sign.getSide(side);
                state.setColor(DyeColor.valueOf(in.readUTF()));
                state.setGlowingText(in.readBoolean());
                for (int i = 0; i < 4; i++) state.line(i, JSON.deserialize(in.readUTF()));
            }
            sign.update(false, false);
        } catch (IOException | IllegalArgumentException e) {
            // The snapshot is unusable; leave the restored block in its default state.
        }
    }
}
