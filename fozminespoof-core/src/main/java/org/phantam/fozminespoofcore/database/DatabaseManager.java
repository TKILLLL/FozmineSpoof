package org.phantam.fozminespoofcore.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.Bukkit;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.database.queries.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * MySQL-based implementation of the fake player database using HikariCP connection pool
 * and a dedicated single-thread FIFO write executor for ordered async persistence.
 */
public class DatabaseManager implements IFakePlayerDatabase {

    private static final long SHUTDOWN_TIMEOUT_SECONDS = 10L;

    private final DatabaseCredentialFactory.DatabaseCredentials credentials;
    private final String tableName;
    private final Object lifecycleLock = new Object();
    private final Set<String> initializedProxyTables = ConcurrentHashMap.newKeySet();

    private volatile HikariDataSource dataSource;
    private volatile ExecutorService writeExecutor;
    private volatile boolean closed = true;

    public DatabaseManager(DatabaseCredentialFactory.DatabaseCredentials credentials, String tableName) {
        this.credentials = credentials;
        this.tableName = DatabaseCredentialFactory.getSafeTableName(tableName);
        DebugLogger.log(getLogger(), "DatabaseManager: initialized with table '%s'", this.tableName);
    }

    @Override
    public void setup() {
        synchronized (lifecycleLock) {
            if (dataSource != null || writeExecutor != null) {
                close();
            }

            DebugLogger.log(getLogger(), "DatabaseManager: setting up MySQL connection...");
            HikariDataSource createdDataSource = null;
            ExecutorService createdExecutor = null;
            try {
                HikariConfig config = new HikariConfig();
                config.setPoolName("FozmineSpoof-MySQL-Pool");
                config.setJdbcUrl("jdbc:mysql://" + credentials.host() + ":" + credentials.port() + "/" + credentials.database());
                config.setUsername(credentials.user());
                config.setPassword(credentials.password());
                config.setMaximumPoolSize(10);
                config.setMinimumIdle(2);
                config.setIdleTimeout(600000);
                config.setMaxLifetime(1800000);
                config.setConnectionTimeout(5000);
                config.addDataSourceProperty("cachePrepStmts", "true");
                config.addDataSourceProperty("prepStmtCacheSize", "250");
                config.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");
                config.addDataSourceProperty("useServerPrepStmts", "true");

                createdDataSource = new HikariDataSource(config);
                this.dataSource = createdDataSource;

                createTable();

                createdExecutor = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "FozmineSpoof-MySQL-Writer");
                    t.setDaemon(true);
                    return t;
                });
                this.writeExecutor = createdExecutor;
                this.initializedProxyTables.clear();
                this.closed = false;

