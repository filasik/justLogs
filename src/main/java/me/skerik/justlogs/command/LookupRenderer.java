package me.skerik.justlogs.command;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import me.skerik.justlogs.config.Messages;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.BlockEntry;
import me.skerik.justlogs.model.ContainerEntry;
import me.skerik.justlogs.model.EntityEntry;
import me.skerik.justlogs.model.InteractEntry;
import me.skerik.justlogs.model.ItemEntry;
import me.skerik.justlogs.model.LogEntry;
import me.skerik.justlogs.model.SessionEntry;
import me.skerik.justlogs.model.SignEntry;
import me.skerik.justlogs.model.TextEntry;
import me.skerik.justlogs.util.Durations;
import me.skerik.justlogs.util.Keys;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;

/** Builds the chat lines of a result page: header, rows with clickable position and user, page footer. */
final class LookupRenderer {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private LookupRenderer() {
    }

    static List<Component> page(Messages m, ResultCache.Entry entry, List<LogEntry> rows, int page, boolean hasNext,
                                long nowSec, boolean verbose, boolean showRawIp) {
        List<Component> out = new ArrayList<>();
        if (entry.spot()) {
            out.add(m.get("lookup.header-spot", Messages.text("x", String.valueOf(entry.spotX())),
                    Messages.text("y", String.valueOf(entry.spotY())), Messages.text("z", String.valueOf(entry.spotZ())),
                    Messages.text("world", entry.spotWorld())));
        } else {
            out.add(m.get("lookup.header", Messages.text("query", entry.query().canonical())));
        }
        for (LogEntry row : rows) {
            Component line = row(m, row, nowSec, showRawIp);
            out.add(row.rolledBack() ? line.decorate(TextDecoration.STRIKETHROUGH) : line);
            if (verbose) out.add(detail(m, row, showRawIp));
        }
        out.add(footer(m, entry, page, hasNext));
        return out;
    }

    private static Component row(Messages m, LogEntry e, long nowSec, boolean showRawIp) {
        Component user = m.get("lookup.user", Messages.text("name", e.user()),
                Messages.comp("tooltip", m.get("lookup.user-hover", Messages.text("name", e.user()))));
        Component action = switch (e) {
            case BlockEntry b -> m.get("action." + e.action().key(),
                    Messages.text("old", Keys.pretty(b.oldMaterial())), Messages.text("new", Keys.pretty(b.newMaterial())));
            case ContainerEntry c -> m.get("action." + e.action().key(), Messages.text("amount", String.valueOf(c.amount())),
                    Messages.text("item", Keys.pretty(c.material())), Messages.text("holder", Keys.pretty(c.holderMaterial())),
                    Messages.text("data", c.hasData() ? "*" : ""));
            case SignEntry s -> m.get("action." + e.action().key(),
                    Messages.text("text", oneLine(s.action() == Action.SIGN_BREAK ? s.oldText() : s.newText())),
                    Messages.text("side", m.raw(s.side() == 1 ? "sign.back" : "sign.front")));
            case TextEntry t -> m.get("action." + e.action().key(), Messages.text("message", oneLine(t.message())));
            case SessionEntry s -> m.get("action." + e.action().key(),
                    Messages.text("ip", sessionIp(s, showRawIp)));
            case InteractEntry i -> m.get("action." + e.action().key(),
                    Messages.text("block", Keys.pretty(i.material())));
            case ItemEntry it -> m.get("action." + e.action().key(),
                    Messages.text("amount", String.valueOf(it.amount())),
                    Messages.text("item", Keys.pretty(it.material())),
                    Messages.text("data", it.hasData() ? "*" : ""));
            case EntityEntry en -> m.get("action." + e.action().key(),
                    Messages.text("entity", en.name() != null ? en.name() + " (" + Keys.pretty(en.entityType()) + ")"
                            : (en.victim() != null ? en.victim() : Keys.pretty(en.entityType()))),
                    Messages.text("detail", en.detail() != null ? Keys.pretty(en.detail()) : ""));
        };
        Component pos = e.world().isEmpty() ? m.get("lookup.no-position")
                : m.get("lookup.pos", Messages.text("x", String.valueOf(e.x())), Messages.text("y", String.valueOf(e.y())),
                Messages.text("z", String.valueOf(e.z())), Messages.text("world", e.world()),
                Messages.comp("tooltip", m.get("lookup.pos-hover", Messages.text("world", e.world()))));
        return m.get("lookup.row", Messages.text("ago", Durations.format(nowSec - e.time())),
                Messages.comp("user", user), Messages.comp("action", action), Messages.comp("pos", pos));
    }

