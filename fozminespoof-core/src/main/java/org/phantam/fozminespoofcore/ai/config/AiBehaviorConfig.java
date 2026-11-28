package org.phantam.fozminespoofcore.ai.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.config.AiConfig;

import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Thread-safe configuration loader for {@code ai-behavior.yml}.
 */
public class AiBehaviorConfig {

    static final String RESOURCE_NAME = "ai-behavior.yml";
    static final String PLACEHOLDER_API_KEY = "YOUR_API_KEY_HERE";
    static final String DEFAULT_PROVIDER = "GEMINI";
    static final String DEFAULT_DATA_DIRECTORY = "data";

    static final int MIN_BANK_CAPACITY = 5000;
    static final int MAX_BANK_CAPACITY = 10000;
    static final int DEFAULT_BANK_CAPACITY = 8000;

    static final int MIN_MOTION_CLIP_TICKS = 10;
    static final int MAX_MOTION_CLIP_TICKS = 20;
    static final int DEFAULT_MOTION_CLIP_TICKS = 15;

    static final int MIN_FLUSH_INTERVAL_TICKS = 10;
    static final int MAX_FLUSH_INTERVAL_TICKS = 20;
    static final int DEFAULT_FLUSH_INTERVAL_TICKS = 15;

    private static final Set<String> RECOGNIZED_PROVIDERS = Set.of(
            "GEMINI", "GOOGLE", "OPENAI", "GPT", "GROQ",
            "CUSTOM", "CUSTOM-LOCAL", "LOCAL", "OLLAMA", "LMSTUDIO", "VLLM"
    );

    private final JavaPlugin plugin;
    private final File dataFolder;
    private final Logger logger;
    private final AiConfig fallbackAiConfig;
    private final File file;

    private volatile boolean enabled = false;

    // api
    private volatile String provider = DEFAULT_PROVIDER;
    private volatile boolean rawProviderBlank = false;
    private volatile String apiKey = "";
    private volatile boolean inheritChatAiCredentials = true;
    private volatile String endpoint = "";
    private volatile String model = "";
    private volatile int timeoutSeconds = 15;
    private volatile int maxTokens = 1024;
    private volatile double temperature = 0.3;
    private volatile int maxRequestsPerMinute = 15;

    // collector
    private volatile boolean collectorEnabled = true;
    private volatile int sampleIntervalTicks = 2;
    private volatile long afkThresholdMs = 3000L;
    private volatile int maxPingMs = 200;
    private volatile int bankCapacity = DEFAULT_BANK_CAPACITY;
    private volatile int motionClipTicks = DEFAULT_MOTION_CLIP_TICKS;
    private volatile int flushIntervalSeconds = 60;
    private volatile String dataDirectory = DEFAULT_DATA_DIRECTORY;

    // learning
    private volatile boolean learningEnabled = true;
    private volatile int learningIntervalSeconds = 180;
    private volatile int minNewSamples = 150;
    private volatile int maxChatSamplesPerBatch = 40;
    private volatile int maxCommandSamplesPerBatch = 30;

    // dispatcher
    private volatile boolean dispatcherEnabled = true;
    private volatile int dispatcherFlushIntervalTicks = DEFAULT_FLUSH_INTERVAL_TICKS;
    private volatile int maxBotsPerBatch = 16;
    private volatile int minDecisionCooldownTicks = 40;
    private volatile int periodicRefreshTicks = 200;
    private volatile boolean coldStartFallbackEnabled = true;

    // executor
    private volatile int reflexIntervalTicks = 1;
    private volatile double maxYawStepDegrees = 18.0;
    private volatile double maxPitchStepDegrees = 12.0;
    private volatile double walkSpeedBlocksPerTick = 0.215;
    private volatile double sprintSpeedBlocksPerTick = 0.28;
    private volatile boolean allowBlockBreak = false;
    private volatile boolean allowCombatDamage = true;
    private volatile boolean allowChat = true;
    private volatile boolean allowCommands = false;
    private volatile List<String> allowedCommands = List.of("/spawn", "/is", "/home");
    private volatile boolean avoidBotworldGravity = true;
    private volatile List<String> activeWorlds = List.of();

