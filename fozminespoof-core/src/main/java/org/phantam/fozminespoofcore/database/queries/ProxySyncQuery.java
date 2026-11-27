package org.phantam.fozminespoofcore.database.queries;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Inserts or updates proxy sync data for MySQL databases.
 * Sanitises and quotes table identifiers to prevent SQL injection while supporting hyphenated names.
 */
public class ProxySyncQuery implements Query<Void> {

    private static final String FALLBACK_TABLE = "proxy_sync_default";
    private static final int MAX_TABLE_LENGTH = 64;

    private final String tableName;
    private final String serverNodeName;
    private final int activeCount;
    private final int inactiveCount;
    private final boolean createTableIfNotExists;

    public ProxySyncQuery(String tableName, String serverNodeName, int activeCount, int inactiveCount) {
        this(tableName, serverNodeName, activeCount, inactiveCount, true);
    }

    public ProxySyncQuery(String tableName, String serverNodeName, int activeCount, int inactiveCount,
                          boolean createTableIfNotExists) {
        this.tableName = sanitizeTableName(tableName);
        this.serverNodeName = (serverNodeName == null || serverNodeName.isBlank()) ? "default" : serverNodeName;
        this.activeCount = activeCount;
        this.inactiveCount = inactiveCount;
        this.createTableIfNotExists = createTableIfNotExists;
    }

    private static String sanitizeTableName(String rawTableName) {
        if (rawTableName == null || rawTableName.isBlank()) {
            return FALLBACK_TABLE;
        }
        String sanitized = rawTableName.replaceAll("[^a-zA-Z0-9_-]", "");
        if (sanitized.isEmpty()) {
            return FALLBACK_TABLE;
        }
        if (sanitized.length() > MAX_TABLE_LENGTH) {
            sanitized = sanitized.substring(0, MAX_TABLE_LENGTH);
        }
        return sanitized;
    }

    @Override
    public Void execute(Connection connection) throws SQLException {
        if (createTableIfNotExists) {
            String createSql = "CREATE TABLE IF NOT EXISTS `" + tableName + "` " +
                    "(`name` VARCHAR(64) NOT NULL PRIMARY KEY, `active_bot` INT DEFAULT 0, `deactive_bot` INT DEFAULT 0);";
            try (PreparedStatement ps = connection.prepareStatement(createSql)) {
                ps.execute();
            }
        }

        String sql = "INSERT INTO `" + tableName + "` (`name`, `active_bot`, `deactive_bot`) VALUES (?, ?, ?) " +
                "ON DUPLICATE KEY UPDATE `active_bot` = VALUES(`active_bot`), `deactive_bot` = VALUES(`deactive_bot`);";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, serverNodeName);
            ps.setInt(2, activeCount);
            ps.setInt(3, inactiveCount);
            ps.executeUpdate();
        }
        return null;
    }
}