    private static Component detail(Messages m, LogEntry entry, boolean showRawIp) {
        String time = TIME.format(Instant.ofEpochSecond(entry.time()));
        return switch (entry) {
            case ContainerEntry c -> m.get("lookup.row-verbose-container", Messages.text("id", String.valueOf(c.id())),
                    Messages.text("time", time), Messages.text("holder", c.holderMaterial()),
                    Messages.text("item", c.material()), Messages.text("data", c.hasData() ? "yes" : "no"));
            case SignEntry s -> m.get("lookup.row-verbose-sign", Messages.text("id", String.valueOf(s.id())),
                    Messages.text("time", time), Messages.text("old", oneLine(s.oldText())),
                    Messages.text("new", oneLine(s.newText())));
            case TextEntry t -> m.get("lookup.row-verbose-text", Messages.text("id", String.valueOf(t.id())),
                    Messages.text("time", time), Messages.text("message", t.message()));
            case SessionEntry s -> m.get("lookup.row-verbose-session", Messages.text("id", String.valueOf(s.id())),
                    Messages.text("time", time),
                    Messages.text("ip", showRawIp && s.ip() != null ? s.ip() : "-"),
                    Messages.text("hash", s.ipHash() != null ? s.ipHash() : "-"));
            case InteractEntry i -> m.get("lookup.row-verbose-interact", Messages.text("id", String.valueOf(i.id())),
                    Messages.text("time", time), Messages.text("block", i.material()));
            case ItemEntry it -> m.get("lookup.row-verbose-item", Messages.text("id", String.valueOf(it.id())),
                    Messages.text("time", time), Messages.text("item", it.material()),
                    Messages.text("amount", String.valueOf(it.amount())), Messages.text("data", it.hasData() ? "yes" : "no"));
            case EntityEntry en -> m.get("lookup.row-verbose-entity", Messages.text("id", String.valueOf(en.id())),
                    Messages.text("time", time), Messages.text("entity", en.entityType()),
                    Messages.text("detail", en.detail() != null ? en.detail() : "-"));
            case BlockEntry e -> m.get("lookup.row-verbose", Messages.text("id", String.valueOf(e.id())),
                    Messages.text("time", time), Messages.text("old_state", state(e.oldMaterial(), e.oldData())),
                    Messages.text("new_state", state(e.newMaterial(), e.newData())));
        };
    }

    private static String sessionIp(SessionEntry session, boolean showRawIp) {
        if (showRawIp && session.ip() != null) return session.ip();
        String hash = session.ipHash();
        return hash == null ? "-" : "#" + hash.substring(0, Math.min(8, hash.length()));
    }

    private static String oneLine(String text) {
        return text.isBlank() ? "-" : text.strip().replace("\n", " | ");
    }

    private static String state(String material, String data) {
        return data.isEmpty() ? material : material + "[" + data + "]";
    }

    private static Component footer(Messages m, ResultCache.Entry entry, int page, boolean hasNext) {
        Component prev = page > 1 ? m.get("lookup.prev", Messages.text("page", String.valueOf(page - 1))) : m.get("lookup.prev-disabled");
        Component next = hasNext ? m.get("lookup.next", Messages.text("page", String.valueOf(page + 1))) : m.get("lookup.next-disabled");
        String pages = entry.pages() + (entry.capped() ? "+" : "");
        return m.get("lookup.footer", Messages.comp("prev", prev), Messages.comp("next", next),
                Messages.text("page", String.valueOf(page)), Messages.text("pages", pages));
    }
}