    public AiBehaviorConfig(JavaPlugin plugin, AiConfig fallbackAiConfig) {
        this(plugin, plugin != null ? plugin.getDataFolder() : new File("."),
                plugin != null ? plugin.getLogger() : Logger.getLogger(AiBehaviorConfig.class.getName()),
                fallbackAiConfig);
    }

    public AiBehaviorConfig(File dataFolder, Logger logger, AiConfig fallbackAiConfig) {
        this(null, dataFolder, logger, fallbackAiConfig);
    }

    private AiBehaviorConfig(JavaPlugin plugin, File dataFolder, Logger logger, AiConfig fallbackAiConfig) {
        this.plugin = plugin;
        this.dataFolder = (dataFolder != null) ? dataFolder : new File(".");
        this.logger = (logger != null) ? logger : Logger.getLogger(AiBehaviorConfig.class.getName());
        this.fallbackAiConfig = fallbackAiConfig;
        this.file = new File(this.dataFolder, RESOURCE_NAME);
        this.reload();
    }

    /**
     * Reloads configuration from {@code ai-behavior.yml}, creating the default resource if running inside Bukkit.
     */
    public void reload() {
        try {
            ensureDefaultFileExists();
            YamlConfiguration config = YamlConfiguration.loadConfiguration(file);

            enabled = config.getBoolean("enabled", false);

            // api
            String loadedProvider = config.getString("api.provider");
            rawProviderBlank = loadedProvider == null || loadedProvider.isBlank();
            provider = rawProviderBlank ? DEFAULT_PROVIDER : loadedProvider.trim().toUpperCase(Locale.ROOT);
            apiKey = trimOrEmpty(config.getString("api.api-key", ""));
            inheritChatAiCredentials = config.getBoolean("api.inherit-chat-ai-credentials", true);
            endpoint = trimOrEmpty(config.getString("api.endpoint", ""));
            model = trimOrEmpty(config.getString("api.model", ""));
            timeoutSeconds = Math.max(1, config.getInt("api.timeout-seconds", 15));
            maxTokens = Math.max(1, config.getInt("api.max-tokens", 1024));
            temperature = sanitizeDouble(config.getDouble("api.temperature", 0.3), 0.3, 0.0, 2.0);
            maxRequestsPerMinute = Math.max(1, config.getInt("api.max-requests-per-minute", 15));

            // collector
            collectorEnabled = config.getBoolean("collector.enabled", true);
            sampleIntervalTicks = Math.max(1, config.getInt("collector.sample-interval-ticks", 2));
            afkThresholdMs = Math.max(0L, config.getLong("collector.afk-threshold-ms", 3000L));
            maxPingMs = Math.max(0, config.getInt("collector.max-ping-ms", 200));
            bankCapacity = clampInt(config.getInt("collector.bank-capacity", DEFAULT_BANK_CAPACITY),
                    MIN_BANK_CAPACITY, MAX_BANK_CAPACITY);
            motionClipTicks = clampInt(config.getInt("collector.motion-clip-ticks", DEFAULT_MOTION_CLIP_TICKS),
                    MIN_MOTION_CLIP_TICKS, MAX_MOTION_CLIP_TICKS);
            flushIntervalSeconds = Math.max(1, config.getInt("collector.flush-interval-seconds", 60));
            dataDirectory = trimOrDefault(config.getString("collector.data-directory", DEFAULT_DATA_DIRECTORY),
                    DEFAULT_DATA_DIRECTORY);

            // learning
            learningEnabled = config.getBoolean("learning.enabled", true);
            learningIntervalSeconds = Math.max(1, config.getInt("learning.interval-seconds", 180));
            minNewSamples = Math.max(1, config.getInt("learning.min-new-samples", 150));
            maxChatSamplesPerBatch = Math.max(0, config.getInt("learning.max-chat-samples-per-batch", 40));
            maxCommandSamplesPerBatch = Math.max(0, config.getInt("learning.max-command-samples-per-batch", 30));

            // dispatcher
            dispatcherEnabled = config.getBoolean("dispatcher.enabled", true);
            dispatcherFlushIntervalTicks = clampInt(
                    config.getInt("dispatcher.flush-interval-ticks", DEFAULT_FLUSH_INTERVAL_TICKS),
                    MIN_FLUSH_INTERVAL_TICKS, MAX_FLUSH_INTERVAL_TICKS);
            maxBotsPerBatch = Math.max(1, config.getInt("dispatcher.max-bots-per-batch", 16));
            minDecisionCooldownTicks = Math.max(0, config.getInt("dispatcher.min-decision-cooldown-ticks", 40));
            periodicRefreshTicks = Math.max(1, config.getInt("dispatcher.periodic-refresh-ticks", 200));
            coldStartFallbackEnabled = config.getBoolean("dispatcher.cold-start-fallback-enabled", true);

            // executor
            reflexIntervalTicks = Math.max(1, config.getInt("executor.reflex-interval-ticks", 1));
            maxYawStepDegrees = sanitizePositive(config.getDouble("executor.max-yaw-step-degrees", 18.0), 18.0);
            maxPitchStepDegrees = sanitizePositive(config.getDouble("executor.max-pitch-step-degrees", 12.0), 12.0);
            walkSpeedBlocksPerTick = sanitizePositive(config.getDouble("executor.walk-speed-blocks-per-tick", 0.215), 0.215);
            sprintSpeedBlocksPerTick = sanitizePositive(config.getDouble("executor.sprint-speed-blocks-per-tick", 0.28), 0.28);
            allowBlockBreak = config.getBoolean("executor.allow-block-break", false);
            allowCombatDamage = config.getBoolean("executor.allow-combat-damage", true);
            allowChat = config.getBoolean("executor.allow-chat", true);
            allowCommands = config.getBoolean("executor.allow-commands", false);
            List<String> loadedCommands = config.isList("executor.allowed-commands")
                    ? config.getStringList("executor.allowed-commands")
                    : List.of("/spawn", "/is", "/home");
            allowedCommands = sanitizeStringList(loadedCommands);
            avoidBotworldGravity = config.getBoolean("executor.avoid-botworld-gravity", true);
            activeWorlds = sanitizeStringList(config.getStringList("executor.active-worlds"));

            DebugLogger.log(logger, "AiBehaviorConfig: reloaded. Enabled=%s, Provider=%s, BankCapacity=%d, ClipTicks=%d",
                    enabled, getEffectiveProvider(), bankCapacity, motionClipTicks);
        } catch (Exception e) {
            logger.severe("[AiBehaviorConfig] Failed to load ai-behavior.yml: " + e.getMessage());
        }
    }

