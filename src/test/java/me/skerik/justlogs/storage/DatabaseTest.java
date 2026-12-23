package me.skerik.justlogs.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DatabaseTest {

    @Test
    void mariadbJdbcUrlEnablesBatchedStatementRewrite() {
        DbConfig plain = new DbConfig(DbConfig.Dialect.MARIADB, null, "db.example.com", 3306, "justlogs",
                "user", "pass", 4, "");
        String plainUrl = Database.mariadbJdbcUrl(plain);
        assertEquals("jdbc:mariadb://db.example.com:3306/justlogs?useUnicode=true&characterEncoding=utf8&rewriteBatchedStatements=true",
                plainUrl);
        assertFalse(plainUrl.contains("sslMode="));

        DbConfig tls = new DbConfig(DbConfig.Dialect.MARIADB, null, "127.0.0.1", 3307, "jl",
                "user", "pass", 2, "trust");
        String tlsUrl = Database.mariadbJdbcUrl(tls);
        assertTrue(tlsUrl.contains("rewriteBatchedStatements=true"));
        assertTrue(tlsUrl.endsWith("&sslMode=trust"));
    }
}
