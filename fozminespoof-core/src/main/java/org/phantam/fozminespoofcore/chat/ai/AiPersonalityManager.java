package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiFunction;
import java.util.logging.Logger;

/**
 * Manages unique personality archetypes, typing styles, deterministic {@link BehaviorTraitProfile}
 * weights, and dynamic live situation context assigned to simulated bots.
 */
public class AiPersonalityManager {

    private static final List<String> SITUATIONS = List.of(
            "mining for diamonds at deepslate level",
            "building a base near spawn",
            "fighting mobs in a dark cave",
            "farming wheat and potatoes",
            "exploring a ruined portal",
            "trading with villagers"
    );

    private static final String DEFAULT_PERSONALITY = "friendly survivalist";
    private static final String DEFAULT_SPEAKING_STYLE = "never uses any capital letters";

    private final JavaPlugin plugin;
    private final File dataFolder;
    private final Logger logger;
    private final List<String> fallbackPersonalities;
    private final List<String> fallbackSpeakingStyles;

    private volatile List<String> personalities = List.of();
    private volatile List<String> speakingStyles = List.of();
    private volatile BiFunction<UUID, String, String> liveSituationSupplier;

    private final Map<String, BotProfile> botProfiles = new ConcurrentHashMap<>();
    private final Map<UUID, BotProfile> profilesByUuid = new ConcurrentHashMap<>();
    private final Map<UUID, String> uuidToNameLower = new ConcurrentHashMap<>();
    private final Map<String, UUID> nameLowerToUuid = new ConcurrentHashMap<>();
    private final Map<String, BehaviorTraitProfile> traitProfilesByName = new ConcurrentHashMap<>();
    private final Map<UUID, BehaviorTraitProfile> traitProfilesByUuid = new ConcurrentHashMap<>();