    private void ensureDefaultFileExists() {
        if (!dataFolder.exists()) {
            dataFolder.mkdirs();
        }
        if (!file.exists() && plugin != null) {
            plugin.saveResource(RESOURCE_NAME, false);
        }
    }

    /**
     * Resolves the data storage directory under the plugin data folder.
     */
    public Path resolveDataDirectory() {
        String dir = dataDirectory;
        if (dir == null || dir.isBlank()) {
            dir = DEFAULT_DATA_DIRECTORY;
        }
        return dataFolder.toPath().resolve(dir).normalize();
    }

    /**
     * Returns true if an effective non-placeholder API key is available (directly or via inheritance).
     */
    public boolean hasConfiguredApiKey() {
        return !getEffectiveApiKey().isEmpty();
    }

    /**
     * Returns the API key configured directly in {@code ai-behavior.yml}, or falls back to
     * {@code fallbackAiConfig} if blank/placeholder and {@code inherit-chat-ai-credentials} is enabled.
     */
    public String getEffectiveApiKey() {
        String own = apiKey;
        if (isValidKey(own)) {
            return own.trim();
        }
        if (inheritChatAiCredentials && fallbackAiConfig != null && fallbackAiConfig.hasConfiguredApiKey()) {
            String fallbackKey = fallbackAiConfig.getApiKey();
            return isValidKey(fallbackKey) ? fallbackKey.trim() : "";
        }
        return "";
    }