                DebugLogger.log(getLogger(), "DatabaseManager: MySQL connection pool initialized successfully.");
                getLogger().log(Level.INFO, "[DatabaseManager] MySQL connection pool initialized successfully.");
            } catch (Exception e) {
                this.closed = true;
                this.writeExecutor = null;
                this.dataSource = null;
                if (createdExecutor != null) {
                    createdExecutor.shutdownNow();
                }
                if (createdDataSource != null && !createdDataSource.isClosed()) {
                    try {
                        createdDataSource.close();
                    } catch (Exception closeEx) {
                        e.addSuppressed(closeEx);
                    }
                }
                DebugLogger.log(getLogger(), "DatabaseManager: failed to initialize HikariCP: %s", e.getMessage());
                getLogger().log(Level.SEVERE, "[DatabaseManager] Failed to initialize HikariCP: " + e.getMessage(), e);
                throw new IllegalStateException("Failed to initialize MySQL database: " + e.getMessage(), e);
            }
        }
    }

    private void createTable() throws SQLException {
        String sql = "CREATE TABLE IF NOT EXISTS `" + tableName + "` (" +
                "name VARCHAR(16) NOT NULL PRIMARY KEY, " +
                "uuid VARCHAR(36) NOT NULL, " +
                "world VARCHAR(64) NOT NULL, " +
                "x DOUBLE NOT NULL, " +
                "y DOUBLE NOT NULL, " +
                "z DOUBLE NOT NULL, " +
                "yaw FLOAT NOT NULL, " +
                "pitch FLOAT NOT NULL, " +
                "is_active BOOLEAN DEFAULT FALSE, " +
                "INDEX idx_active (is_active));";

        DebugLogger.logFine(getLogger(), "DatabaseManager: creating table with SQL: %s", sql);
        try (Connection con = getConnection(); Statement stmt = con.createStatement()) {
            stmt.execute(sql);
            DebugLogger.logFine(getLogger(), "DatabaseManager: table '%s' created/verified", tableName);
        }
    }

    @Override
    public void close() {
        synchronized (lifecycleLock) {
            DebugLogger.log(getLogger(), "DatabaseManager: closing MySQL connection pool...");
            this.closed = true;

            ExecutorService exec = this.writeExecutor;
            this.writeExecutor = null;
            if (exec != null) {
                exec.shutdown();
                try {
                    if (!exec.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                        getLogger().log(Level.WARNING,
                                "[DatabaseManager] Timed out waiting for pending MySQL writes to drain; forcing shutdown.");
                        exec.shutdownNow();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    exec.shutdownNow();
                }
            }

            this.initializedProxyTables.clear();

            HikariDataSource ds = this.dataSource;
            this.dataSource = null;
            if (ds != null && !ds.isClosed()) {
                ds.close();
                getLogger().log(Level.INFO, "[DatabaseManager] MySQL connection pool closed.");
                DebugLogger.log(getLogger(), "DatabaseManager: MySQL connection pool closed.");
            }
        }
    }

    @Override
    public void resetAllActiveFlags() {
        ExecutorService exec = this.writeExecutor;
        if (closed || exec == null || exec.isShutdown()) {
            return;
        }
        try {
            exec.submit(() -> {
                try (Connection con = getConnection()) {
                    new ResetAllActiveFlagsQuery(tableName).execute(con);
                } catch (SQLException e) {
                    getLogger().log(Level.SEVERE, "[DatabaseManager] Error resetting active flags: " + e.getMessage(), e);
                }
            }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | RejectedExecutionException e) {
            getLogger().log(Level.SEVERE, "[DatabaseManager] Error resetting active flags: " + e.getMessage(), e);
        }
    }

    @Override
    public void saveFakePlayer(FakePlayerData data) {
        if (data == null) return;
        submitWrite(() -> {
            try (Connection con = getConnection()) {
                new InsertPlayerQuery(tableName, data).execute(con);
            } catch (SQLException e) {
                DebugLogger.log(getLogger(), "DatabaseManager: error saving '%s': %s", data.getName(), e.getMessage());
                getLogger().log(Level.SEVERE, "[DatabaseManager] Error saving bot '" + data.getName() + "': " + e.getMessage(), e);
            }
        });
    }

    @Override
    public void saveFakePlayers(Collection<FakePlayerData> players) {
        if (players == null || players.isEmpty()) return;
        final List<FakePlayerData> snapshot = new ArrayList<>(players);
        DebugLogger.log(getLogger(), "DatabaseManager: batch saving " + snapshot.size() + " players...");

        submitWrite(() -> {
            try (Connection con = getConnection()) {
                new InsertPlayersBatchQuery(tableName, snapshot).execute(con);
                DebugLogger.log(getLogger(), "DatabaseManager: batch save completed.");
            } catch (SQLException e) {
                DebugLogger.log(getLogger(), "DatabaseManager: batch save error: %s", e.getMessage());
                getLogger().log(Level.SEVERE,
                        "[DatabaseManager] Batch save failed (" + snapshot.size() + " players), falling back sequentially: " + e.getMessage(), e);
                saveSequentiallyFallback(snapshot);
            }
        });
    }

    private void saveSequentiallyFallback(List<FakePlayerData> snapshot) {
        try (Connection con = getConnection()) {
            for (FakePlayerData data : snapshot) {
                if (data == null) continue;
                try {
                    new InsertPlayerQuery(tableName, data).execute(con);
                } catch (SQLException singleEx) {
                    getLogger().log(Level.SEVERE,
                            "[DatabaseManager] Fallback error saving bot '" + data.getName() + "': " + singleEx.getMessage(), singleEx);
                }
            }
        } catch (SQLException conEx) {
            getLogger().log(Level.SEVERE,
                    "[DatabaseManager] Failed to acquire connection for sequential fallback: " + conEx.getMessage(), conEx);
        }
    }

    @Override
    public Optional<FakePlayerData> loadFakePlayer(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        awaitPendingWrites();
        try (Connection con = getConnection()) {
            return new SelectPlayerQuery(tableName, name).execute(con);
        } catch (SQLException e) {
            DebugLogger.log(getLogger(), "DatabaseManager: error loading '%s': %s", name, e.getMessage());
            getLogger().log(Level.WARNING, "[DatabaseManager] Error loading bot '" + name + "': " + e.getMessage(), e);
        }
        return Optional.empty();
    }

    @Override
    public Collection<FakePlayerData> loadAllPlayers() {
        awaitPendingWrites();
        try (Connection con = getConnection()) {
            return new SelectAllPlayersQuery(tableName).execute(con);
        } catch (SQLException e) {
            DebugLogger.log(getLogger(), "DatabaseManager: error loading all players: %s", e.getMessage());
            getLogger().log(Level.WARNING, "[DatabaseManager] Error loading all bots: " + e.getMessage(), e);
        }
        return Collections.emptyList();
    }

    @Override
    public Collection<FakePlayerData> loadInactivePlayers() {
        awaitPendingWrites();
        try (Connection con = getConnection()) {
            return new SelectInactivePlayersQuery(tableName).execute(con);
        } catch (SQLException e) {
            DebugLogger.log(getLogger(), "DatabaseManager: error loading inactive players: %s", e.getMessage());
            getLogger().log(Level.WARNING, "[DatabaseManager] Error loading inactive bots: " + e.getMessage(), e);
        }
        return Collections.emptyList();
    }

    @Override
    public void deleteFakePlayer(String name) {
        if (name == null || name.isBlank()) return;
        submitWrite(() -> {
            try (Connection con = getConnection()) {
                new DeletePlayerQuery(tableName, name).execute(con);
            } catch (SQLException e) {
                DebugLogger.log(getLogger(), "DatabaseManager: error deleting '%s': %s", name, e.getMessage());
                getLogger().log(Level.WARNING, "[DatabaseManager] Error deleting bot '" + name + "': " + e.getMessage(), e);
            }
        });
    }

    @Override
    public int getActiveBotCount() {
        awaitPendingWrites();
        try (Connection con = getConnection()) {
            return new CountActiveBotsQuery(tableName).execute(con);
        } catch (SQLException e) {
            DebugLogger.log(getLogger(), "DatabaseManager: error counting active bots: %s", e.getMessage());
            getLogger().log(Level.SEVERE, "[DatabaseManager] Error counting active bots: " + e.getMessage(), e);
        }
        return 0;
    }

    @Override
    public int getInactiveBotCount() {
        awaitPendingWrites();
        try (Connection con = getConnection()) {
            return new CountInactiveBotsQuery(tableName).execute(con);
        } catch (SQLException e) {
            DebugLogger.log(getLogger(), "DatabaseManager: error counting inactive bots: %s", e.getMessage());
            getLogger().log(Level.SEVERE, "[DatabaseManager] Error counting inactive bots: " + e.getMessage(), e);
        }
        return 0;
    }

    /**
     * Periodically synchronises fake player statistics with the proxy database.
     *
     * @param bungeeName     the proxy cluster name (sanitized to {@code [a-zA-Z0-9_-]})
     * @param serverNodeName the unique identifier of this server node
     * @param activeCount    current number of active bots
     * @param inactiveCount  current number of inactive bots
     */
    @Override
    public void sendProxySyncData(String bungeeName, String serverNodeName, int activeCount, int inactiveCount) {
        final String safeTable = DatabaseCredentialFactory.getSafeProxySyncTableName(bungeeName);
        final String safeNodeName = (serverNodeName == null || serverNodeName.isBlank())
                ? DatabaseCredentialFactory.sanitizeBungeeName(bungeeName)
                : serverNodeName;

        submitWrite(() -> {
            try (Connection con = getConnection()) {
                boolean needsCreate = !initializedProxyTables.contains(safeTable);
                new ProxySyncQuery(safeTable, safeNodeName, activeCount, inactiveCount, needsCreate).execute(con);
                if (needsCreate) {
                    initializedProxyTables.add(safeTable);
                }
            } catch (SQLException e) {
                DebugLogger.log(getLogger(), "DatabaseManager: error syncing proxy data: %s", e.getMessage());
                getLogger().log(Level.SEVERE, "[DatabaseManager] Error syncing proxy data: " + e.getMessage(), e);
            }
        });
    }

    // ---- Package-private & private helpers ----

    boolean isProxyTableInitialized(String tableName) {
        return initializedProxyTables.contains(tableName);
    }

    private Connection getConnection() throws SQLException {
        HikariDataSource ds = this.dataSource;
        if (ds == null || ds.isClosed()) {
            throw new SQLException("DataSource is not initialized or has been closed");
        }
        return ds.getConnection();
    }

    private void submitWrite(Runnable task) {
        ExecutorService exec = this.writeExecutor;
        if (closed || exec == null || exec.isShutdown()) {
            DebugLogger.log(getLogger(), "DatabaseManager: ignoring write task because database is closed");
            return;
        }
        try {
            exec.submit(task);
        } catch (RejectedExecutionException e) {
            DebugLogger.log(getLogger(), "DatabaseManager: write task rejected during shutdown");
        }
    }

    private void awaitPendingWrites() {
        ExecutorService exec = this.writeExecutor;
        if (closed || exec == null || exec.isShutdown()) {
            return;
        }
        try {
            exec.submit(() -> {}).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | RejectedExecutionException ignored) {
            // Best-effort barrier; underlying connection check handles closed state
        }
    }

    private static Logger getLogger() {
        return Bukkit.getServer() != null ? Bukkit.getLogger() : Logger.getLogger("FozmineSpoof");
    }
}