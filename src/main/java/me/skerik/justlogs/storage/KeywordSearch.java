package me.skerik.justlogs.storage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import me.skerik.justlogs.model.Category;
import me.skerik.justlogs.query.QuerySyntaxException;
import org.sqlite.Function;
import org.sqlite.SQLiteConnection;

/** Search predicates for chat, command and sign text. User keywords are always bound parameters. */
final class KeywordSearch {
    private static final Pattern MARIADB_WORD = Pattern.compile("[\\p{L}\\p{N}]{3,}");

    private KeywordSearch() {
    }

    static boolean supported(Category category) {
        return category == Category.CHAT || category == Category.COMMAND || category == Category.SIGN;
    }

    static String predicate(Connection c, Category category, String keyword, boolean sqliteFulltext,
                            boolean hasTime, List<Object> params) throws SQLException, QuerySyntaxException {
        if (c.isWrapperFor(SQLiteConnection.class)) {
            if (sqliteFulltext && keyword.codePointCount(0, keyword.length()) >= 3 && keyword.indexOf('\0') < 0) {
                String index = Migrations.table(category.table() + "_fts");
                params.add("\"" + keyword.replace("\"", "\"\"") + "\"");
                return "b.id IN (SELECT rowid FROM " + index + " WHERE " + index + " MATCH ?)";
            }
            if (!hasTime) throw new QuerySyntaxException("keyword-needs-time", keyword);
            // SQLite's built-in LOWER only folds ASCII. Install this on the actual pooled SQLite connection.
            Function.create(c.unwrap(SQLiteConnection.class), "jl_contains", new Function() {
                @Override
                protected void xFunc() throws SQLException {
                    String value = value_text(0);
                    String needle = value_text(1);
                    result(value != null && needle != null && value.toLowerCase(Locale.ROOT).contains(needle) ? 1 : 0);
                }
            }, 2, Function.FLAG_DETERMINISTIC);
            return literal(category, keyword.toLowerCase(Locale.ROOT), "jl_contains(%s, ?) = 1", params);
        }

        String like = "%" + keyword.toLowerCase(Locale.ROOT).replace("!", "!!")
                .replace("%", "!%").replace("_", "!_") + "%";
        if (category != Category.SIGN && MARIADB_WORD.matcher(keyword).matches()) {
            // MariaDB's full-text tokens omit stop words and short terms. Preserve literal substring matches as well.
            String table = Migrations.table(category.table());
            params.add(keyword + "*");
            return "(b.id IN (SELECT id FROM " + table + " WHERE MATCH(message) AGAINST (? IN BOOLEAN MODE)) OR "
                    + literal(category, like, "LOWER(%s) LIKE ? ESCAPE '!'", params) + ")";
        }
        return literal(category, like, "LOWER(%s) LIKE ? ESCAPE '!'", params);
    }

    private static String literal(Category category, String value, String predicate, List<Object> params) {
        params.add(value);
        if (category != Category.SIGN) return predicate.formatted("b.message");
        params.add(value);
        return "(" + predicate.formatted("b.old_text") + " OR " + predicate.formatted("b.new_text") + ")";
    }

    /** External-content FTS indexes rebuild old rows at migration and follow fact-table writes and purges. */
    static List<String> sqliteMigrationStatements() {
        List<String> sql = new ArrayList<>();
        addIndex(sql, "chat", List.of("message"));
        addIndex(sql, "command", List.of("message"));
        addIndex(sql, "sign", List.of("old_text", "new_text"));
        return List.copyOf(sql);
    }

    private static void addIndex(List<String> sql, String name, List<String> columns) {
        String table = "{P}" + name;
        String index = table + "_fts";
        String fields = ", " + String.join(", ", columns);
        String newValues = ", " + String.join(", ", columns.stream().map(column -> "new." + column).toList());
        String oldValues = ", " + String.join(", ", columns.stream().map(column -> "old." + column).toList());
        String insert = "INSERT INTO " + index + " (rowid" + fields + ") VALUES (new.id" + newValues + ");";
        String delete = "INSERT INTO " + index + " (" + index + ", rowid" + fields + ") VALUES ('delete', old.id"
                + oldValues + ");";
        sql.add("@sqlite:CREATE VIRTUAL TABLE " + index + " USING fts5(" + String.join(", ", columns)
                + ", content='" + table + "', content_rowid='id', tokenize='trigram')");
        sql.add("@sqlite:CREATE TRIGGER " + index + "_ai AFTER INSERT ON " + table + " BEGIN " + insert + " END");
        sql.add("@sqlite:CREATE TRIGGER " + index + "_ad AFTER DELETE ON " + table + " BEGIN " + delete + " END");
        sql.add("@sqlite:CREATE TRIGGER " + index + "_au AFTER UPDATE OF " + String.join(", ", columns) + " ON " + table
                + " BEGIN " + delete + " " + insert + " END");
        sql.add("@sqlite:INSERT INTO " + index + " (" + index + ") VALUES ('rebuild')");
    }
}
