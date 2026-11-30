package org.phantam.fozminespoofcore.utils;

import org.bukkit.Bukkit;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dynamic class loader and version resolver for NMS bridge modules across 1.19.4 to 26.x.
 */
public final class NMSBridgeLoader {

    private static final Pattern BASE_VERSION_PATTERN = Pattern.compile("^(\\d+\\.\\d+(?:\\.\\d+)?)(?:$|[-\\s+].*)");
    private static final Map<String, String> VERSION_MAP;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("1.19.4", "1_19_4");
        map.put("1.20", "1_20_1");
        map.put("1.20.1", "1_20_1");
        map.put("1.20.2", "1_20_2");
        map.put("1.20.3", "1_20_4");
        map.put("1.20.4", "1_20_4");
        map.put("1.20.5", "1_20_6");
        map.put("1.20.6", "1_20_6");
        map.put("1.21", "1_21_1");
        map.put("1.21.1", "1_21_1");
        map.put("1.21.2", "1_21_3");
        map.put("1.21.3", "1_21_3");
        map.put("1.21.4", "1_21_4");
        map.put("1.21.5", "1_21_5");
        map.put("1.21.6", "1_21_8");
        map.put("1.21.7", "1_21_8");
        map.put("1.21.8", "1_21_8");
        map.put("1.21.9", "1_21_10");
        map.put("1.21.10", "1_21_10");
        map.put("1.21.11", "1_21_11");
        map.put("26.1", "26_1_1");
        map.put("26.1.1", "26_1_1");
        map.put("26.1.2", "26_1_1");
        map.put("26.2", "26_2");
        map.put("26.3", "26_3");
        VERSION_MAP = Collections.unmodifiableMap(map);
    }

    private NMSBridgeLoader() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    public static FozminespoofApi loadBridge(Logger logger) {
        String rawVersion = detectMinecraftVersion();
        DebugLogger.log(logger, "NMSBridgeLoader: detected server version '%s'", rawVersion);

        String versionKey = resolveVersionKey(rawVersion);

        if (versionKey == null) {
            logger.log(Level.SEVERE, "[NMSBridgeLoader] Unsupported Minecraft version: " + rawVersion);
            logger.log(Level.SEVERE, "[NMSBridgeLoader] Supported versions: " + VERSION_MAP.keySet());
            return null;
        }

        String className = "org.phantam.fozminespoofv" + versionKey + ".NMSBridge_v" + versionKey;
        try {
            Class<?> clazz = Class.forName(className);
            Object instance = clazz.getDeclaredConstructor().newInstance();

            if (instance instanceof FozminespoofApi api) {
                logger.log(Level.INFO, "[NMSBridgeLoader] Successfully loaded bridge for version: " + rawVersion + " (Using " + versionKey + ")");
                return api;
            }
            logger.log(Level.SEVERE, "[NMSBridgeLoader] Class " + className + " does not implement FozminespoofApi.");
        } catch (Exception | LinkageError e) {
            logger.log(Level.SEVERE, "[NMSBridgeLoader] Failed to load bridge " + className + ": " + e.getMessage(), e);
        }
        return null;
    }

    private static String detectMinecraftVersion() {
        try {
            String mcVersion = Bukkit.getServer().getMinecraftVersion();
            if (mcVersion != null && !mcVersion.isBlank()) {
                return mcVersion.trim();
            }
        } catch (NoSuchMethodError | UnsupportedOperationException ignored) {
            // Non-Paper Spigot/CraftBukkit server: fall back to Bukkit version string
        }

        try {
            String bukkitVersion = Bukkit.getBukkitVersion();
            if (bukkitVersion != null && !bukkitVersion.isBlank()) {
                int dashIndex = bukkitVersion.indexOf('-');
                return (dashIndex > 0 ? bukkitVersion.substring(0, dashIndex) : bukkitVersion).trim();
            }
        } catch (Exception ignored) {
            // Fallback below
        }
        return null;
    }

    public static String resolveVersionKey(String rawVersion) {
        if (rawVersion == null || rawVersion.isBlank()) {
            return null;
        }

        String trimmed = rawVersion.trim();
        String exact = VERSION_MAP.get(trimmed);
        if (exact != null) {
            return exact;
        }

        Matcher matcher = BASE_VERSION_PATTERN.matcher(trimmed);
        if (matcher.matches()) {
            return VERSION_MAP.get(matcher.group(1));
        }

        return null;
    }
}