package org.phantam.fozminespoofcore.ai.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.Range;

import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Thread-safe configuration loader for {@code ai-config.yml} (with graceful legacy fallback
 * to {@code ai-behavior.yml} when {@code ai-config.yml} does not yet exist on disk).
 */
public class AiBehaviorConfig {

    public static final String RESOURCE_NAME = "ai-config.yml";
    static final String LEGACY_RESOURCE_NAME = "ai-behavior.yml";
    static final String PLACEHOLDER_API_KEY = "YOUR_API_KEY_HERE";
    static final String DEFAULT_PROVIDER = "GEMINI";
    static final String DEFAULT_MODEL = "gemini-2.5-flash-lite";
    static final String DEFAULT_DATA_DIRECTORY = "data";

    static final int MIN_BANK_CAPACITY = 5000;
    static final int MAX_BANK_CAPACITY = 10000;
    static final int DEFAULT_BANK_CAPACITY = 8000;

    static final int MIN_MOTION_CLIP_TICKS = 10;
    static final int MAX_MOTION_CLIP_TICKS = 20;
    static final int DEFAULT_MOTION_CLIP_TICKS = 15;

    static final int MIN_FLUSH_INTERVAL_TICKS = 10;
    static final int MAX_FLUSH_INTERVAL_TICKS = 20;
    static final int DEFAULT_FLUSH_INTERVAL_TICKS = 20;

    private static final Set<String> RECOGNIZED_PROVIDERS = Set.of(
            "GEMINI", "GOOGLE", "OPENAI", "GPT", "GROQ",
            "CUSTOM", "CUSTOM-LOCAL", "LOCAL", "OLLAMA", "LMSTUDIO", "VLLM"
    );

    private final JavaPlugin plugin;
    private final File dataFolder;
    private final Logger logger;
    private final AiConfig fallbackAiConfig;
    private final File primaryFile;
    private final File legacyFile;

    private volatile String activeSourceName = RESOURCE_NAME;
    private volatile boolean loadedFromLegacyFile = false;
    private volatile boolean enabled = false;

    // api
    private volatile String provider = DEFAULT_PROVIDER;
    private volatile boolean rawProviderBlank = false;
    private volatile String apiKey = PLACEHOLDER_API_KEY;
    private volatile boolean inheritChatAiCredentials = true;
    private volatile String endpoint = "";
    private volatile String model = DEFAULT_MODEL;
    private volatile int timeoutSeconds = 15;
    private volatile int maxTokens = 2048;
    private volatile double temperature = 0.45;
    private volatile int globalMaxRequestsPerMinute = 12;
    private volatile int maxConcurrentRequests = 2;
    private volatile int maxQueuedRequests = 12;
    private volatile int playerBurstCapacity = 3;
    private volatile int playerRefillPerMinute = 4;

    // worlds
    private volatile boolean autoDistribute = true;
    private volatile List<String> worldBlacklist = List.of("botworld", "world_the_end");
    private volatile List<String> activeWorlds = List.of();
    private volatile boolean requireLoadedChunks = true;
    private volatile boolean stayInsideLoadedChunks = true;
    private volatile boolean preferNearRealPlayers = true;
    private volatile int minPlayerDistance = 24;
    private volatile int maxPlayerDistance = 110;
    private volatile int placementBatchSize = 2;
    private volatile int placementBatchIntervalTicks = 20;
    private volatile int maxLocationProbesPerTick = 8;
    private volatile double minTpsThreshold = 18.0;
    private volatile boolean rebalanceOnReload = false;

    // survival
    private volatile boolean godMode = false;
    private volatile boolean excludeHelperBot = true;
    private volatile boolean enableHunger = true;
    private volatile boolean enableFallDamage = true;
    private volatile boolean enableMobTargeting = true;
    private volatile boolean autoRespawnOnDeath = true;
    private volatile String respawnDelaySeconds = "4-9";

