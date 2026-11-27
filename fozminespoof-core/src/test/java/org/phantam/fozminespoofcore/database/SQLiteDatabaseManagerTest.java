package org.phantam.fozminespoofcore.database;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.database.queries.DeletePlayerQuery;
import org.phantam.fozminespoofcore.database.queries.InsertPlayersBatchQuery;
import org.phantam.fozminespoofcore.database.queries.InsertPlayersBatchSQLiteQuery;
import org.phantam.fozminespoofcore.database.queries.ProxySyncSQLiteQuery;
import org.phantam.fozminespoofcore.database.queries.SelectPlayerQuery;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SQLiteDatabaseManagerTest {

    private static final String TABLE = "fozminespoof_test";

    @TempDir
    Path tempDir;

    private Path dbFile;
    private SQLiteDatabaseManager db;

    @BeforeEach
    void setUp() {
        dbFile = tempDir.resolve("nested").resolve("fozminespoof.db");
        db = new SQLiteDatabaseManager(dbFile.toString(), TABLE);
        db.setup();
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    private static FakePlayerData bot(String name, boolean active) {
        UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        return new FakePlayerData.Builder()
                .name(name)
                .uuid(uuid)
                .world("botworld")
                .location(1.5, 64.0, -2.5, 90.0f, 10.0f)
                .active(active)
                .build();
    }

    @Test
    @DisplayName("CRUD operations maintain FIFO read-after-write consistency")
    void testCrudAndFifoOrdering() {
        FakePlayerData alex = bot("AlexGamer", false);
        FakePlayerData steve = bot("SteveBot", true);

        db.saveFakePlayer(alex);
        db.saveFakePlayer(steve);

        Optional<FakePlayerData> loadedAlex = db.loadFakePlayer("AlexGamer");
        assertTrue(loadedAlex.isPresent());
        assertEquals("AlexGamer", loadedAlex.get().getName());
        assertEquals(alex.getUuid(), loadedAlex.get().getUuid());
        assertFalse(loadedAlex.get().isActive());

        assertEquals(2, db.loadAllPlayers().size());
        assertEquals(1, db.getActiveBotCount());
        assertEquals(1, db.getInactiveBotCount());
        assertEquals(1, db.loadInactivePlayers().size());

        // Update active state
        db.saveFakePlayer(alex.withActive(true));
        assertEquals(2, db.getActiveBotCount());
        assertEquals(0, db.getInactiveBotCount());

        // Rapid save followed by delete must remain deleted (FIFO order)
        db.saveFakePlayer(steve.withActive(false));
        db.deleteFakePlayer("SteveBot");
        assertTrue(db.loadFakePlayer("SteveBot").isEmpty());
        assertEquals(1, db.loadAllPlayers().size());
    }

    @Test
    @DisplayName("Case-insensitive load, upsert, and delete work on COLLATE NOCASE and legacy tables")
    void testCaseInsensitiveOperations() throws Exception {
        db.saveFakePlayer(bot("AlexGamer", true));

        // Load with different casing
        Optional<FakePlayerData> lower = db.loadFakePlayer("alexgamer");
        Optional<FakePlayerData> upper = db.loadFakePlayer("ALEXGAMER");
        assertTrue(lower.isPresent());
        assertTrue(upper.isPresent());
        assertEquals("AlexGamer", lower.get().getName());

        // Upsert with different casing should replace existing row rather than duplicate
        db.saveFakePlayer(bot("alexgamer", false));
        assertEquals(1, db.loadAllPlayers().size());
        assertEquals(0, db.getActiveBotCount());

        // Delete with different casing
        db.deleteFakePlayer("ALEXGAMER");
        assertEquals(0, db.loadAllPlayers().size());

        // Verify legacy SQLite table WITHOUT COLLATE NOCASE still matches/deletes case-insensitively
        Path legacyDb = tempDir.resolve("legacy.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyDb)) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TABLE `legacy_bots` (" +
                        "name TEXT NOT NULL PRIMARY KEY, uuid TEXT NOT NULL, world TEXT NOT NULL, " +
                        "x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, yaw REAL NOT NULL, pitch REAL NOT NULL, " +
                        "is_active INTEGER DEFAULT 0);");
                stmt.execute("INSERT INTO `legacy_bots` VALUES ('MixedCaseBot', '" + UUID.randomUUID() +
                        "', 'botworld', 0, 64, 0, 0, 0, 0);");
            }
            Optional<FakePlayerData> found = new SelectPlayerQuery("legacy_bots", "mixedcasebot").execute(conn);
            assertTrue(found.isPresent());
            assertEquals("MixedCaseBot", found.get().getName());

            new DeletePlayerQuery("legacy_bots", "MIXEDCASEBOT").execute(conn);
            assertTrue(new SelectPlayerQuery("legacy_bots", "MixedCaseBot").execute(conn).isEmpty());
        }
    }

    @Test
    @DisplayName("resetAllActiveFlags marks all active bots inactive")
    void testResetAllActiveFlags() {
        db.saveFakePlayers(List.of(
                bot("BotOne", true),
                bot("BotTwo", true),
                bot("BotThree", false)
        ));

        assertEquals(2, db.getActiveBotCount());
        assertEquals(1, db.getInactiveBotCount());

        db.resetAllActiveFlags();

        assertEquals(0, db.getActiveBotCount());
        assertEquals(3, db.getInactiveBotCount());
        assertEquals(3, db.loadInactivePlayers().size());
    }

    @Test
    @DisplayName("saveFakePlayers defensively snapshots input collection before async execution")
    void testBatchSaveDefensiveCopy() {
        List<FakePlayerData> mutable = new ArrayList<>();
        mutable.add(bot("BatchOne", false));
        mutable.add(bot("BatchTwo", true));
        mutable.add(bot("BatchThree", false));

        db.saveFakePlayers(mutable);
        mutable.clear();

        Collection<FakePlayerData> all = db.loadAllPlayers();
        assertEquals(3, all.size());
    }

    @Test
    @DisplayName("Batch rollback restores autoCommit on SQLite error and does not leave half-committed transaction")
    void testBatchRollbackAndAutoCommitRecoveryRealSqlite() throws Exception {
        Path txDb = tempDir.resolve("tx_recovery.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + txDb)) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE TABLE `tx_bots` (" +
                        "name TEXT NOT NULL PRIMARY KEY COLLATE NOCASE, uuid TEXT NOT NULL, world TEXT NOT NULL, " +
                        "x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL, yaw REAL NOT NULL, pitch REAL NOT NULL, " +
                        "is_active INTEGER DEFAULT 0);");
                stmt.execute("CREATE TRIGGER abort_bad_bot BEFORE INSERT ON `tx_bots` " +
                        "WHEN NEW.name = 'TriggerFail' " +
                        "BEGIN SELECT RAISE(ABORT, 'forced batch failure'); END;");
            }

            assertTrue(conn.getAutoCommit());
            List<FakePlayerData> batch = List.of(bot("GoodFirst", false), bot("TriggerFail", false));

            assertThrows(SQLException.class,
                    () -> new InsertPlayersBatchSQLiteQuery("tx_bots", batch).execute(conn));

            // autoCommit must be restored to true and GoodFirst must have been rolled back
            assertTrue(conn.getAutoCommit(), "autoCommit must be restored after batch failure");
            assertTrue(new SelectPlayerQuery("tx_bots", "GoodFirst").execute(conn).isEmpty());

            // Subsequent single-row write must auto-commit cleanly
            new InsertPlayersBatchSQLiteQuery("tx_bots", List.of(bot("AfterRecovery", false))).execute(conn);
            assertTrue(new SelectPlayerQuery("tx_bots", "AfterRecovery").execute(conn).isPresent());
        }
    }

    @Test
    @DisplayName("Batch queries preserve root exception and restore autoCommit even when rollback throws")
    void testBatchRollbackFailureDoesNotMaskRootOrLeakAutoCommit() throws Exception {
        // Test SQLite batch query
        Connection sqliteConn = mock(Connection.class);
        PreparedStatement sqlitePs = mock(PreparedStatement.class);
        when(sqliteConn.getAutoCommit()).thenReturn(true);
        when(sqliteConn.isClosed()).thenReturn(false);
        when(sqliteConn.prepareStatement(anyString())).thenReturn(sqlitePs);
        SQLException rootSqlite = new SQLException("SQLITE_BUSY");
        SQLException rollbackSqlite = new SQLException("cannot rollback - no transaction is active");
        when(sqlitePs.executeBatch()).thenThrow(rootSqlite);
        doThrow(rollbackSqlite).when(sqliteConn).rollback();

        SQLException thrownSqlite = assertThrows(SQLException.class,
                () -> new InsertPlayersBatchSQLiteQuery(TABLE, List.of(bot("BotA", false))).execute(sqliteConn));
        assertSame(rootSqlite, thrownSqlite);
        assertEquals(1, thrownSqlite.getSuppressed().length);
        assertSame(rollbackSqlite, thrownSqlite.getSuppressed()[0]);
        verify(sqliteConn).setAutoCommit(false);
        verify(sqliteConn).setAutoCommit(true);

        // Test MySQL batch query
        Connection mysqlConn = mock(Connection.class);
        PreparedStatement mysqlPs = mock(PreparedStatement.class);
        when(mysqlConn.getAutoCommit()).thenReturn(true);
        when(mysqlConn.isClosed()).thenReturn(false);
        when(mysqlConn.prepareStatement(anyString())).thenReturn(mysqlPs);
        SQLException rootMysql = new SQLException("Deadlock found");
        SQLException rollbackMysql = new SQLException("Connection closed");
        when(mysqlPs.executeBatch()).thenThrow(rootMysql);
        doThrow(rollbackMysql).when(mysqlConn).rollback();

        SQLException thrownMysql = assertThrows(SQLException.class,
                () -> new InsertPlayersBatchQuery(TABLE, List.of(bot("BotB", false))).execute(mysqlConn));
        assertSame(rootMysql, thrownMysql);
        assertEquals(1, thrownMysql.getSuppressed().length);
        assertSame(rollbackMysql, thrownMysql.getSuppressed()[0]);
        verify(mysqlConn).setAutoCommit(false);
        verify(mysqlConn).setAutoCommit(true);

        // Test unchecked exception during batch still rolls back and restores autoCommit
        Connection runtimeConn = mock(Connection.class);
        PreparedStatement runtimePs = mock(PreparedStatement.class);
        when(runtimeConn.getAutoCommit()).thenReturn(true);
        when(runtimeConn.isClosed()).thenReturn(false);
        when(runtimeConn.prepareStatement(anyString())).thenReturn(runtimePs);
        doThrow(new IllegalStateException("unexpected")).when(runtimePs).addBatch();

        assertThrows(IllegalStateException.class,
                () -> new InsertPlayersBatchSQLiteQuery(TABLE, List.of(bot("BotC", false))).execute(runtimeConn));
        verify(runtimeConn).rollback();
        verify(runtimeConn).setAutoCommit(true);
    }

    @Test
    @DisplayName("Proxy sync sanitizes table name against SQL injection and caches table DDL")
    void testProxySyncSanitizationAndSingleDdlCaching() throws Exception {
        db.saveFakePlayer(bot("Survivor", true));
        db.sendProxySyncData("survival-server-01", "survival-server-01", 5, 12);
        db.sendProxySyncData("evil`; DROP TABLE `" + TABLE + "`; --", "evil-node", 1, 2);
        db.flushPendingOperations();

        // Main table must survive SQLi attempt untouched
        assertTrue(db.loadFakePlayer("Survivor").isPresent());
        assertTrue(db.isProxyTableInitialized("proxy_sync_survival-server-01"));

        // Second sync reuses cached DDL flag and updates counts
        db.sendProxySyncData("survival-server-01", "survival-server-01", 8, 9);
        db.flushPendingOperations();

        try (Connection verifyConn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             PreparedStatement ps = verifyConn.prepareStatement(
                     "SELECT active_bot, deactive_bot FROM `proxy_sync_survival-server-01` WHERE name = ?")) {
            ps.setString(1, "survival-server-01");
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(8, rs.getInt("active_bot"));
                assertEquals(9, rs.getInt("deactive_bot"));
            }
        }

        // Verify createTableIfNotExists=false genuinely skips DDL
        try (Connection verifyConn = DriverManager.getConnection("jdbc:sqlite:" + dbFile)) {
            assertThrows(SQLException.class, () ->
                    new ProxySyncSQLiteQuery("proxy_sync_nonexistent", "node", 1, 1, false).execute(verifyConn));
        }
    }

    @Test
    @DisplayName("Malformed database rows are skipped instead of aborting full player loads")
    void testMalformedRowResilience() throws Exception {
        db.saveFakePlayer(bot("ValidOne", false));
        db.saveFakePlayer(bot("ValidTwo", true));
        db.flushPendingOperations();

        // Inject a malformed UUID row directly into SQLite
        try (Connection rawConn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement stmt = rawConn.createStatement()) {
            stmt.execute("INSERT INTO `" + TABLE + "` (name, uuid, world, x, y, z, yaw, pitch, is_active) " +
                    "VALUES ('BrokenBot', 'not-a-uuid', 'botworld', 0, 64, 0, 0, 0, 0);");
        }

        Collection<FakePlayerData> all = db.loadAllPlayers();
        assertEquals(2, all.size());
        assertEquals(1, db.loadInactivePlayers().size());
        assertTrue(db.loadFakePlayer("BrokenBot").isEmpty());
    }

    @Test
    @DisplayName("setup() propagates IllegalStateException on failure and closed manager never throws NPE")
    void testLifecycleErrorPropagationAndDrainOnClose() {
        // Opening a directory as a SQLite DB file must fail with IllegalStateException
        SQLiteDatabaseManager broken = new SQLiteDatabaseManager(tempDir.toString(), TABLE);
        assertThrows(IllegalStateException.class, broken::setup);

        // Operations on failed/uninitialized manager must never throw NPE
        assertDoesNotThrow(() -> broken.saveFakePlayer(bot("NoCrash", false)));
        assertTrue(broken.loadFakePlayer("NoCrash").isEmpty());
        assertTrue(broken.loadAllPlayers().isEmpty());
        assertTrue(broken.loadInactivePlayers().isEmpty());
        assertEquals(0, broken.getActiveBotCount());
        assertEquals(0, broken.getInactiveBotCount());
        assertDoesNotThrow(() -> broken.deleteFakePlayer("NoCrash"));
        assertDoesNotThrow(broken::resetAllActiveFlags);

        // Pending writes must drain cleanly before close() completes
        db.saveFakePlayer(bot("PersistedBeforeClose", true));
        db.close();

        // Post-close calls must be safe no-ops
        assertDoesNotThrow(() -> db.saveFakePlayer(bot("AfterClose", false)));
        assertTrue(db.loadAllPlayers().isEmpty());

        // Re-open the same file and confirm drained write survived shutdown
        SQLiteDatabaseManager reopened = new SQLiteDatabaseManager(dbFile.toString(), TABLE);
        try {
            reopened.setup();
            Optional<FakePlayerData> loaded = reopened.loadFakePlayer("PersistedBeforeClose");
            assertTrue(loaded.isPresent());
            assertTrue(loaded.get().isActive());
        } finally {
            reopened.close();
        }
    }
}
