package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Manages unique personality archetypes and typing styles assigned to simulated bots.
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

    private final JavaPlugin plugin;
    private volatile List<String> personalities = List.of();
    private volatile List<String> speakingStyles = List.of();

    // In-memory assignment per bot: botNameLower -> BotProfile
    private final Map<String, BotProfile> botProfiles = new ConcurrentHashMap<>();

    public AiPersonalityManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.reload();
    }

    public void reload() {
        List<String> loadedPersonalities = new ArrayList<>();
        List<String> loadedStyles = new ArrayList<>();

        loadYamlList("chats/ai/personalities.yml", "personalities", loadedPersonalities);
        loadYamlList("chats/ai/speaking_styles.yml", "speaking_styles", loadedStyles);

        // Publish immutable snapshots before clearing cached profiles so concurrent readers never observe empty/mutating lists.
        this.personalities = List.copyOf(loadedPersonalities);
        this.speakingStyles = List.copyOf(loadedStyles);
        this.botProfiles.clear();

        DebugLogger.log(plugin.getLogger(), "AiPersonalityManager: loaded %d personalities, %d speaking styles.",
                this.personalities.size(), this.speakingStyles.size());
    }

    private void loadYamlList(String relativePath, String key, List<String> targetList) {
        File file = new File(plugin.getDataFolder(), relativePath);
        if (!file.exists()) {
            if (file.getParentFile() != null && !file.getParentFile().exists()) {
                file.getParentFile().mkdirs();
            }
            try {
                plugin.saveResource(relativePath, false);
            } catch (Exception e) {
                plugin.getLogger().warning("[AiPersonalityManager] Could not save resource " + relativePath + ": " + e.getMessage());
            }
        }
        if (file.exists()) {
            YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
            List<String> loaded = config.getStringList(key);
            if (loaded != null && !loaded.isEmpty()) {
                for (String entry : loaded) {
                    if (entry != null && !entry.isBlank()) {
                        targetList.add(entry);
                    }
                }
            }
        }
    }

    /**
     * Automatically assigns a randomized profile upon bot connection.
     */
    public BotProfile assignProfile(String botName) {
        if (botName == null) return generateRandomProfile();
        BotProfile profile = generateRandomProfile();
        botProfiles.put(botName.toLowerCase(Locale.ROOT), profile);
        DebugLogger.log(plugin.getLogger(), "AiPersonalityManager: assigned unique profile to %s: [%s] | [%s]",
                botName, profile.personality(), profile.speakingStyle());
        return profile;
    }

    public BotProfile getProfile(String botName) {
        if (botName == null) return generateRandomProfile();
        return botProfiles.computeIfAbsent(botName.toLowerCase(Locale.ROOT), k -> generateRandomProfile());
    }

    public void removeProfile(String botName) {
        if (botName != null) {
            botProfiles.remove(botName.toLowerCase(Locale.ROOT));
        }
    }

    private BotProfile generateRandomProfile() {
        List<String> currentPersonalities = this.personalities;
        List<String> currentStyles = this.speakingStyles;

        String p = currentPersonalities.isEmpty() ? "friendly survivalist"
                : currentPersonalities.get(ThreadLocalRandom.current().nextInt(currentPersonalities.size()));

        String s = currentStyles.isEmpty() ? "never uses any capital letters"
                : currentStyles.get(ThreadLocalRandom.current().nextInt(currentStyles.size()));

        String sit = SITUATIONS.get(ThreadLocalRandom.current().nextInt(SITUATIONS.size()));

        return new BotProfile(p, s, sit);
    }

    public record BotProfile(String personality, String speakingStyle, String currentSituation) {
    }
}
