package me.skerik.justlogs.query;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import me.skerik.justlogs.model.Action;
import org.junit.jupiter.api.Test;

class LogQueryBuilderTest {

    @Test
    void buildsTypedImmutableQueryWithDefensiveAtCopy() throws Exception {
        LogQuery query = new LogQuery.Builder()
                .users(true, "Notch", "jeb_")
                .time("1h")
                .radius(Radius.cube(15))
                .actions(Action.BREAK, Action.PLACE)
                .materials(false, "diamond_ore")
                .entities(false, "villager")
                .keyword("hello")
                .world("world")
                .at(10, 64, -5)
                .flags(LogQuery.Flag.VERBOSE, LogQuery.Flag.COUNT)
                .build();

        assertEquals(List.of("Notch", "jeb_"), query.users());
        assertTrue(query.usersNegated());
        assertTrue(query.hasTime());
        assertEquals(Radius.cube(15), query.radius());
        assertEquals(Set.of(Action.BREAK, Action.PLACE), query.actions());
        assertEquals(List.of("diamond_ore"), query.materials());
        assertEquals(List.of("villager"), query.entities());
        assertEquals("hello", query.keyword());
        assertEquals("world", query.world());
        assertTrue(query.has(LogQuery.Flag.VERBOSE));
        assertTrue(query.has(LogQuery.Flag.COUNT));

        int[] pos = query.at();
        assertArrayEquals(new int[] {10, 64, -5}, pos);
        pos[0] = 999;
        assertArrayEquals(new int[] {10, 64, -5}, query.at());
    }

    @Test
    void rejectsInvalidRadiusAndWhitespaceInTime() {
        assertEquals("bad-radius", assertThrows(QuerySyntaxException.class,
                () -> new LogQuery.Builder().radius(Radius.cube(-1)).build()).code());
        assertEquals("bad-time", assertThrows(QuerySyntaxException.class,
                () -> new LogQuery.Builder().time("1d r:#global").build()).code());
        assertThrows(IllegalArgumentException.class, () -> new LogQuery(List.of(), false, 0, 0, null,
                Radius.NONE, Set.of(), List.of(), List.of(), false, null, new int[] {1, 2}, Set.of()));
    }
}