    // equipment
    private volatile boolean autoEquipArmor = true;
    private volatile boolean autoEquipOffhandShield = true;
    private volatile boolean autoSelectWeapon = true;
    private volatile boolean autoSelectTool = true;
    private volatile boolean autoSelectFood = true;
    private volatile int armorCheckIntervalTicks = 40;
    private volatile int minSlotSwitchCooldownTicks = 10;

    // behavior-weights
    private volatile double combatWeight = 1.0;
    private volatile double gatherWeight = 1.0;
    private volatile double wanderWeight = 1.2;
    private volatile double socializeWeight = 0.8;
    private volatile double fleeWeight = 1.0;
    private volatile double idleWeight = 1.0;

    // chat-integration
    private volatile boolean allowBehaviorChat = true;
    private volatile boolean delegateToChatEngine = true;
    private volatile double behaviorChatChance = 0.12;
    private volatile int minGlobalChatGapSeconds = 25;
    private volatile int perBotChatCooldownSeconds = 90;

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
    private volatile int learningIntervalSeconds = 240;
    private volatile int minNewSamples = 150;
    private volatile int maxChatSamplesPerBatch = 40;
    private volatile int maxCommandSamplesPerBatch = 30;

    // dispatcher
    private volatile boolean dispatcherEnabled = true;
    private volatile int dispatcherFlushIntervalTicks = DEFAULT_FLUSH_INTERVAL_TICKS;
    private volatile int maxBotsPerBatch = 6;
    private volatile int minDecisionCooldownTicks = 100;
    private volatile int periodicRefreshTicks = 400;
    private volatile boolean coldStartFallbackEnabled = true;

    // executor
    private volatile int reflexIntervalTicks = 1;
    private volatile double maxYawStepDegrees = 15.0;
    private volatile double maxPitchStepDegrees = 10.0;
    private volatile double walkSpeedBlocksPerTick = 0.215;
    private volatile double sprintSpeedBlocksPerTick = 0.28;
    private volatile boolean allowBlockBreak = false;
    private volatile boolean allowBlockPlace = true;
    private volatile boolean allowCombatDamage = true;
    private volatile boolean allowCommands = false;
    private volatile List<String> allowedCommands = List.of("/spawn", "/is", "/home");
    private volatile boolean avoidBotworldGravity = true;

    // planning
    private volatile boolean planningEnabled = true;
    private volatile boolean proactiveAutonomy = true;
    private volatile int sequenceMinSteps = 3;
    private volatile int sequenceMaxSteps = 6;
    private volatile String sequenceDurationSeconds = "45-150";
    private volatile int memoryLogSize = 12;
    private volatile boolean allowBuilding = true;
    private volatile boolean allowSurvivalCrafting = true;
    private volatile int buildPlaceIntervalTicks = 14;
    private volatile int resourceScanRadius = 20;

    public AiBehaviorConfig(JavaPlugin plugin) {
        this(plugin, null);
    }

