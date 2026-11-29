package org.phantam.fozminespoofcore.config;

import org.bukkit.configuration.file.FileConfiguration;
import org.phantam.fozminespoofcore.utils.Range;

import java.util.Locale;

/**
 * Configuration holder for the chat system.
 * <p>
 * Parses ranges (e.g., "2.5-5.0") into randomized values with exact tick/ms precision.
 * </p>
 *
 * @author Phantam
 * @version 2.0.0
 */
public class ChatConfig {

    private final boolean enabled;
    private final int minRealPlayers;
    private final String translationTarget;
    private final boolean explicitTranslationTarget;
    private final String fallbackLanguage;
    private final boolean explicitFallbackLanguage;
    private final String translationProvider;
    private final String translationApiKey;
    private final String intervalMinutesStr;
    private final String botsPerIntervalStr;
    private final String delayBetweenBotsSecondsStr;
    private final String mode;

    /**
     * Constructs a ChatConfig from the given FileConfiguration.
     *
     * @param config the Bukkit configuration
     */
    public ChatConfig(FileConfiguration config) {
        this.enabled = config.getBoolean("chat-system.enable", config.getBoolean("chat-system.enabled", false));
        String rawMode = config.getString("chat-system.mode", "normal");
        this.mode = (rawMode != null && !rawMode.isBlank()) ? rawMode.trim() : "normal";
        this.minRealPlayers = Math.max(0, config.getInt("chat-system.min-real-players", 1));

        this.explicitTranslationTarget = config.contains("chat-system.translation-target");
        String rawTarget = config.getString("chat-system.translation-target", "auto");
        this.translationTarget = (rawTarget != null && !rawTarget.isBlank()) ? rawTarget.trim() : "auto";

        this.explicitFallbackLanguage = config.contains("chat-system.fallback-language");
        String rawFallback = config.getString("chat-system.fallback-language", "en");
        this.fallbackLanguage = (rawFallback != null && !rawFallback.isBlank())
                ? rawFallback.trim().toLowerCase(Locale.ROOT) : "en";

        String rawProvider = config.getString("chat-system.translation-provider", "google");
        this.translationProvider = (rawProvider != null && !rawProvider.isBlank()) ? rawProvider.trim() : "google";
        String rawKey = config.getString("chat-system.translation-api-key", "");
        this.translationApiKey = rawKey != null ? rawKey.trim() : "";

        this.intervalMinutesStr = config.getString("chat-system.interval-minutes", "6-14");
        this.botsPerIntervalStr = config.getString("chat-system.bots-per-interval", "1-2");
        this.delayBetweenBotsSecondsStr = config.getString("chat-system.delay-between-bots-seconds", "4-9");
    }

    // --- Getters ---

    public boolean isEnabled() { return enabled; }
    public String getMode() { return mode; }
    public boolean isAiMode() { return "ai".equalsIgnoreCase(mode); }
    public boolean isRecognizedMode() { return "ai".equalsIgnoreCase(mode) || "normal".equalsIgnoreCase(mode); }

    public int getMinRealPlayers() {
        return minRealPlayers;
    }

    public String getTranslationTarget() {
        return translationTarget;
    }

    public boolean hasExplicitTranslationTarget() {
        return explicitTranslationTarget;
    }

    public String getFallbackLanguage() {
        return fallbackLanguage;
    }

    public boolean hasExplicitFallbackLanguage() {
        return explicitFallbackLanguage;
    }

    public boolean isTranslationAutoMode() {
        return "auto".equalsIgnoreCase(translationTarget);
    }

    public boolean isTranslationDisabled() {
        return translationTarget == null || translationTarget.isBlank() || "none".equalsIgnoreCase(translationTarget);
    }

    public String getTranslationProvider() {
        return translationProvider;
    }

    public String getTranslationApiKey() {
        return translationApiKey;
    }

    public long getRandomIntervalTicks() {
        Range range = Range.parse(intervalMinutesStr, 6.0, 14.0);
        double minutes = range.getRandomValue();
        double seconds = Math.max(0.05, minutes * 60.0);
        return Math.max(1L, (long) (seconds * 20.0));
    }

    public int getRandomBotsPerInterval() {
        Range range = Range.parse(botsPerIntervalStr, 1.0, 2.0);
        return Math.max(0, range.getRandomIntInclusive());
    }

    public long getRandomDelayTicks() {
        Range range = Range.parse(delayBetweenBotsSecondsStr, 4.0, 9.0);
        return range.getRandomTicks();
    }
}
