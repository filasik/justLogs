package me.skerik.justlogs.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.Category;
import me.skerik.justlogs.model.SignRecord;
import me.skerik.justlogs.query.Origin;
import me.skerik.justlogs.query.QueryParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SignStoreTest {
    @TempDir Path directory;

    @Test
    void existingSignRowsRemainQueryableAndUndoUsesOnlyTheSignRowsOfTheOperation() throws Exception {
        Actor author = Actor.player(new UUID(0, 1), "Builder");
        IdCache ids = new IdCache(DbConfig.Dialect.SQLITE, "");
        try (Database db = new Database(DbConfig.sqlite(directory.resolve("signs.db"), 2))) {
            assertEquals(3, Migrations.migrate(db, 3));
            try (var conn = db.openDedicated()) {
                new SignStore().insert(conn, ids, List.of(
                        new SignRecord(100, author, Action.SIGN_PLACE, "world", 2, 64, 3, 0, "", ""),
                        new SignRecord(101, author, Action.SIGN_EDIT, "world", 2, 64, 3, 0, "", "Vítejte"),
                        new SignRecord(102, author, Action.SIGN_EDIT, "world", 2, 64, 3, 1, "Back", "Zadní"),
                        new SignRecord(103, author, Action.SIGN_BREAK, "world", 2, 64, 3, 0, "Vítejte", "")));
            }
            assertEquals(Migrations.latestVersion(), Migrations.migrate(db));
            try (var conn = db.openDedicated()) {
                var query = QueryParser.parse("a:sign r:#global", 110, QueryParser.NO_TAGS, 0);
                var compiler = new QueryCompiler(ids);
                assertEquals(4, compiler.lookup(conn, query, Origin.NONE, null, 10).rows().size());
                var candidates = compiler.forSignChange(conn, query, Origin.NONE, false, 10);
                assertEquals(List.of(0, 1), candidates.stream().map(row -> row.side()).toList());
                assertEquals(List.of("Vítejte", "Zadní"), candidates.stream().map(row -> row.newText()).toList());
                assertTrue(candidates.stream().allMatch(row -> row.action() == Action.SIGN_EDIT));
                var store = new RollbackStore();
                int user = ids.user(conn, author, 110);
                var selected = candidates.getLast();
                long id = store.record(conn, user, RollbackStore.SOURCE_GAME, RollbackStore.KIND_ROLLBACK,
                        query.canonical(), 1, 1, 0, null, Category.SIGN, List.of(selected.id()), 110);
                assertEquals(Category.SIGN, store.lastUndoable(conn, user).category());
                var undo = store.signRowsOf(conn, id);
                assertEquals(List.of(selected.id()), undo.stream().map(row -> row.id()).toList());
                assertTrue(undo.getFirst().rolledBack());
                assertFalse(compiler.forSignChange(conn, query, Origin.NONE, false, 10).getFirst().rolledBack());
                store.record(conn, user, RollbackStore.SOURCE_GAME, RollbackStore.KIND_UNDO_ROLLBACK,
                        query.canonical(), 1, 1, 0, id, Category.SIGN, List.of(selected.id()), 111);
                assertEquals(2, compiler.forSignChange(conn, query, Origin.NONE, false, 10).size());
            }
        }
    }
}
