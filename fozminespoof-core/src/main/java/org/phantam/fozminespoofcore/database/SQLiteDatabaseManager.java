package org.phantam.fozminespoofcore.database;

import org.bukkit.Bukkit;
import org.phantam.fozminespoofapi.database.IFakePlayerDatabase;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.database.queries.*;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * SQLite-based implementation of the fake player database using WAL mode and a dedicated
 * single-thread FIFO worker executor to ensure lock-free main-thread writes and strict
 * read-after-write consistency on a single persistent connection.
 */
public class SQLiteDatabaseManager implements IFakePlayerDatabase {

    private static final long SHUTDOWN_TIMEOUT_SECONDS = 10L;

    private final String dbPath;
    private final String tableName;
    private final Object lifecycleLock = new Object();
    private final Set<String> initializedProxyTables = ConcurrentHashMap.newKeySet();

    private volatile ExecutorService dbExecutor;
    private volatile boolean closed = true;
    private Connection connection;

    public SQLiteDatabaseManager(String dbPath, String tableName) {
        this.dbPath = dbPath;
        this.tableName = DatabaseCredentialFactory.getSafeTableName(tableName);
    }

    @Override
    public void setup() {
        synchronized (lifecycleLock) {
            if (dbExecutor != null || connection != null) {
                close();
            }

            ExecutorService createdExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "FozmineSpoof-SQLite-Worker");
                t.setDaemon(true);
                return t;
            });

            try {
                createdExecutor.submit(() -> {
                    if (dbPath == null || dbPath.isBlank()) {
                        throw new IllegalArgumentException("SQLite database path cannot be null or blank");
                    }
                    if (!":memory:".equals(dbPath) && !dbPath.startsWith("file:")) {
                        File dbFile = new File(dbPath);
                        File parent = dbFile.getParentFile();
                        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
                            throw new IllegalStateException("Could not create parent directory: " + parent.getAbsolutePath());
                        }
                    }

                    Class.forName("org.sqlite.JDBC");
                    Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath + "?busy_timeout=10000");
                    try {
                        try (Statement stmt = conn.createStatement()) {
                            stmt.execute("PRAGMA journal_mode=WAL;");
                            stmt.execute("PRAGMA synchronous=NORMAL;");
                            stmt.execute("PRAGMA temp_store=MEMORY;");
                            stmt.execute("PRAGMA cache_size=-64000;");
                        }
                        this.connection = conn;
                        createTable();
                    } catch (Exception initEx) {
                        this.connection = null;
                        try {
                            conn.close();
                        } catch (SQLException closeEx) {
                            initEx.addSuppressed(closeEx);
                        }
                        throw initEx;
                    }
                    return null;
                }).get();

                this.dbExecutor = createdExecutor;
                this.initializedProxyTables.clear();
                this.closed = false;
                getLogger().log(Level.INFO, "[SQLiteDatabaseManager] SQLite WAL mode connection established successfully.");
            } catch (Exception e) {
                Throwable cause = (e instanceof ExecutionException && e.getCause() != null) ? e.getCause() : e;
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                this.closed = true;
                this.dbExecutor = null;
                createdExecutor.shutdownNow();
                closeConnectionQuietly();
                getLogger().log(Level.SEVERE, "[SQLiteDatabaseManager] Failed to initialize SQLite: " + cause.getMessage(), cause);
                throw new IllegalStateException("Failed to initialize SQLite database: " + cause.getMessage(), cause);
            }
        }
    }

    private void createTable() throws SQLException {
        String sql = "CREATE TABLE IF NOT EXISTS `" + tableName + "` (" +
                "name TEXT NOT NULL PRIMARY KEY COLLATE NOCASE, " +
                "uuid TEXT NOT NULL, " +
                "world TEXT NOT NULL, " +
                "x REAL NOT NULL, " +
                "y REAL NOT NULL, " +
                "z REAL NOT NULL, " +
                "yaw REAL NOT NULL, " +
                "pitch REAL NOT NULL, " +
                "is_active INTEGER DEFAULT 0" +
                ");";

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
            stmt.execute("CREATE INDEX IF NOT EXISTS `idx_" + tableName + "_active` ON `" + tableName + "` (is_active);");
        }
    }

    @Override
    public void close() {
        synchronized (lifecycleLock) {
            this.closed = true;
            ExecutorService exec = this.dbExecutor;
            this.dbExecutor = null;

            if (exec != null) {
                exec.shutdown();
                try {
                    if (!exec.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                        getLogger().log(Level.WARNING,
                                "[SQLiteDatabaseManager] Timed out waiting for pending SQLite operations; forcing shutdown.");
                        exec.shutdownNow();
                        exec.awaitTermination(2, TimeUnit.SECONDS);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    exec.shutdownNow();
                }
            }

            this.initializedProxyTables.clear();
            closeConnectionQuietly();
        }
    }

    private void closeConnectionQuietly() {
        Connection conn = this.connection;
        this.connection = null;
        if (conn != null) {
            try {
                if (!conn.isClosed()) {
                    conn.close();
                    getLogger().log(Level.INFO, "[SQLiteDatabaseManager] SQLite connection closed.");
                }
            } catch (SQLException e) {
                getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] Error closing connection: " + e.getMessage(), e);
            }
        }
    }

    @Override
    public void resetAllActiveFlags() {
        executeSync(() -> {
            if (!isConnectionReady()) {
                return null;
            }
            try {
                new ResetAllActiveFlagsQuery(tableName).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE, "[SQLiteDatabaseManager] Error resetting active flags: " + e.getMessage(), e);
            }
            return null;
        }, null);
    }

    @Override
    public void saveFakePlayer(FakePlayerData data) {
        if (data == null) return;
        submitWrite(() -> {
            if (!isConnectionReady()) {
                return;
            }
            try {
                new InsertPlayerSQLiteQuery(tableName, data).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE, "[SQLiteDatabaseManager] Error saving bot '" + data.getName() + "': " + e.getMessage(), e);
            }
        });
    }

    @Override
    public void saveFakePlayers(Collection<FakePlayerData> players) {
        if (players == null || players.isEmpty()) return;
        final List<FakePlayerData> snapshot = new ArrayList<>(players);

        submitWrite(() -> {
            if (!isConnectionReady()) {
                return;
            }
            try {
                new InsertPlayersBatchSQLiteQuery(tableName, snapshot).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE,
                        "[SQLiteDatabaseManager] Batch save failed (" + snapshot.size() + " players), falling back sequentially: " + e.getMessage(), e);
                for (FakePlayerData data : snapshot) {
                    if (data == null) continue;
                    try {
                        if (!isConnectionReady()) break;
                        new InsertPlayerSQLiteQuery(tableName, data).execute(connection);
                    } catch (Exception singleEx) {
                        getLogger().log(Level.SEVERE,
                                "[SQLiteDatabaseManager] Fallback error saving bot '" + data.getName() + "': " + singleEx.getMessage(), singleEx);
                    }
                }
            }
        });
    }

    @Override
    public Optional<FakePlayerData> loadFakePlayer(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return executeSync(() -> {
            if (!isConnectionReady()) {
                return Optional.empty();
            }
            try {
                return new SelectPlayerQuery(tableName, name).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] Error loading bot '" + name + "': " + e.getMessage(), e);
                return Optional.empty();
            }
        }, Optional.empty());
    }

    @Override
    public Collection<FakePlayerData> loadAllPlayers() {
        return executeSync(() -> {
            if (!isConnectionReady()) {
                return Collections.emptyList();
            }
            try {
                return new SelectAllPlayersQuery(tableName).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] Error loading all bots: " + e.getMessage(), e);
                return Collections.emptyList();
            }
        }, Collections.emptyList());
    }

    @Override
    public Collection<FakePlayerData> loadInactivePlayers() {
        return executeSync(() -> {
            if (!isConnectionReady()) {
                return Collections.emptyList();
            }
            try {
                return new SelectInactivePlayersQuery(tableName).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] Error loading inactive bots: " + e.getMessage(), e);
                return Collections.emptyList();
            }
        }, Collections.emptyList());
    }

    @Override
    public void deleteFakePlayer(String name) {
        if (name == null || name.isBlank()) return;
        submitWrite(() -> {
            if (!isConnectionReady()) {
                return;
            }
            try {
                new DeletePlayerQuery(tableName, name).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] Error deleting bot '" + name + "': " + e.getMessage(), e);
            }
        });
    }

    @Override
    public int getActiveBotCount() {
        return executeSync(() -> {
            if (!isConnectionReady()) {
                return 0;
            }
            try {
                return new CountActiveBotsQuery(tableName).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE, "[SQLiteDatabaseManager] Error counting active bots: " + e.getMessage(), e);
                return 0;
            }
        }, 0);
    }

    @Override
    public int getInactiveBotCount() {
        return executeSync(() -> {
            if (!isConnectionReady()) {
                return 0;
            }
            try {
                return new CountInactiveBotsQuery(tableName).execute(connection);
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE, "[SQLiteDatabaseManager] Error counting inactive bots: " + e.getMessage(), e);
                return 0;
            }
        }, 0);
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
            if (!isConnectionReady()) {
                return;
            }
            try {
                boolean needsCreate = !initializedProxyTables.contains(safeTable);
                new ProxySyncSQLiteQuery(safeTable, safeNodeName, activeCount, inactiveCount, needsCreate).execute(connection);
                if (needsCreate) {
                    initializedProxyTables.add(safeTable);
                }
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE, "[SQLiteDatabaseManager] Error syncing proxy data: " + e.getMessage(), e);
            }
        });
    }

    // ---- Package-private & private helpers ----

    boolean isProxyTableInitialized(String proxyTableName) {
        return initializedProxyTables.contains(proxyTableName);
    }

    void flushPendingOperations() {
        executeSync(() -> null, null);
    }

    private boolean isConnectionReady() {
        try {
            if (connection == null || connection.isClosed()) {
                getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] SQLite connection is not initialized or already closed.");
                return false;
            }
            return true;
        } catch (SQLException e) {
            getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] Error checking SQLite connection state: " + e.getMessage(), e);
            return false;
        }
    }

    private void submitWrite(Runnable task) {
        ExecutorService exec = this.dbExecutor;
        if (closed || exec == null || exec.isShutdown()) {
            DebugLogger.log(getLogger(), "SQLiteDatabaseManager: ignoring write task because database is closed");
            return;
        }
        try {
            exec.submit(task);
        } catch (RejectedExecutionException e) {
            DebugLogger.log(getLogger(), "SQLiteDatabaseManager: write task rejected during shutdown");
        }
    }

    private <T> T executeSync(Callable<T> task, T defaultValue) {
        ExecutorService exec = this.dbExecutor;
        if (closed || exec == null || exec.isShutdown()) {
            return defaultValue;
        }
        try {
            return exec.submit(task).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return defaultValue;
        } catch (ExecutionException | RejectedExecutionException e) {
            getLogger().log(Level.WARNING, "[SQLiteDatabaseManager] Failed executing SQLite task: " + e.getMessage(), e);
            return defaultValue;
        }
    }

    private static Logger getLogger() {
        return Bukkit.getServer() != null ? Bukkit.getLogger() : Logger.getLogger("FozmineSpoof");
    }
}