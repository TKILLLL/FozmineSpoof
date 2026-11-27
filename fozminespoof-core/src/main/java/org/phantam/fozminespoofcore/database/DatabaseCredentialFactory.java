package org.phantam.fozminespoofcore.database;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.util.Locale;
import java.util.Set;

/**
 * Factory for creating database credentials and sanitising table/identifier names.
 */
public final class DatabaseCredentialFactory {

    public static final String DEFAULT_TABLE_NAME = "fozminespoof";
    public static final String DEFAULT_BUNGEE_NAME = "default";
    private static final int MAX_IDENTIFIER_LENGTH = 64;
    private static final String PROXY_SYNC_PREFIX = "proxy_sync_";
    private static final int MAX_BUNGEE_SUFFIX_LENGTH = MAX_IDENTIFIER_LENGTH - PROXY_SYNC_PREFIX.length();

    private static final Set<String> RESERVED_SQL_KEYWORDS = Set.of(
            "add", "all", "alter", "and", "as", "asc", "between", "by", "case", "check",
            "column", "commit", "constraint", "create", "cross", "database", "default",
            "delete", "desc", "distinct", "drop", "else", "end", "exists", "false",
            "foreign", "from", "full", "group", "having", "in", "index", "inner",
            "insert", "into", "is", "join", "key", "left", "like", "limit", "not",
            "null", "offset", "on", "or", "order", "outer", "primary", "references",
            "right", "rollback", "schema", "select", "set", "table", "then", "to",
            "transaction", "trigger", "true", "union", "unique", "update", "user",
            "users", "using", "values", "view", "when", "where", "with"
    );

    private DatabaseCredentialFactory() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Sanitises a table name to contain only alphanumeric characters and underscores,
     * rejecting empty, digit-leading, or reserved SQL keyword names.
     *
     * @param rawName raw table name
     * @return sanitised table name, or {@code "fozminespoof"} if invalid
     */
    public static String getSafeTableName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return DEFAULT_TABLE_NAME;
        }
        String sanitized = rawName.replaceAll("[^a-zA-Z0-9_]", "");
        if (sanitized.isEmpty()) {
            return DEFAULT_TABLE_NAME;
        }
        if (sanitized.length() > MAX_IDENTIFIER_LENGTH) {
            sanitized = sanitized.substring(0, MAX_IDENTIFIER_LENGTH);
        }
        if (Character.isDigit(sanitized.charAt(0))) {
            return DEFAULT_TABLE_NAME;
        }
        if (RESERVED_SQL_KEYWORDS.contains(sanitized.toLowerCase(Locale.ROOT))) {
            return DEFAULT_TABLE_NAME;
        }
        // No debug log here to avoid classloader issues.
        return sanitized;
    }

    /**
     * Sanitises a Bungee/proxy node name to contain only {@code [a-zA-Z0-9_-]}.
     *
     * @param bungeeName raw bungee/proxy cluster name
     * @return sanitised name, or {@code "default"} if null/empty after sanitization
     */
    public static String sanitizeBungeeName(String bungeeName) {
        if (bungeeName == null || bungeeName.isBlank()) {
            return DEFAULT_BUNGEE_NAME;
        }
        String sanitized = bungeeName.replaceAll("[^a-zA-Z0-9_-]", "");
        if (sanitized.isEmpty()) {
            return DEFAULT_BUNGEE_NAME;
        }
        if (sanitized.length() > MAX_BUNGEE_SUFFIX_LENGTH) {
            sanitized = sanitized.substring(0, MAX_BUNGEE_SUFFIX_LENGTH);
        }
        return sanitized;
    }

    /**
     * Builds a safe proxy sync table name ({@code proxy_sync_<sanitizedBungeeName>}).
     *
     * @param bungeeName raw bungee/proxy cluster name
     * @return sanitised proxy sync table name
     */
    public static String getSafeProxySyncTableName(String bungeeName) {
        return PROXY_SYNC_PREFIX + sanitizeBungeeName(bungeeName);
    }

    /**
     * Creates database credentials from the plugin's configuration.
     *
     * @param plugin the plugin instance
     * @return a DatabaseCredentials record
     */
    public static DatabaseCredentials createCredentials(JavaPlugin plugin) {
        FileConfiguration config = plugin.getConfig();
        String host = config.getString("Database.host", "localhost");
        int port = config.getInt("Database.port", 3306);
        String database = config.getString("Database.database", "minecraft");
        String user = config.getString("Database.user", "root");

        DebugLogger.log(plugin.getLogger(),
                "DatabaseCredentialFactory: credentials: host=%s, port=%d, database=%s, user=%s",
                host, port, database, user);

        return new DatabaseCredentials(host, port, database, user, config.getString("Database.password", ""));
    }

    /**
     * Data record for database connection credentials.
     *
     * @param host     database host
     * @param port     database port
     * @param database database name
     * @param user     username
     * @param password password
     */
    public record DatabaseCredentials(String host, int port, String database, String user, String password) {
    }
}