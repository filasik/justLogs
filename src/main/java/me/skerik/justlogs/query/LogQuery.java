package me.skerik.justlogs.query;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import me.skerik.justlogs.model.Action;
import org.jspecify.annotations.Nullable;

/**
 * Parsed, validated query. Immutable; identical for in-game commands, the web API and other plugins.
 *
 * @param fromSec  Unix seconds, 0 = no lower bound
 * @param toSec    Unix seconds, 0 = no upper bound
 * @param timeText the {@code t:} value as written ({@code 2d-1d}), null when no time was given
 * @param actions  empty = every action
 * @param at       explicit centre {@code x,y,z} of the radius instead of the sender's position, or null
 */
public record LogQuery(List<String> users, boolean usersNegated, long fromSec, long toSec, @Nullable String timeText,
                       Radius radius, Set<Action> actions, List<String> actionTexts, List<String> materials,
                       boolean materialsNegated, List<String> entities, boolean entitiesNegated,
                       @Nullable String keyword, @Nullable String world, int @Nullable [] at, Set<Flag> flags) {

    public LogQuery {
        users = List.copyOf(users);
        actions = actions.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(actions));
        actionTexts = List.copyOf(actionTexts);
        materials = List.copyOf(materials);
        entities = List.copyOf(entities);
        if (at != null) {
            if (at.length != 3) throw new IllegalArgumentException("Expected three coordinates");
            at = at.clone();
        }
        flags = flags.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(flags));
    }

    public LogQuery(List<String> users, boolean usersNegated, long fromSec, long toSec, @Nullable String timeText,
                    Radius radius, Set<Action> actions, List<String> actionTexts, List<String> materials,
                    boolean materialsNegated, @Nullable String world, int @Nullable [] at, Set<Flag> flags) {
        this(users, usersNegated, fromSec, toSec, timeText, radius, actions, actionTexts, materials, materialsNegated,
                List.of(), false, null, world, at, flags);
    }

    public enum Flag { PREVIEW, VERBOSE, COUNT, SILENT }

    /** Builds a query with the same typed filters that commands use. */
    public static final class Builder {
        private List<String> users = List.of();
        private boolean usersNegated;
        private @Nullable String time;
        private Radius radius = Radius.NONE;
        private Set<Action> actions = Set.of();
        private List<String> materials = List.of();
        private boolean materialsNegated;
        private List<String> entities = List.of();
        private boolean entitiesNegated;
        private @Nullable String keyword;
        private @Nullable String world;
        private int @Nullable [] at;
        private Set<Flag> flags = Set.of();

        public Builder users(boolean negated, String... names) {
            users = List.of(names);
            usersNegated = negated;
            return this;
        }

        public Builder time(String relativeTime) {
            time = Objects.requireNonNull(relativeTime);
            return this;
        }

        public Builder radius(Radius scope) {
            radius = Objects.requireNonNull(scope);
            return this;
        }

        public Builder actions(Action... values) {
            actions = Set.copyOf(List.of(values));
            return this;
        }

        public Builder materials(boolean negated, String... keys) {
            materials = List.of(keys);
            materialsNegated = negated;
            return this;
        }

        public Builder entities(boolean negated, String... keys) {
            entities = List.of(keys);
            entitiesNegated = negated;
            return this;
        }

        public Builder keyword(String text) {
            keyword = Objects.requireNonNull(text);
            return this;
        }

        public Builder world(String name) {
            world = Objects.requireNonNull(name);
            return this;
        }

        public Builder at(int x, int y, int z) {
            at = new int[] {x, y, z};
            return this;
        }

        public Builder flags(Flag... values) {
            flags = Set.copyOf(List.of(values));
            return this;
        }

        public LogQuery build() throws QuerySyntaxException {
            if (radius.kind() == Radius.Kind.CUBE && radius.size() < 0) {
                throw new QuerySyntaxException("bad-radius", String.valueOf(radius.size()));
            }
            if (time != null && time.chars().anyMatch(Character::isWhitespace)) {
                throw new QuerySyntaxException("bad-time", time);
            }
            String timeToken = time == null ? "" : "t:" + time;
            LogQuery window = QueryParser.parse(timeToken, System.currentTimeMillis() / 1000, QueryParser.NO_TAGS, 0);
            List<String> names = actions.stream().sorted().map(Action::key).toList();
            return new LogQuery(users, usersNegated, window.fromSec(), window.toSec(), window.timeText(), radius,
                    actions, names, materials, materialsNegated, entities, entitiesNegated, keyword, world, at, flags);
        }
    }

    @Override
    public int @Nullable [] at() {
        return at == null ? null : at.clone();
    }

    public boolean hasTime() {
        return fromSec > 0 || toSec > 0;
    }

    public boolean has(Flag flag) {
        return flags.contains(flag);
    }

    public LogQuery withRadius(Radius newRadius) {
        return new LogQuery(users, usersNegated, fromSec, toSec, timeText, newRadius, actions, actionTexts, materials,
                materialsNegated, entities, entitiesNegated, keyword, world, at, flags);
    }

    /** Normalized text form, shown in result headers and stored with rollbacks. */
    public String canonical() {
        List<String> parts = new ArrayList<>();
        if (!users.isEmpty()) parts.add("u:" + (usersNegated ? "!" : "") + String.join(",", users));
        if (timeText != null) parts.add("t:" + timeText);
        switch (radius.kind()) {
            case CUBE -> parts.add("r:" + radius.size());
            case GLOBAL -> parts.add("r:#global");
            case WORLD -> parts.add("r:#world");
            case CHUNK -> parts.add("r:#chunk");
            case SELECTION -> parts.add("r:#worldedit");
            case NONE -> {
            }
        }
        if (!actionTexts.isEmpty()) parts.add("a:" + String.join(",", actionTexts));
        if (!materials.isEmpty()) parts.add("b:" + (materialsNegated ? "!" : "") + String.join(",", materials));
        if (!entities.isEmpty()) parts.add("e:" + (entitiesNegated ? "!" : "") + String.join(",", entities));
        if (keyword != null) parts.add("k:" + (keyword.contains(" ") ? "\"" + keyword + "\"" : keyword));
        if (world != null) parts.add("w:" + world);
        if (at != null) parts.add("at:" + at[0] + "," + at[1] + "," + at[2]);
        for (Flag f : flags) parts.add("#" + f.name().toLowerCase(java.util.Locale.ROOT));
        return String.join(" ", parts);
    }
}
