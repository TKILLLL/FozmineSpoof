package org.phantam.fozminespoofcore.database.queries;

import org.bukkit.Bukkit;
import org.phantam.fozminespoofapi.model.FakePlayerData;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Selects a single fake player by name (case-insensitive across MySQL and SQLite).
 */
public class SelectPlayerQuery implements Query<Optional<FakePlayerData>> {

    private final String tableName;
    private final String name;

    public SelectPlayerQuery(String tableName, String name) {
        this.tableName = tableName;
        this.name = name;
    }

    @Override
    public Optional<FakePlayerData> execute(Connection connection) throws SQLException {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String sql = "SELECT * FROM `" + tableName + "` WHERE LOWER(name) = LOWER(?) LIMIT 1;";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    try {
                        return Optional.of(mapResultSet(rs));
                    } catch (IllegalArgumentException | NullPointerException e) {
                        getLogger().log(Level.WARNING,
                                "[SelectPlayerQuery] Malformed row for '" + name + "' in '" + tableName + "': " + e.getMessage());
                        return Optional.empty();
                    }
                }
            }
        }
        return Optional.empty();
    }

    private FakePlayerData mapResultSet(ResultSet rs) throws SQLException {
        String rawUuid = rs.getString("uuid");
        if (rawUuid == null) {
            throw new IllegalArgumentException("UUID column is null");
        }
        return new FakePlayerData.Builder()
                .name(rs.getString("name"))
                .uuid(UUID.fromString(rawUuid))
                .world(rs.getString("world"))
                .location(rs.getDouble("x"), rs.getDouble("y"), rs.getDouble("z"),
                        rs.getFloat("yaw"), rs.getFloat("pitch"))
                .active(rs.getBoolean("is_active"))
                .build();
    }

    private static Logger getLogger() {
        return Bukkit.getServer() != null ? Bukkit.getLogger() : Logger.getLogger("FozmineSpoof");
    }
}