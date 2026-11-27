package org.phantam.fozminespoofcore.database.queries;

import org.bukkit.Bukkit;
import org.phantam.fozminespoofapi.model.FakePlayerData;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Selects all inactive fake players (is_active = 0), skipping malformed rows safely.
 */
public class SelectInactivePlayersQuery implements Query<Collection<FakePlayerData>> {

    private final String tableName;

    public SelectInactivePlayersQuery(String tableName) {
        this.tableName = tableName;
    }

    @Override
    public Collection<FakePlayerData> execute(Connection connection) throws SQLException {
        String sql = "SELECT * FROM `" + tableName + "` WHERE is_active = 0;";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            try (ResultSet rs = ps.executeQuery()) {
                Collection<FakePlayerData> list = new ArrayList<>();
                while (rs.next()) {
                    try {
                        list.add(mapResultSet(rs));
                    } catch (IllegalArgumentException | NullPointerException e) {
                        getLogger().log(Level.WARNING,
                                "[SelectInactivePlayersQuery] Skipping malformed row in '" + tableName + "': " + e.getMessage());
                    }
                }
                return Collections.unmodifiableCollection(list);
            }
        }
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
                .active(rs.getInt("is_active") == 1)
                .build();
    }

    private static Logger getLogger() {
        return Bukkit.getServer() != null ? Bukkit.getLogger() : Logger.getLogger("FozmineSpoof");
    }
}