package org.phantam.fozminespoofcore.database.queries;

import org.phantam.fozminespoofapi.model.FakePlayerData;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collection;

/**
 * Batch inserts or updates multiple fake player records.
 */
public class InsertPlayersBatchQuery implements Query<Void> {

    private final String tableName;
    private final Collection<FakePlayerData> players;

    public InsertPlayersBatchQuery(String tableName, Collection<FakePlayerData> players) {
        this.tableName = tableName;
        this.players = players;
    }

    @Override
    public Void execute(Connection connection) throws SQLException {
        if (players == null || players.isEmpty()) return null;

        String sql = "INSERT INTO `" + tableName + "`" +
                " (name, uuid, world, x, y, z, yaw, pitch, is_active) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                "ON DUPLICATE KEY UPDATE world=VALUES(world), x=VALUES(x), y=VALUES(y), z=VALUES(z), " +
                "yaw=VALUES(yaw), pitch=VALUES(pitch), is_active=VALUES(is_active);";

        boolean previousAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            int batchSize = 0;
            for (FakePlayerData data : players) {
                if (data == null || data.getName() == null || data.getUuid() == null || data.getWorldName() == null) {
                    continue;
                }
                ps.setString(1, data.getName());
                ps.setString(2, data.getUuid().toString());
                ps.setString(3, data.getWorldName());
                ps.setDouble(4, data.getX());
                ps.setDouble(5, data.getY());
                ps.setDouble(6, data.getZ());
                ps.setFloat(7, data.getYaw());
                ps.setFloat(8, data.getPitch());
                ps.setBoolean(9, data.isActive());
                ps.addBatch();
                batchSize++;
            }
            if (batchSize > 0) {
                ps.executeBatch();
            }
            connection.commit();
        } catch (SQLException | RuntimeException | Error t) {
            try {
                if (!connection.isClosed()) {
                    connection.rollback();
                }
            } catch (SQLException rollbackEx) {
                t.addSuppressed(rollbackEx);
            }
            throw t;
        } finally {
            try {
                if (!connection.isClosed()) {
                    connection.setAutoCommit(previousAutoCommit);
                }
            } catch (SQLException ignored) {
                // Best-effort autoCommit restoration if connection was dropped
            }
        }
        return null;
    }
}