    public AiPersonalityManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.dataFolder = (plugin != null) ? plugin.getDataFolder() : null;
        this.logger = (plugin != null && plugin.getLogger() != null)
                ? plugin.getLogger()
                : Logger.getLogger(AiPersonalityManager.class.getName());
        this.fallbackPersonalities = List.of();
        this.fallbackSpeakingStyles = List.of();
        this.reload();
    }

    /**
     * Testing/standalone constructor allowing direct injection of personality and speaking style pools
     * without requiring a live Bukkit {@link JavaPlugin}.
     */
    public AiPersonalityManager(File dataFolder, Logger logger,
                                List<String> personalities, List<String> speakingStyles) {
        this.plugin = null;
        this.dataFolder = dataFolder;
        this.logger = (logger != null) ? logger : Logger.getLogger(AiPersonalityManager.class.getName());
        this.fallbackPersonalities = sanitizePool(personalities);
        this.fallbackSpeakingStyles = sanitizePool(speakingStyles);
        this.reload();
    }

    public void setLiveSituationSupplier(BiFunction<UUID, String, String> liveSituationSupplier) {
        this.liveSituationSupplier = liveSituationSupplier;
    }

    public void reload() {
        List<String> loadedPersonalities = new ArrayList<>();
        List<String> loadedStyles = new ArrayList<>();

        loadYamlList("chats/ai/personalities.yml", "personalities", loadedPersonalities);
        loadYamlList("chats/ai/speaking_styles.yml", "speaking_styles", loadedStyles);

        if (loadedPersonalities.isEmpty() && !fallbackPersonalities.isEmpty()) {
            loadedPersonalities.addAll(fallbackPersonalities);
        }
        if (loadedStyles.isEmpty() && !fallbackSpeakingStyles.isEmpty()) {
            loadedStyles.addAll(fallbackSpeakingStyles);
        }

        // Publish immutable snapshots before clearing cached profiles so concurrent readers never observe empty/mutating lists.
        this.personalities = List.copyOf(loadedPersonalities);
        this.speakingStyles = List.copyOf(loadedStyles);
        this.botProfiles.clear();
        this.profilesByUuid.clear();
        this.uuidToNameLower.clear();
        this.nameLowerToUuid.clear();
        this.traitProfilesByName.clear();
        this.traitProfilesByUuid.clear();

        AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, logger,
                "AiPersonalityManager reloaded: loaded %d personalities, %d speaking styles.",
                this.personalities.size(), this.speakingStyles.size());
    }

    private void loadYamlList(String relativePath, String key, List<String> targetList) {
        if (dataFolder == null) {
            return;
        }
        File file = new File(dataFolder, relativePath);
        if (!file.exists() && plugin != null) {
            if (file.getParentFile() != null && !file.getParentFile().exists()) {
                file.getParentFile().mkdirs();
            }
            try {
                plugin.saveResource(relativePath, false);
            } catch (Exception e) {
                logger.warning("[AiPersonalityManager] Could not save resource " + relativePath + ": " + e.getMessage());
            }
        }
        if (file.exists()) {
            YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
            List<String> loaded = config.getStringList(key);
            if (loaded != null && !loaded.isEmpty()) {
                for (String entry : loaded) {
                    if (entry != null && !entry.isBlank()) {
                        targetList.add(entry.trim());
                    }
                }
            }
        }
    }

    /**
     * Automatically assigns a randomized profile upon bot connection.
     */
    public BotProfile assignProfile(String botName) {
        return assignProfile(null, botName);
    }

    /**
     * Assigns a randomized profile indexed by both UUID (when non-null) and bot name.
     */
    public BotProfile assignProfile(UUID uuid, String botName) {
        BotProfile profile = generateRandomProfile();
        BehaviorTraitProfile traits = deriveBehaviorTraitProfile(profile.personality(), profile.speakingStyle());
        String nameLower = normalizeName(botName);

        if (nameLower != null) {
            botProfiles.put(nameLower, profile);
            traitProfilesByName.put(nameLower, traits);
            if (uuid != null) {
                nameLowerToUuid.put(nameLower, uuid);
            }
        }
        if (uuid != null) {
            profilesByUuid.put(uuid, profile);
            traitProfilesByUuid.put(uuid, traits);
            if (nameLower != null) {
                uuidToNameLower.put(uuid, nameLower);
            }
        }

        AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, logger,
                "Assigned persona to %s (uuid=%s): personality=[%s] style=[%s] weights(combat=%.2f, gather=%.2f, wander=%.2f, socialize=%.2f, flee=%.2f, idle=%.2f, chatFreq=%.2f)",
                botName != null ? botName : "unknown",
                uuid != null ? uuid.toString() : "none",
                profile.personality(),
                profile.speakingStyle(),
                traits.combatWeight(), traits.gatherWeight(), traits.wanderWeight(),
                traits.socializeWeight(), traits.fleeWeight(), traits.idleWeight(),
                traits.chatFrequencyMultiplier());

        return enrichWithLiveSituation(uuid, botName, profile);
    }

    public boolean hasProfile(UUID uuid, String botName) {
        if (uuid != null && profilesByUuid.containsKey(uuid)) {
            return true;
        }
        String nameLower = normalizeName(botName);
        return nameLower != null && botProfiles.containsKey(nameLower);
    }

    public BotProfile assignProfileIfMissing(UUID uuid, String botName) {
        return getProfile(uuid, botName);
    }

    /**
     * Read-only profile lookup that never auto-inserts a new entry into {@code botProfiles}
     * or {@code traitProfilesByName}. Safe to call from async formatting paths.
     */
    public BotProfile getExistingProfileOrNull(UUID uuid, String botName) {
        UUID resolvedUuid = uuid;
        String nameLower = normalizeName(botName);
        if (resolvedUuid == null && nameLower != null) {
            resolvedUuid = nameLowerToUuid.get(nameLower);
        }

        BotProfile profile = null;
        if (resolvedUuid != null) {
            profile = profilesByUuid.get(resolvedUuid);
        }
        if (profile == null && nameLower != null) {
            profile = botProfiles.get(nameLower);
        }
        if (profile == null) {
            return null;
        }
        return enrichWithLiveSituation(resolvedUuid, botName, profile);
    }

    public BotProfile getProfile(String botName) {
        return getProfile(null, botName);
    }

    public BotProfile getProfile(UUID uuid, String botName) {
        UUID resolvedUuid = uuid;
        String nameLower = normalizeName(botName);
        if (resolvedUuid == null && nameLower != null) {
            resolvedUuid = nameLowerToUuid.get(nameLower);
        }

        BotProfile profile = null;
        if (resolvedUuid != null) {
            profile = profilesByUuid.get(resolvedUuid);
        }
        if (profile == null && nameLower != null) {
            profile = botProfiles.get(nameLower);
        }
        if (profile == null) {
            if (resolvedUuid == null && nameLower == null) {
                profile = generateRandomProfile();
            } else {
                return assignProfile(resolvedUuid, botName);
            }
        } else {
            linkIndexesIfNeeded(resolvedUuid, nameLower, profile);
        }

        return enrichWithLiveSituation(resolvedUuid, botName, profile);
    }

    public BehaviorTraitProfile getBehaviorTraitProfile(String botName) {
        return getBehaviorTraitProfile(null, botName);
    }

    public BehaviorTraitProfile getBehaviorTraitProfile(UUID uuid, String botName) {
        UUID resolvedUuid = uuid;
        String nameLower = normalizeName(botName);
        if (resolvedUuid == null && nameLower != null) {
            resolvedUuid = nameLowerToUuid.get(nameLower);
        }

        BehaviorTraitProfile traits = (resolvedUuid != null) ? traitProfilesByUuid.get(resolvedUuid) : null;
        if (traits == null && nameLower != null) {
            traits = traitProfilesByName.get(nameLower);
        }
        if (traits == null) {
            BotProfile profile = getProfile(resolvedUuid, botName);
            traits = deriveBehaviorTraitProfile(profile.personality(), profile.speakingStyle());
            if (resolvedUuid != null) {
                traitProfilesByUuid.putIfAbsent(resolvedUuid, traits);
            }
            if (nameLower != null) {
                traitProfilesByName.putIfAbsent(nameLower, traits);
            }
        }
        return traits;
    }

    public void removeProfile(String botName) {
        String nameLower = normalizeName(botName);
        if (nameLower == null) {
            return;
        }
        botProfiles.remove(nameLower);
        traitProfilesByName.remove(nameLower);
        UUID linkedUuid = nameLowerToUuid.remove(nameLower);
        if (linkedUuid != null) {
            profilesByUuid.remove(linkedUuid);
            traitProfilesByUuid.remove(linkedUuid);
            uuidToNameLower.remove(linkedUuid);
        }
    }

    public void removeProfile(UUID uuid) {
        if (uuid == null) {
            return;
        }
        profilesByUuid.remove(uuid);
        traitProfilesByUuid.remove(uuid);
        String linkedName = uuidToNameLower.remove(uuid);
        if (linkedName != null) {
            nameLowerToUuid.remove(linkedName, uuid);
            botProfiles.remove(linkedName);
            traitProfilesByName.remove(linkedName);
        }
    }

    /**
     * Deterministically maps a personality archetype and speaking style into behavioral trait weights.
     */
    public static BehaviorTraitProfile deriveBehaviorTraitProfile(String personality, String speakingStyle) {
        return BehaviorTraitProfile.fromArchetype(personality, speakingStyle);
    }

    public List<String> getPersonalities() {
        return personalities;
    }

    public List<String> getSpeakingStyles() {
        return speakingStyles;
    }

    private void linkIndexesIfNeeded(UUID uuid, String nameLower, BotProfile profile) {
        if (uuid != null) {
            profilesByUuid.putIfAbsent(uuid, profile);
            traitProfilesByUuid.computeIfAbsent(uuid,
                    k -> deriveBehaviorTraitProfile(profile.personality(), profile.speakingStyle()));
            if (nameLower != null) {
                uuidToNameLower.putIfAbsent(uuid, nameLower);
                nameLowerToUuid.putIfAbsent(nameLower, uuid);
            }
        }
        if (nameLower != null) {
            botProfiles.putIfAbsent(nameLower, profile);
            traitProfilesByName.computeIfAbsent(nameLower,
                    k -> deriveBehaviorTraitProfile(profile.personality(), profile.speakingStyle()));
        }
    }

    private BotProfile enrichWithLiveSituation(UUID uuid, String botName, BotProfile base) {
        BiFunction<UUID, String, String> supplier = this.liveSituationSupplier;
        if (supplier == null || base == null) {
            return base;
        }
        try {
            String live = supplier.apply(uuid, botName);
            if (live != null && !live.isBlank()) {
                return new BotProfile(base.personality(), base.speakingStyle(), live.trim());
            }
        } catch (Exception ignored) {
            // Never let a live context supplier break persona retrieval
        }
        return base;
    }

    private BotProfile generateRandomProfile() {
        List<String> currentPersonalities = this.personalities;
        List<String> currentStyles = this.speakingStyles;

        String p = currentPersonalities.isEmpty() ? DEFAULT_PERSONALITY
                : currentPersonalities.get(ThreadLocalRandom.current().nextInt(currentPersonalities.size()));

        String s = currentStyles.isEmpty() ? DEFAULT_SPEAKING_STYLE
                : currentStyles.get(ThreadLocalRandom.current().nextInt(currentStyles.size()));

        String sit = SITUATIONS.get(ThreadLocalRandom.current().nextInt(SITUATIONS.size()));

        return new BotProfile(p, s, sit);
    }

    private static List<String> sanitizePool(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                cleaned.add(item.trim());
            }
        }
        return List.copyOf(cleaned);
    }

    private static String normalizeName(String botName) {
        if (botName == null || botName.isBlank()) {
            return null;
        }
        return botName.trim().toLowerCase(Locale.ROOT);
    }

    public record BotProfile(String personality, String speakingStyle, String currentSituation) {
    }
}
