package me.skerik.justlogs.storage;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** Deduplicates serialized {@code ItemStack} bytes in {@code jl_item_data} by SHA-1 hash. */
final class ItemDataStore {

    private ItemDataStore() {
    }

    /** Finds or inserts the attachment in the same transaction as its referencing row. */
    static long intern(Connection c, DbConfig.Dialect dialect, byte[] data, int materialId) throws SQLException {
        byte[] hash = sha1(data);
        // Purge can delete orphaned attachments at any time. Resolve against the live database and hold
        // the matching InnoDB row until the fact row commits. SQLite's immediate write transaction does that for us.
        long existing = findLocked(c, dialect, hash);
        if (existing != 0) return existing;
        String verb = dialect == DbConfig.Dialect.SQLITE ? "INSERT OR IGNORE INTO " : "INSERT IGNORE INTO ";
        try (PreparedStatement ps = c.prepareStatement(verb + Migrations.table("item_data")
                + " (hash, mat, data) VALUES (?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setBytes(1, hash);
            ps.setInt(2, materialId);
            ps.setBytes(3, data);
            if (ps.executeUpdate() > 0) {
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        long id = keys.getLong(1);
                        if (id > 0) return id;
                    }
                }
            }
        }
        long id = findLocked(c, dialect, hash);
        if (id == 0) throw new SQLException("no generated id for an item attachment");
        return id;
    }

    private static long findLocked(Connection c, DbConfig.Dialect dialect, byte[] hash) throws SQLException {
        String lock = dialect == DbConfig.Dialect.MARIADB ? " FOR UPDATE" : "";
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM " + Migrations.table("item_data")
                + " WHERE hash = ?" + lock)) {
            ps.setBytes(1, hash);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    private static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