    /**
     * Returns the normalized effective provider name ({@code GEMINI}, {@code OPENAI}, {@code GROQ}, {@code CUSTOM},
     * or the uppercased configured value if unrecognized).
     */
    public String getEffectiveProvider() {
        String normalizedOwn = normalizeProvider(provider);
        if ("CUSTOM".equals(normalizedOwn)) {
            return "CUSTOM";
        }
        if (isValidKey(apiKey)) {
            return normalizedOwn;
        }
        if (inheritChatAiCredentials && fallbackAiConfig != null) {
            if (rawProviderBlank || fallbackAiConfig.hasConfiguredApiKey()) {
                return normalizeProvider(fallbackAiConfig.getModelProvider());
            }
        }
        return normalizedOwn;
    }

    /**
     * Returns the effective endpoint URL, falling back to {@code fallbackAiConfig} custom URL when applicable.
     */
    public String getEffectiveEndpoint() {
        String own = endpoint;
        if (own != null && !own.isBlank()) {
            return own.trim();
        }
        if (inheritChatAiCredentials && fallbackAiConfig != null && "CUSTOM".equals(getEffectiveProvider())) {
            AiConfig.CustomProviderConfig custom = fallbackAiConfig.getCustomConfig();
            if (custom != null && custom.apiUrl() != null && !custom.apiUrl().isBlank()) {
                return custom.apiUrl().trim();
            }
        }
        return "";
    }

    /**
     * Returns the effective model name, falling back to {@code fallbackAiConfig} when inheriting matching provider credentials.
     */
    public String getEffectiveModel() {
        String own = model;
        if (own != null && !own.isBlank()) {
            return own.trim();
        }
        if (inheritChatAiCredentials && fallbackAiConfig != null) {
            String effProvider = getEffectiveProvider();
            String fallbackProvider = normalizeProvider(fallbackAiConfig.getModelProvider());
            if (effProvider.equals(fallbackProvider)) {
                String activeModel = fallbackAiConfig.getActiveModelName();
                if (activeModel != null && !activeModel.isBlank()) {
                    return activeModel.trim();
                }
            }
        }
        return "";
    }

    /**
     * Collects actionable startup/reload diagnostics without ever exposing API keys.
     */
    public List<String> collectDiagnostics() {
        List<String> warnings = new ArrayList<>();
        if (!enabled) {
            if (isValidKey(apiKey)) {
                warnings.add("ai-behavior.yml has api.api-key configured, but AI behavior engine is INACTIVE because enabled=false.");
            }
            return Collections.unmodifiableList(warnings);
        }

        String rawProv = provider != null ? provider.trim().toUpperCase(Locale.ROOT) : DEFAULT_PROVIDER;
        if (!RECOGNIZED_PROVIDERS.contains(rawProv)) {
            warnings.add("Unknown api.provider '" + rawProv
                    + "' in ai-behavior.yml (expected GEMINI, OPENAI, GROQ, or CUSTOM).");
        }

        String effProvider = getEffectiveProvider();
        boolean isCloud = "GEMINI".equals(effProvider) || "OPENAI".equals(effProvider) || "GROQ".equals(effProvider);
        if (isCloud && !hasConfiguredApiKey()) {
            warnings.add("AI behavior engine is enabled (provider=" + effProvider
                    + "), but no valid API key is configured in ai-behavior.yml"
                    + (inheritChatAiCredentials ? " or inherited from chats/ai-chat-bot.yml." : "."));
        }

        if ("CUSTOM".equals(effProvider)) {
            String effEndpoint = getEffectiveEndpoint();
            if (!isValidHttpUri(effEndpoint)) {
                warnings.add("ai-behavior.yml api.provider is CUSTOM, but api.endpoint ('" + effEndpoint
                        + "') is blank or not a valid http/https URI.");
            }
            String effModel = getEffectiveModel();
            if (effModel.isBlank()) {
                warnings.add("ai-behavior.yml api.provider is CUSTOM, but api.model is blank.");
            }
        }

        return Collections.unmodifiableList(warnings);
    }

    private static boolean isValidKey(String key) {
        if (key == null) {
            return false;
        }
        String trimmed = key.trim();
        return !trimmed.isEmpty() && !PLACEHOLDER_API_KEY.equalsIgnoreCase(trimmed);
    }

