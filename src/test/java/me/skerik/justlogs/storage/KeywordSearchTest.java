package me.skerik.justlogs.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import me.skerik.justlogs.model.Action;
import me.skerik.justlogs.model.Actor;
import me.skerik.justlogs.model.ChatRecord;
import me.skerik.justlogs.model.CommandRecord;
import me.skerik.justlogs.model.SignRecord;
import me.skerik.justlogs.query.Origin;
import me.skerik.justlogs.query.LogQuery;
import me.skerik.justlogs.query.QueryParser;
import me.skerik.justlogs.query.QuerySyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KeywordSearchTest {
    private static final int NOW = 100_000;
    private static final Actor PLAYER = Actor.player(new UUID(0, 1), "Player");

    @TempDir Path dir;

    @Test
    void sqliteIndexesBackfillAndFollowWritesDeletesAndUpdates() throws Exception {
        try (Database db = new Database(DbConfig.sqlite(dir.resolve("keyword.db"), 2))) {
            assertEquals(3, Migrations.migrate(db, 3));
            IdCache ids = new IdCache(DbConfig.Dialect.SQLITE, "");
            TextStore text = new TextStore();
            try (Connection c = db.openDedicated()) {
                text.insertChat(c, ids, List.of(new ChatRecord(NOW, PLAYER, "world", 1, 64, 1, "PŘÍLIŠ ŽLUŤOUČKÝ kůň")));
                new SignStore().insert(c, ids, List.of(
                        new SignRecord(NOW, PLAYER, Action.SIGN_EDIT, "world", 1, 64, 1, 0, "old signature", "new slogan")));
            }
            assertEquals(Migrations.latestVersion(), Migrations.migrate(db));
            QueryCompiler indexed = new QueryCompiler(ids);
            QueryCompiler literal = new QueryCompiler(ids, false);
            try (Connection c = db.openDedicated()) {
                text.insertCommand(c, ids, List.of(new CommandRecord(NOW, Actor.CONSOLE, "", 0, 0, 0, "/say příliš žluťoučký")));
                assertEquals(2, count(c, indexed, "k:\"příliš žluťoučký\""));
                assertEquals(2, count(c, indexed, "k:ŘÍ"));
                assertEquals(2, count(c, literal, "k:příliš"));
                assertEquals(1, count(c, indexed, "k:příliš u:#console"));
                assertEquals(1, count(c, indexed, "k:signature"));
                assertEquals(1, count(c, indexed, "k:slogan"));
                try (var statement = c.createStatement()) {
                    statement.executeUpdate("UPDATE jl_chat SET message = 'new greeting 100%_!' ");
                    statement.executeUpdate("DELETE FROM jl_command");
                }
                assertEquals(0, count(c, indexed, "k:příliš"));
                assertEquals(1, count(c, indexed, "k:%_!"));
                assertEquals(1, count(c, indexed, "k:%_"));
                assertEquals(0, count(c, indexed, "k:%X!"));
                var noTime = QueryParser.parse("k:%_ r:#global", NOW, QueryParser.NO_TAGS, 0);
                assertEquals("keyword-needs-time", assertThrows(QuerySyntaxException.class,
                        () -> indexed.count(c, noTime, Origin.NONE, 100)).code());
            }
            LogQuery query = testQuery("k:GREETING");
            int pooledLiteral = db.call(c -> {
                try {
                    return literal.count(c, query, Origin.NONE, 100);
                } catch (QuerySyntaxException e) {
                    throw new AssertionError(e);
                }
            });
            assertEquals(1, pooledLiteral);
            // Purging fact rows must remove them from SQLite FTS5 indexes via AFTER DELETE triggers.
            db.call(c -> {
                var result = Purger.purge(c, ids, DbConfig.Dialect.SQLITE, NOW + 1, List.of(), null, false);
                assertEquals(2, result.deleted());
                return null;
            });
            try (Connection c = db.openDedicated()) {
                assertEquals(0, count(c, indexed, "k:greeting"));
                assertEquals(0, count(c, indexed, "k:slogan"));
            }
        }
    }

    private static int count(Connection c, QueryCompiler compiler, String parameters) throws Exception {
        var query = testQuery(parameters);
        int count = compiler.count(c, query, Origin.NONE, 100);
        assertEquals(count, compiler.lookup(c, query, Origin.NONE, null, 100).rows().size());
        return count;
    }

    private static LogQuery testQuery(String parameters) throws QuerySyntaxException {
        return QueryParser.parse(parameters + " r:#global", NOW, QueryParser.NO_TAGS, 3_600);
    }
}
