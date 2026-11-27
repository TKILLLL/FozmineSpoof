package org.phantam.fozminespoofcore.database.queries;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Resets the {@code is_active} flag to inactive ({@code 0}/{@code false}) for all fake player rows.
 */
public class ResetAllActiveFlagsQuery implements Query<Integer> {

    private final String tableName;

    public ResetAllActiveFlagsQuery(String tableName) {
        this.tableName = tableName;
    }

    @Override
    public Integer execute(Connection connection) throws SQLException {
        String sql = "UPDATE `" + tableName + "` SET is_active = 0 WHERE is_active <> 0 OR is_active IS NULL;";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            return ps.executeUpdate();
        }
    }
}
