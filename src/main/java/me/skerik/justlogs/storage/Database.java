package me.skerik.justlogs.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Connection pool plus a dedicated executor. The main thread only ever sees futures. */
public final class Database implements AutoCloseable {

    private final DbConfig config;
    private final HikariDataSource dataSource;
    private final ExecutorService executor;
    private final String jdbcUrl;
    private final String driverClass;
    private final String user;
    private final String password;

    public Database(DbConfig config) {
        this.config = config;
        HikariConfig hc = new HikariConfig();
        hc.setPoolName("JustLogs-DB");
        hc.setMaximumPoolSize(config.poolSize());
        switch (config.dialect()) {
            case SQLITE -> {
                String params = "?foreign_keys=on&busy_timeout=10000&transaction_mode=IMMEDIATE";
                if (config.sqliteFile() == null) {
                    // A single pooled connection keeps the private in-memory database alive
                    hc.setJdbcUrl("jdbc:sqlite::memory:" + params);
                    hc.setMaximumPoolSize(1);
                } else {
                    hc.setJdbcUrl("jdbc:sqlite:" + config.sqliteFile().toAbsolutePath() + params
                            + "&journal_mode=WAL&synchronous=NORMAL");
                }
                hc.setDriverClassName("org.sqlite.JDBC");
            }
            case MARIADB -> {
                hc.setJdbcUrl(mariadbJdbcUrl(config));
                hc.setUsername(config.user());
                hc.setPassword(config.password());
                hc.setDriverClassName("org.mariadb.jdbc.Driver");
            }
        }
        this.jdbcUrl = hc.getJdbcUrl();
        this.driverClass = hc.getDriverClassName();
        this.user = hc.getUsername();
        this.password = hc.getPassword();
        this.dataSource = new HikariDataSource(hc);
        AtomicInteger n = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(hc.getMaximumPoolSize(), r -> {
            Thread t = new Thread(r, "JustLogs-DB-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    public DbConfig.Dialect dialect() {
        return config.dialect();
    }

    /**
     * MariaDB uses {@code COM_STMT_BULK_EXECUTE} ahead of rewrite; MySQL ignores bulk and rewrites batched inserts
     * into multi-row {@code INSERT ... VALUES (...), (...)}.
     */
    static String mariadbJdbcUrl(DbConfig config) {
        return "jdbc:mariadb://" + config.host() + ":" + config.port() + "/" + config.database()
                + "?useUnicode=true&characterEncoding=utf8&rewriteBatchedStatements=true"
                + (config.sslMode().isBlank() ? "" : "&sslMode=" + config.sslMode());
    }

    /** Runs on the DB executor; the future fails with the SQLException (wrapped) on error. */
    public <T> CompletableFuture<T> supply(SqlFunction<Connection, T> work) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return call(work);
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        }, executor);
    }

    /** Blocking variant for startup (migrations) and tests. Never call from the main thread at runtime. */
    public <T> T call(SqlFunction<Connection, T> work) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return work.apply(c);
        }
    }

    /**
     * A connection that is not part of the pool, owned by the caller (the batch writer keeps one for its whole life,
     * so SQLite never sees two writers from this plugin). Not available for the private in-memory test database.
     */
    public Connection openDedicated() throws SQLException {
        if (config.sqliteFile() == null && config.dialect() == DbConfig.Dialect.SQLITE) {
            throw new SQLException("A dedicated connection needs a database file (in-memory databases are private)");
        }
        try {
            Driver driver = (Driver) Class.forName(driverClass).getDeclaredConstructor().newInstance();
            Properties props = new Properties();
            if (user != null) props.setProperty("user", user);
            if (password != null) props.setProperty("password", password);
            Connection c = driver.connect(jdbcUrl, props);
            if (c == null) throw new SQLException("Driver " + driverClass + " rejected " + jdbcUrl);
            return c;
        } catch (ReflectiveOperationException e) {
            throw new SQLException("Cannot load JDBC driver " + driverClass, e);
        }
    }

    /** Runs work in one transaction, joining the caller's transaction when one is already active. */
    public static <T> T transaction(Connection c, SqlFunction<Connection, T> work) throws SQLException {
        if (!c.getAutoCommit()) return work.apply(c);
        c.setAutoCommit(false);
        T result;
        try {
            result = work.apply(c);
            c.commit();
        } catch (SQLException | RuntimeException e) {
            try {
                c.rollback();
                c.setAutoCommit(true);
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
        c.setAutoCommit(true);
        return result;
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        dataSource.close();
    }
}