    public AiBehaviorConfig(File dataFolder, Logger logger) {
        this(dataFolder, logger, null);
    }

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
        this.primaryFile = new File(this.dataFolder, RESOURCE_NAME);
        this.legacyFile = new File(this.dataFolder, LEGACY_RESOURCE_NAME);
        this.reload();
    }

    /**
     * Reloads configuration from {@code ai-config.yml} (or legacy {@code ai-behavior.yml} when
     * {@code ai-config.yml} is absent on disk), creating {@code ai-config.yml} when running inside Bukkit
     * and neither file exists yet.
     */
    public void reload() {
        try {
            File targetFile = resolveTargetFileAndSaveDefaultIfNeeded();
            YamlConfiguration config = YamlConfiguration.loadConfiguration(targetFile);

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
            maxTokens = Math.max(1, config.getInt("api.max-tokens", 2048));
            temperature = sanitizeDouble(config.getDouble("api.temperature", 0.45), 0.45, 0.0, 2.0);

            int legacyRpm = config.getInt("api.max-requests-per-minute", 12);
            globalMaxRequestsPerMinute = Math.max(1,
                    config.getInt("api.rate-limiting.global-max-requests-per-minute", legacyRpm));
            maxConcurrentRequests = Math.max(1, config.getInt("api.rate-limiting.max-concurrent-requests", 2));
            maxQueuedRequests = Math.max(0, config.getInt("api.rate-limiting.max-queued-requests", 12));
            playerBurstCapacity = Math.max(1, config.getInt("api.rate-limiting.player-burst-capacity", 3));
            playerRefillPerMinute = Math.max(0, config.getInt("api.rate-limiting.player-refill-per-minute", 4));

            // worlds
            autoDistribute = config.getBoolean("worlds.auto-distribute", true);
            List<String> loadedBlacklist = config.isList("worlds.world-blacklist")
                    ? config.getStringList("worlds.world-blacklist")
                    : List.of("botworld", "world_the_end");
            worldBlacklist = sanitizeStringList(loadedBlacklist);
            if (config.isList("worlds.active-worlds")) {
                activeWorlds = sanitizeStringList(config.getStringList("worlds.active-worlds"));
            } else {
                activeWorlds = sanitizeStringList(config.getStringList("executor.active-worlds"));
            }
            requireLoadedChunks = config.getBoolean("worlds.require-loaded-chunks", true);
            stayInsideLoadedChunks = config.getBoolean("worlds.stay-inside-loaded-chunks", true);
            preferNearRealPlayers = config.getBoolean("worlds.prefer-near-real-players", true);
            minPlayerDistance = Math.max(0, config.getInt("worlds.min-player-distance", 24));
            maxPlayerDistance = Math.max(minPlayerDistance, config.getInt("worlds.max-player-distance", 110));
            placementBatchSize = Math.max(1, config.getInt("worlds.placement-batch-size", 2));
            placementBatchIntervalTicks = Math.max(1, config.getInt("worlds.placement-batch-interval-ticks", 20));
            maxLocationProbesPerTick = Math.max(1, config.getInt("worlds.max-location-probes-per-tick", 8));
            minTpsThreshold = sanitizeDouble(config.getDouble("worlds.min-tps-threshold", 18.0), 18.0, 1.0, 20.0);
            rebalanceOnReload = config.getBoolean("worlds.rebalance-on-reload", false);

            // survival
            godMode = config.getBoolean("survival.god-mode", false);
            excludeHelperBot = config.getBoolean("survival.exclude-helper-bot", true);
            enableHunger = config.getBoolean("survival.enable-hunger", true);
            enableFallDamage = config.getBoolean("survival.enable-fall-damage", true);
            enableMobTargeting = config.getBoolean("survival.enable-mob-targeting", true);
            autoRespawnOnDeath = config.getBoolean("survival.auto-respawn-on-death", true);
            respawnDelaySeconds = trimOrDefault(config.getString("survival.respawn-delay-seconds", "4-9"), "4-9");

            // equipment
            autoEquipArmor = config.getBoolean("equipment.auto-equip-armor", true);
            autoEquipOffhandShield = config.getBoolean("equipment.auto-equip-offhand-shield", true);
            autoSelectWeapon = config.getBoolean("equipment.auto-select-weapon", true);
            autoSelectTool = config.getBoolean("equipment.auto-select-tool", true);
            autoSelectFood = config.getBoolean("equipment.auto-select-food", true);
            armorCheckIntervalTicks = Math.max(1, config.getInt("equipment.armor-check-interval-ticks", 40));
            minSlotSwitchCooldownTicks = Math.max(0, config.getInt("equipment.min-slot-switch-cooldown-ticks", 10));

            // behavior-weights
            combatWeight = sanitizeNonNegative(config.getDouble("behavior-weights.combat", 1.0), 1.0);
            gatherWeight = sanitizeNonNegative(config.getDouble("behavior-weights.gather", 1.0), 1.0);
            wanderWeight = sanitizeNonNegative(config.getDouble("behavior-weights.wander", 1.2), 1.2);
            socializeWeight = sanitizeNonNegative(config.getDouble("behavior-weights.socialize", 0.8), 0.8);
            fleeWeight = sanitizeNonNegative(config.getDouble("behavior-weights.flee", 1.0), 1.0);
            idleWeight = sanitizeNonNegative(config.getDouble("behavior-weights.idle", 1.0), 1.0);

            // chat-integration
            if (config.contains("chat-integration.allow-behavior-chat")) {
                allowBehaviorChat = config.getBoolean("chat-integration.allow-behavior-chat", true);
            } else {
                allowBehaviorChat = config.getBoolean("executor.allow-chat", true);
            }
            delegateToChatEngine = config.getBoolean("chat-integration.delegate-to-chat-engine", true);
            behaviorChatChance = sanitizeDouble(config.getDouble("chat-integration.behavior-chat-chance", 0.12), 0.12, 0.0, 1.0);
            minGlobalChatGapSeconds = Math.max(0, config.getInt("chat-integration.min-global-chat-gap-seconds", 25));
            perBotChatCooldownSeconds = Math.max(0, config.getInt("chat-integration.per-bot-chat-cooldown-seconds", 90));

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
            learningIntervalSeconds = Math.max(1, config.getInt("learning.interval-seconds", 240));
            minNewSamples = Math.max(1, config.getInt("learning.min-new-samples", 150));
            maxChatSamplesPerBatch = Math.max(0, config.getInt("learning.max-chat-samples-per-batch", 40));
            maxCommandSamplesPerBatch = Math.max(0, config.getInt("learning.max-command-samples-per-batch", 30));

            // dispatcher
            dispatcherEnabled = config.getBoolean("dispatcher.enabled", true);
            dispatcherFlushIntervalTicks = clampInt(
                    config.getInt("dispatcher.flush-interval-ticks", DEFAULT_FLUSH_INTERVAL_TICKS),
                    MIN_FLUSH_INTERVAL_TICKS, MAX_FLUSH_INTERVAL_TICKS);
            maxBotsPerBatch = Math.max(1, config.getInt("dispatcher.max-bots-per-batch", 6));
            minDecisionCooldownTicks = Math.max(0, config.getInt("dispatcher.min-decision-cooldown-ticks", 100));
            periodicRefreshTicks = Math.max(1, config.getInt("dispatcher.periodic-refresh-ticks", 400));
            coldStartFallbackEnabled = config.getBoolean("dispatcher.cold-start-fallback-enabled", true);

            // executor
            reflexIntervalTicks = Math.max(1, config.getInt("executor.reflex-interval-ticks", 1));
            maxYawStepDegrees = sanitizePositive(config.getDouble("executor.max-yaw-step-degrees", 15.0), 15.0);
            maxPitchStepDegrees = sanitizePositive(config.getDouble("executor.max-pitch-step-degrees", 10.0), 10.0);
            walkSpeedBlocksPerTick = sanitizePositive(config.getDouble("executor.walk-speed-blocks-per-tick", 0.215), 0.215);
            sprintSpeedBlocksPerTick = sanitizePositive(config.getDouble("executor.sprint-speed-blocks-per-tick", 0.28), 0.28);
            allowBlockBreak = config.getBoolean("executor.allow-block-break", false);
            allowBlockPlace = config.getBoolean("executor.allow-block-place", true);
            allowCombatDamage = config.getBoolean("executor.allow-combat-damage", true);
            allowCommands = config.getBoolean("executor.allow-commands", false);
            List<String> loadedCommands = config.isList("executor.allowed-commands")
                    ? config.getStringList("executor.allowed-commands")
                    : List.of("/spawn", "/is", "/home");
            allowedCommands = sanitizeStringList(loadedCommands);
            avoidBotworldGravity = config.getBoolean("executor.avoid-botworld-gravity", true);

            // planning
            planningEnabled = config.getBoolean("planning.enabled", true);
            proactiveAutonomy = config.getBoolean("planning.proactive-autonomy", true);
            sequenceMinSteps = Math.max(1, config.getInt("planning.sequence-min-steps", 3));
            sequenceMaxSteps = Math.max(sequenceMinSteps, config.getInt("planning.sequence-max-steps", 6));
            sequenceDurationSeconds = trimOrDefault(config.getString("planning.sequence-duration-seconds", "45-150"), "45-150");
            memoryLogSize = Math.max(1, config.getInt("planning.memory-log-size", 12));
            allowBuilding = config.getBoolean("planning.allow-building", true);
            allowSurvivalCrafting = config.getBoolean("planning.allow-survival-crafting", true);
            buildPlaceIntervalTicks = Math.max(1, config.getInt("planning.build-place-interval-ticks", 14));
            resourceScanRadius = Math.max(4, config.getInt("planning.resource-scan-radius", 20));

            AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, logger,
                    "AiBehaviorConfig reloaded from %s (enabled=%s, provider=%s, model=%s, hasKey=%s, rpm=%d, concurrent=%d, bankCapacity=%d, clipTicks=%d)",
                    activeSourceName, enabled, getEffectiveProvider(), getEffectiveModel(),
                    hasConfiguredApiKey(), globalMaxRequestsPerMinute, maxConcurrentRequests,
                    bankCapacity, motionClipTicks);
        } catch (Exception e) {
            logger.severe("[AiBehaviorConfig] Failed to load " + activeSourceName + ": " + e.getMessage());
        }
    }

    private File resolveTargetFileAndSaveDefaultIfNeeded() {
        if (!dataFolder.exists()) {
            dataFolder.mkdirs();
        }
        if (primaryFile.exists()) {
            activeSourceName = RESOURCE_NAME;
            loadedFromLegacyFile = false;
            return primaryFile;
        }
        if (legacyFile.exists()) {
            activeSourceName = LEGACY_RESOURCE_NAME;
            loadedFromLegacyFile = true;
            logger.warning("[AiBehaviorConfig] Loaded legacy '" + LEGACY_RESOURCE_NAME
                    + "' because '" + RESOURCE_NAME + "' does not exist yet. Please rename/migrate to '"
                    + RESOURCE_NAME + "'.");
            return legacyFile;
        }
        activeSourceName = RESOURCE_NAME;
        loadedFromLegacyFile = false;
        if (plugin != null) {
            plugin.saveResource(RESOURCE_NAME, false);
        }
        return primaryFile;
    }

    public Path resolveDataDirectory() {
        String dir = dataDirectory;
        if (dir == null || dir.isBlank()) {
            dir = DEFAULT_DATA_DIRECTORY;
        }
        return dataFolder.toPath().resolve(dir).normalize();
    }

    public boolean hasConfiguredApiKey() {
        return !getEffectiveApiKey().isEmpty();
    }

    public String getEffectiveApiKey() {
        String own = apiKey;
        if (isValidKey(own)) {
            return own.trim();
        }
        if (canUseFallbackAiConfig() && fallbackAiConfig.hasConfiguredApiKey()) {
            String fallbackKey = fallbackAiConfig.getApiKey();
            return isValidKey(fallbackKey) ? fallbackKey.trim() : "";
        }
        return "";
    }

    public String getEffectiveProvider() {
        String normalizedOwn = normalizeProvider(provider);
        if ("CUSTOM".equals(normalizedOwn)) {
            return "CUSTOM";
        }
        if (isValidKey(apiKey)) {
            return normalizedOwn;
        }
        if (canUseFallbackAiConfig() && (rawProviderBlank || fallbackAiConfig.hasConfiguredApiKey())) {
            return normalizeProvider(fallbackAiConfig.getModelProvider());
        }
        return normalizedOwn;
    }

    public String getEffectiveEndpoint() {
        String own = endpoint;
        if (own != null && !own.isBlank()) {
            return own.trim();
        }
        if (canUseFallbackAiConfig() && "CUSTOM".equals(getEffectiveProvider())) {
            AiConfig.CustomProviderConfig custom = fallbackAiConfig.getCustomConfig();
            if (custom != null && custom.apiUrl() != null && !custom.apiUrl().isBlank()) {
                return custom.apiUrl().trim();
            }
        }
        return "";
    }

    public String getEffectiveModel() {
        String own = model;
        if (own != null && !own.isBlank()) {
            return own.trim();
        }
        if (canUseFallbackAiConfig()) {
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

    private boolean canUseFallbackAiConfig() {
        return inheritChatAiCredentials
                && fallbackAiConfig != null
                && !fallbackAiConfig.isDelegatingTo(this);
    }

    /**
     * Collects actionable startup/reload diagnostics without ever exposing API keys.
     */
    public List<String> collectDiagnostics() {
        List<String> warnings = new ArrayList<>();
        String fileName = activeSourceName;
        if (!enabled) {
            if (isValidKey(apiKey)) {
                warnings.add(fileName + " has api.api-key configured, but AI behavior engine is INACTIVE because enabled=false.");
            }
            return Collections.unmodifiableList(warnings);
        }

        String rawProv = provider != null ? provider.trim().toUpperCase(Locale.ROOT) : DEFAULT_PROVIDER;
        if (!RECOGNIZED_PROVIDERS.contains(rawProv)) {
            warnings.add("Unknown api.provider '" + rawProv
                    + "' in " + fileName + " (expected GEMINI, OPENAI, GROQ, or CUSTOM).");
        }

        String effProvider = getEffectiveProvider();
        String effModel = getEffectiveModel();
        boolean isCloud = "GEMINI".equals(effProvider) || "OPENAI".equals(effProvider) || "GROQ".equals(effProvider);
        if (isCloud && !hasConfiguredApiKey()) {
            warnings.add("AI behavior engine is enabled (provider=" + effProvider
                    + "), but no valid API key is configured in " + fileName
                    + (inheritChatAiCredentials ? " or inherited from chats/ai-chat-bot.yml." : "."));
        }

        if ("CUSTOM".equals(effProvider)) {
            String effEndpoint = getEffectiveEndpoint();
            if (!isValidHttpUri(effEndpoint)) {
                warnings.add(fileName + " api.provider is CUSTOM, but api.endpoint ('" + effEndpoint
                        + "') is blank or not a valid http/https URI.");
            }
            if (effModel.isBlank()) {
                warnings.add(fileName + " api.provider is CUSTOM, but api.model is blank.");
            }
        } else {
            if (effModel.isBlank()) {
                warnings.add(fileName + " api.provider is " + effProvider + ", but api.model is blank.");
            } else if ("GEMINI".equals(effProvider)) {
                if (isRetiredGeminiModel(effModel)) {
                    warnings.add("Configured Gemini model '" + effModel
                            + "' in " + fileName + " is retired/deprecated and will return HTTP 404. Update api.model to \""
                            + DEFAULT_MODEL + "\" or \"gemini-3.8-flash\".");
                } else if (isLegacyNewKeyGeminiModel(effModel)) {
                    warnings.add("Configured Gemini model '" + effModel
                            + "' in " + fileName + " is no longer available to newer Gemini API keys (returns HTTP 404). Update api.model to \""
                            + DEFAULT_MODEL + "\" or \"gemini-3.8-flash\".");
                }
            }
        }

        if (!activeWorlds.isEmpty() && !hasAnyPotentiallyEligibleActiveWorld()) {
            warnings.add(fileName + " worlds.active-worlds (" + activeWorlds
                    + ") is completely excluded by worlds.world-blacklist / botworld, leaving an empty effective world pool.");
        }

        return Collections.unmodifiableList(warnings);
    }

    private boolean hasAnyPotentiallyEligibleActiveWorld() {
        java.util.Set<String> blacklistLower = new java.util.HashSet<>();
        blacklistLower.add("botworld");
        for (String b : worldBlacklist) {
            if (b != null && !b.isBlank()) {
                blacklistLower.add(b.trim().toLowerCase(Locale.ROOT));
            }
        }
        for (String world : activeWorlds) {
            if (world != null && !world.isBlank() && !blacklistLower.contains(world.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRetiredGeminiModel(String rawModel) {
        if (rawModel == null || rawModel.isBlank()) {
            return false;
        }
        String normalized = rawModel.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("models/")) {
            normalized = normalized.substring("models/".length());
        }
        return normalized.startsWith("gemini-1.5-")
                || normalized.startsWith("gemini-1.0-")
                || normalized.startsWith("gemini-2.0-")
                || normalized.equals("gemini-pro")
                || normalized.equals("gemini-pro-vision");
    }

    private static boolean isLegacyNewKeyGeminiModel(String rawModel) {
        if (rawModel == null || rawModel.isBlank()) {
            return false;
        }
        String normalized = rawModel.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("models/")) {
            normalized = normalized.substring("models/".length());
        }
        return normalized.equals("gemini-2.5-flash");
    }

    public static boolean isValidApiKey(String key) {
        return isValidKey(key);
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

    private static double sanitizeNonNegative(double value, double fallback) {
        return (Double.isFinite(value) && value >= 0.0) ? value : fallback;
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

    public String getActiveSourceName() { return activeSourceName; }
    public boolean isLoadedFromLegacyFile() { return loadedFromLegacyFile; }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getProvider() { return provider; }
    public String getApiKey() { return apiKey; }
    public boolean isInheritChatAiCredentials() { return inheritChatAiCredentials; }
    public String getEndpoint() { return endpoint; }
    public String getModel() { return model; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public int getMaxTokens() { return maxTokens; }
    public double getTemperature() { return temperature; }

    public int getGlobalMaxRequestsPerMinute() { return globalMaxRequestsPerMinute; }
    public int getMaxRequestsPerMinute() { return globalMaxRequestsPerMinute; }
    public int getMaxConcurrentRequests() { return maxConcurrentRequests; }
    public int getMaxQueuedRequests() { return maxQueuedRequests; }
    public int getPlayerBurstCapacity() { return playerBurstCapacity; }
    public int getPlayerRefillPerMinute() { return playerRefillPerMinute; }

    public boolean isAutoDistribute() { return autoDistribute; }
    public List<String> getWorldBlacklist() { return worldBlacklist; }
    public List<String> getActiveWorlds() { return activeWorlds; }
    public boolean isRequireLoadedChunks() { return requireLoadedChunks; }
    public boolean isStayInsideLoadedChunks() { return stayInsideLoadedChunks; }
    public boolean isPreferNearRealPlayers() { return preferNearRealPlayers; }
    public int getMinPlayerDistance() { return minPlayerDistance; }
    public int getMaxPlayerDistance() { return maxPlayerDistance; }
    public int getPlacementBatchSize() { return placementBatchSize; }
    public int getPlacementBatchIntervalTicks() { return placementBatchIntervalTicks; }
    public int getMaxLocationProbesPerTick() { return maxLocationProbesPerTick; }
    public double getMinTpsThreshold() { return minTpsThreshold; }
    public boolean isRebalanceOnReload() { return rebalanceOnReload; }

    public boolean isGodMode() { return godMode; }
    public boolean isExcludeHelperBot() { return excludeHelperBot; }
    public boolean isEnableHunger() { return enableHunger; }
    public boolean isEnableFallDamage() { return enableFallDamage; }
    public boolean isEnableMobTargeting() { return enableMobTargeting; }
    public boolean isAutoRespawnOnDeath() { return autoRespawnOnDeath; }
    public String getRespawnDelaySeconds() { return respawnDelaySeconds; }
    public Range getRespawnDelayRange() { return Range.parse(respawnDelaySeconds, 4.0, 9.0); }
    public long getRandomRespawnDelayTicks() { return getRespawnDelayRange().getRandomTicks(); }

    public boolean isAutoEquipArmor() { return autoEquipArmor; }
    public boolean isAutoEquipOffhandShield() { return autoEquipOffhandShield; }
    public boolean isAutoSelectWeapon() { return autoSelectWeapon; }
    public boolean isAutoSelectTool() { return autoSelectTool; }
    public boolean isAutoSelectFood() { return autoSelectFood; }
    public int getArmorCheckIntervalTicks() { return armorCheckIntervalTicks; }
    public int getMinSlotSwitchCooldownTicks() { return minSlotSwitchCooldownTicks; }

    public double getCombatWeight() { return combatWeight; }
    public double getGatherWeight() { return gatherWeight; }
    public double getWanderWeight() { return wanderWeight; }
    public double getSocializeWeight() { return socializeWeight; }
    public double getFleeWeight() { return fleeWeight; }
    public double getIdleWeight() { return idleWeight; }

    public double getBehaviorWeight(StrategicState state) {
        if (state == null) {
            return 1.0;
        }
        return switch (state) {
            case ATTACK -> combatWeight;
            case MINE, GATHER, BUILD -> gatherWeight;
            case WANDER, MOVE_TO, FOLLOW -> wanderWeight;
            case SOCIALIZE, CHAT -> socializeWeight;
            case FLEE -> fleeWeight;
            case IDLE, LOOK_AROUND, EAT -> idleWeight;
        };
    }

    public Map<StrategicState, Double> getBehaviorWeightsMap() {
        EnumMap<StrategicState, Double> weights = new EnumMap<>(StrategicState.class);
        for (StrategicState s : StrategicState.values()) {
            weights.put(s, getBehaviorWeight(s));
        }
        return Collections.unmodifiableMap(weights);
    }

    public boolean isAllowBehaviorChat() { return allowBehaviorChat; }
    public boolean isAllowChat() { return allowBehaviorChat; }
    public boolean isDelegateToChatEngine() { return delegateToChatEngine; }
    public double getBehaviorChatChance() { return behaviorChatChance; }
    public int getMinGlobalChatGapSeconds() { return minGlobalChatGapSeconds; }
    public int getPerBotChatCooldownSeconds() { return perBotChatCooldownSeconds; }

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
    public boolean isAllowBlockPlace() { return allowBlockPlace; }
    public boolean isAllowCombatDamage() { return allowCombatDamage; }
    public boolean isAllowCommands() { return allowCommands; }
    public List<String> getAllowedCommands() { return allowedCommands; }
    public boolean isAvoidBotworldGravity() { return avoidBotworldGravity; }

    public boolean isPlanningEnabled() { return planningEnabled; }
    public boolean isProactiveAutonomy() { return proactiveAutonomy; }
    public int getSequenceMinSteps() { return sequenceMinSteps; }
    public int getSequenceMaxSteps() { return sequenceMaxSteps; }
    public String getSequenceDurationSeconds() { return sequenceDurationSeconds; }
    public Range getSequenceDurationRange() { return Range.parse(sequenceDurationSeconds, 45.0, 150.0); }
    public int getMemoryLogSize() { return memoryLogSize; }
    public boolean isAllowBuilding() { return allowBuilding; }
    public boolean isAllowSurvivalCrafting() { return allowSurvivalCrafting; }
    public int getBuildPlaceIntervalTicks() { return buildPlaceIntervalTicks; }
    public int getResourceScanRadius() { return resourceScanRadius; }
}