    private static String normalizeProvider(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PROVIDER;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "GEMINI", "GOOGLE" -> "GEMINI";
            case "OPENAI", "GPT" -> "OPENAI";
            case "GROQ" -> "GROQ";
            case "CUSTOM", "CUSTOM-LOCAL", "LOCAL", "OLLAMA", "LMSTUDIO", "VLLM" -> "CUSTOM";
            default -> upper;
        };
    }

    private static boolean isValidHttpUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            return scheme != null
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && uri.getHost() != null
                    && !uri.getHost().isBlank();
        } catch (Exception e) {
            return false;
        }
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double sanitizeDouble(double value, double fallback, double min, double max) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static double sanitizePositive(double value, double fallback) {
        return (Double.isFinite(value) && value > 0.0) ? value : fallback;
    }

    private static String trimOrEmpty(String value) {
        return value != null ? value.trim() : "";
    }

    private static String trimOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static List<String> sanitizeStringList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> result = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                result.add(item.trim());
            }
        }
        return Collections.unmodifiableList(result);
    }

    // --- Getters ---

    public boolean isEnabled() { return enabled; }

    /**
     * Updates the in-memory enabled flag at runtime (e.g. via {@code /spoof ai toggle}).
     * Subsequent {@link #reload()} calls restore the value from {@code ai-behavior.yml}.
     */
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getProvider() { return provider; }
    public String getApiKey() { return apiKey; }
    public boolean isInheritChatAiCredentials() { return inheritChatAiCredentials; }
    public String getEndpoint() { return endpoint; }
    public String getModel() { return model; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public int getMaxTokens() { return maxTokens; }
    public double getTemperature() { return temperature; }
    public int getMaxRequestsPerMinute() { return maxRequestsPerMinute; }

    public boolean isCollectorEnabled() { return collectorEnabled; }
    public int getSampleIntervalTicks() { return sampleIntervalTicks; }
    public long getAfkThresholdMs() { return afkThresholdMs; }
    public int getMaxPingMs() { return maxPingMs; }
    public int getBankCapacity() { return bankCapacity; }
    public int getMotionClipTicks() { return motionClipTicks; }
    public int getFlushIntervalSeconds() { return flushIntervalSeconds; }
    public String getDataDirectory() { return dataDirectory; }

    public boolean isLearningEnabled() { return learningEnabled; }
    public int getLearningIntervalSeconds() { return learningIntervalSeconds; }
    public int getMinNewSamples() { return minNewSamples; }
    public int getMaxChatSamplesPerBatch() { return maxChatSamplesPerBatch; }
    public int getMaxCommandSamplesPerBatch() { return maxCommandSamplesPerBatch; }

    public boolean isDispatcherEnabled() { return dispatcherEnabled; }
    public int getDispatcherFlushIntervalTicks() { return dispatcherFlushIntervalTicks; }
    public int getMaxBotsPerBatch() { return maxBotsPerBatch; }
    public int getMinDecisionCooldownTicks() { return minDecisionCooldownTicks; }
    public int getPeriodicRefreshTicks() { return periodicRefreshTicks; }
    public boolean isColdStartFallbackEnabled() { return coldStartFallbackEnabled; }

    public int getReflexIntervalTicks() { return reflexIntervalTicks; }
    public double getMaxYawStepDegrees() { return maxYawStepDegrees; }
    public double getMaxPitchStepDegrees() { return maxPitchStepDegrees; }
    public double getWalkSpeedBlocksPerTick() { return walkSpeedBlocksPerTick; }
    public double getSprintSpeedBlocksPerTick() { return sprintSpeedBlocksPerTick; }
    public boolean isAllowBlockBreak() { return allowBlockBreak; }
    public boolean isAllowCombatDamage() { return allowCombatDamage; }
    public boolean isAllowChat() { return allowChat; }
    public boolean isAllowCommands() { return allowCommands; }
    public List<String> getAllowedCommands() { return allowedCommands; }
    public boolean isAvoidBotworldGravity() { return avoidBotworldGravity; }
    public List<String> getActiveWorlds() { return activeWorlds; }
}
