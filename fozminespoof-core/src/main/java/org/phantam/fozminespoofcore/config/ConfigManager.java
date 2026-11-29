package org.phantam.fozminespoofcore.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.utils.Range;
import org.phantam.fozminespoofcore.utils.TimeWindowUtils;

import java.time.ZoneId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/**
 * Central configuration manager for core settings, proxy configurations, and lifecycle parameters.
 */
public class ConfigManager {

    private static final String DEBUG = "debug";
    private static final String BOT_WORLD = "Plugin-settings.botworld";
    private static final String TIMEZONE = "Plugin-settings.timezone";
    private static final String DEFAULT_TIMEZONE = "Asia/Ho_Chi_Minh";
    private static final String JOIN_LEAVE_ENABLE = "Fakeplayer-setting.join-leave-message-enable";
    private static final String JOIN_MESSAGE = "Fakeplayer-setting.join-message";
    private static final String LEAVE_MESSAGE = "Fakeplayer-setting.leave-message";

    private static final String FAKE_PLUGIN_SECTION = "Plugin-settings.fake-plugin-infomation";
    private static final String FAKE_PLUGIN_SECTION_ALT = "Plugin-settings.fake-plugin-information";

    private static final String HIDE_IN_TAB = "Fakeplayer-setting.hide-in-tab";
    private static final String JOIN_ACTIONS_FAKE_ENABLED = "Fakeplayer-setting.join-actions.fakeplayer.enable";
    private static final String JOIN_ACTIONS_FAKE_COMMANDS = "Fakeplayer-setting.join-actions.fakeplayer.commands";
    private static final String JOIN_ACTIONS_CONSOLE_ENABLED = "Fakeplayer-setting.join-actions.console.enable";
    private static final String JOIN_ACTIONS_CONSOLE_COMMANDS = "Fakeplayer-setting.join-actions.console.commands";
    private static final String JOIN_QUIT_INTERVAL = "Fakeplayer-setting.join-quit-interval";
    private static final String LIFETIME_INTERVAL = "Fakeplayer-setting.lifetime-interval";
    private static final String BASE_AMOUNT = "Fakeplayer-setting.base-amount";
    private static final String PERCENT_RATE = "Fakeplayer-setting.percent-rate";

    private static final String MSG_FORMAT_ENABLE = "chat-system.message-format.enable";
    private static final String MSG_CHAT_FORMAT = "chat-system.message-format.chat-format";
    private static final String CHAT_FORMAT = "chat-system.chat-format";
    private static final String JOIN_LEAVE_FORMAT = "Fakeplayer-setting.join-leave-format";

    private static final String PROXY_ENABLE = "Database.bridging-setting.enable-proxy";
    private static final String BUNGEE_NAME = "Database.bridging-setting.bungee_name";
    private static final String PROXY_UPDATE_INTERVAL = "Database.bridging-setting.update-interval";
    private static final String DB_ENABLE = "Database.enable";
    private static final String DB_NAME = "Database.name";

    private final JavaPlugin plugin;
    private final MessageManager messageManager;
    private volatile Map<String, Integer> rankWeights = Map.of("default", 50);

    private volatile String botWorldName = "botworld";
    private volatile String timezone = DEFAULT_TIMEZONE;
    private volatile boolean joinLeaveMessageEnable = true;
    private volatile String joinMessage = "%fakeplayer_name% join the game";
    private volatile String leaveMessage = "%fakeplayer_name% left the game";

    private volatile boolean fakePluginEnable;
    private volatile String fakePluginName = "FozmineSpawner";
    private volatile String fakePluginVersion = "1.0.0";
    private volatile List<String> fakePluginAuthors = List.of("phantam");
    private volatile String fakePluginDescription = "";
    private volatile String fakePluginCommand = "abc";

    private volatile boolean hideInTab;
    private volatile boolean debug;
    private volatile boolean rankWeightEnabled;
    private volatile boolean fakePlayerJoinCommandsEnabled;
    private volatile List<String> fakePlayerJoinCommands = List.of();
    private volatile boolean consoleJoinCommandsEnabled;
    private volatile List<String> consoleJoinCommands = List.of();
    private volatile String joinLeaveFormat = "normal";

    private volatile String joinQuitInterval = "6-18";
    private volatile String lifetimeInterval = "2400-5400";
    private volatile int baseAmount = 10;
    private volatile int percentRate = 10;

    private volatile boolean fluctuationEnabled;
    private volatile String fluctuationTimezone = "Asia/Ho_Chi_Minh";
    private volatile List<String> fluctuationActiveHours = List.of();
    private volatile int fluctuationBaseAmount = 10;
    private volatile int fluctuationPercentRate = 50;

    private volatile ChatConfig chatConfig;
    private volatile String chatFormat = "<%fakeplayer_name%> %fakeplayer_message%";
    private volatile boolean messageFormatEnable;
    private volatile String messageChatFormat = "&7[&a%fakeplayer_name%&7]&f: %fakeplayer_message%";

    private volatile boolean proxyEnable;
    private volatile String bungeeName = "fozminespoof";
    private volatile String proxyUpdateInterval = "2-3";
    private volatile boolean databaseEnabled;
    private volatile String rawDatabaseName = "fozminespoof";

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.messageManager = new MessageManager(plugin, false);
        this.reloadAllConfigs();
    }

    public void reloadAllConfigs() {
        try {
            plugin.reloadConfig();
            FileConfiguration config = plugin.getConfig();

            debug = config.getBoolean(DEBUG, false);
            DebugLogger.setDebugEnabled(debug);

            if (debug) {
                DebugLogger.log(plugin.getLogger(), "ConfigManager: reloading configuration...");
            }

            messageManager.reload();

            botWorldName = config.getString(BOT_WORLD, "botworld");
            String rawTimezone = config.getString(TIMEZONE, DEFAULT_TIMEZONE);
            timezone = (rawTimezone != null && !rawTimezone.isBlank()) ? rawTimezone.trim() : DEFAULT_TIMEZONE;
            joinLeaveMessageEnable = config.getBoolean(JOIN_LEAVE_ENABLE, true);
            joinMessage = config.getString(JOIN_MESSAGE, "%fakeplayer_name% join the game");
            leaveMessage = config.getString(LEAVE_MESSAGE, "%fakeplayer_name% left the game");
            hideInTab = config.getBoolean(HIDE_IN_TAB, false);
            joinLeaveFormat = config.getString(JOIN_LEAVE_FORMAT, "normal");

            ConfigurationSection fakeSection = config.getConfigurationSection(FAKE_PLUGIN_SECTION);
            if (fakeSection == null) {
                fakeSection = config.getConfigurationSection(FAKE_PLUGIN_SECTION_ALT);
            }
            if (fakeSection != null) {
                fakePluginEnable = fakeSection.getBoolean("enable", true);
                fakePluginName = fakeSection.getString("name", "FozmineSpawner");
                fakePluginVersion = fakeSection.getString("version", "1.0.0");
                fakePluginAuthors = List.copyOf(fakeSection.getStringList("authors"));
                fakePluginDescription = fakeSection.getString("description", "");
                fakePluginCommand = fakeSection.getString("command", "abc");
            } else {
                fakePluginEnable = false;
                fakePluginName = "FozmineSpawner";
                fakePluginVersion = "1.0.0";
                fakePluginAuthors = Collections.singletonList("phantam");
                fakePluginDescription = "a spawner plugin";
                fakePluginCommand = "abc";
            }

            rankWeightEnabled = config.getBoolean("Fakeplayer-setting.rank-weight.enable", false);
            Map<String, Integer> newRankWeights = new LinkedHashMap<>();
            if (config.isConfigurationSection("Fakeplayer-setting.rank-weight")) {
                ConfigurationSection section = config.getConfigurationSection("Fakeplayer-setting.rank-weight");
                if (section != null) {
                    for (String key : section.getKeys(false)) {
                        if (!key.equalsIgnoreCase("enable")) {
                            int weight = section.getInt(key, 0);
                            if (weight > 0) {
                                newRankWeights.put(key, weight);
                            }
                        }
                    }
                }
            }
            if (!newRankWeights.containsKey("default")) {
                newRankWeights.put("default", 50);
            }
            rankWeights = Collections.unmodifiableMap(newRankWeights);

            fakePlayerJoinCommandsEnabled = config.getBoolean(JOIN_ACTIONS_FAKE_ENABLED, false);
            fakePlayerJoinCommands = List.copyOf(config.getStringList(JOIN_ACTIONS_FAKE_COMMANDS));
            consoleJoinCommandsEnabled = config.getBoolean(JOIN_ACTIONS_CONSOLE_ENABLED, false);
            consoleJoinCommands = List.copyOf(config.getStringList(JOIN_ACTIONS_CONSOLE_COMMANDS));

            joinQuitInterval = config.getString(JOIN_QUIT_INTERVAL, "6-18");
            lifetimeInterval = config.getString(LIFETIME_INTERVAL, "2400-5400");
            baseAmount = Math.max(0, config.getInt(BASE_AMOUNT, 10));
            percentRate = Math.max(0, config.getInt(PERCENT_RATE, 10));

            fluctuationEnabled = config.getBoolean("fluctuations.enable", false);
            String rawFluctTz = config.getString("fluctuations.timezone", timezone);
            fluctuationTimezone = (rawFluctTz != null && !rawFluctTz.isBlank()) ? rawFluctTz.trim() : timezone;
            fluctuationActiveHours = List.copyOf(config.getStringList("fluctuations.active-hours"));
            fluctuationBaseAmount = Math.max(0, config.getInt("fluctuations.base-amount", 10));
            fluctuationPercentRate = Math.max(0, config.getInt("fluctuations.percent-rate", 50));

            messageFormatEnable = config.getBoolean(MSG_FORMAT_ENABLE, false);
            messageChatFormat = config.getString(MSG_CHAT_FORMAT, "&7[&a%fakeplayer_name%&7]&f: %fakeplayer_message%");
            chatFormat = config.getString(CHAT_FORMAT, "<%fakeplayer_name%> %fakeplayer_message%");
            chatConfig = new ChatConfig(config);

            proxyEnable = config.getBoolean(PROXY_ENABLE, false);
            bungeeName = config.getString(BUNGEE_NAME, "fozminespoof");
            proxyUpdateInterval = config.getString(PROXY_UPDATE_INTERVAL, "2-3");
            databaseEnabled = config.getBoolean(DB_ENABLE, false);
            rawDatabaseName = config.getString(DB_NAME, "fozminespoof");

            if (debug) {
                DebugLogger.log(plugin.getLogger(), "ConfigManager: reload complete.");
                AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, plugin.getLogger(),
                        "ConfigManager reloaded (timezone=%s, chatEnabled=%s, chatMode=%s, translationTarget=%s, fallbackLang=%s)",
                        timezone, chatConfig.isEnabled(), chatConfig.getMode(),
                        chatConfig.getTranslationTarget(), chatConfig.getFallbackLanguage());
            }

        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "[FozmineSpoof] Failed to load config.yml: " + e.getMessage(), e);
        }
    }

    public boolean isFluctuationEnabled() {
        return fluctuationEnabled;
    }

    public boolean isInFluctuationActiveHours() {
        List<String> hours = this.fluctuationActiveHours;
        if (!fluctuationEnabled || hours == null || hours.isEmpty()) {
            return false;
        }
        ZoneId zoneId = TimeWindowUtils.parseZoneId(fluctuationTimezone, ZoneId.of(DEFAULT_TIMEZONE), plugin.getLogger());
        return TimeWindowUtils.isWithinActiveHours(hours, zoneId, null);
    }

    public ZoneId getConfiguredZoneId() {
        return TimeWindowUtils.parseZoneId(fluctuationTimezone, ZoneId.of(DEFAULT_TIMEZONE), plugin.getLogger());
    }

    public int getEffectiveBaseAmount() {
        if (isInFluctuationActiveHours()) {
            return fluctuationBaseAmount;
        }
        return baseAmount;
    }

    public int getEffectivePercentRate() {
        if (isInFluctuationActiveHours()) {
            return fluctuationPercentRate;
        }
        return percentRate;
    }

    public long getJoinQuitIntervalTicks() {
        return Range.parse(joinQuitInterval, 6.0, 18.0).getRandomTicks();
    }

    public long getLifetimeIntervalMillis() {
        return Range.parse(lifetimeInterval, 2400.0, 5400.0).getRandomMillis();
    }

    /**
     * Returns the proxy synchronization update interval in seconds.
     */
    public int getProxyUpdateInterval() {
        Range range = Range.parse(proxyUpdateInterval, 2.0, 3.0);
        return Math.max(1, range.getRandomIntInclusive());
    }

    public boolean isDebug() { return debug; }
    public MessageManager getMessages() { return messageManager; }
    public String getBotWorldName() { return botWorldName; }
    public String getTimezone() { return timezone; }
    public boolean isJoinLeaveMessageEnable() { return joinLeaveMessageEnable; }
    public String getJoinMessage() { return joinMessage; }
    public String getLeaveMessage() { return leaveMessage; }
    public boolean isFakePluginEnable() { return fakePluginEnable; }
    public String getFakePluginName() { return fakePluginName; }
    public String getFakePluginVersion() { return fakePluginVersion; }
    public List<String> getFakePluginAuthors() { return fakePluginAuthors; }
    public String getFakePluginDescription() { return fakePluginDescription; }
    public String getFakePluginCommand() { return fakePluginCommand; }
    public boolean isHideInTab() { return hideInTab; }
    public boolean isFakePlayerJoinCommandsEnabled() { return fakePlayerJoinCommandsEnabled; }
    public List<String> getFakePlayerJoinCommands() { return fakePlayerJoinCommands; }
    public boolean isConsoleJoinCommandsEnabled() { return consoleJoinCommandsEnabled; }
    public List<String> getConsoleJoinCommands() { return consoleJoinCommands; }
    public int getBaseAmount() { return baseAmount; }
    public int getPercentRate() { return percentRate; }
    public ChatConfig getChatConfig() { return chatConfig; }
    public String getChatFormat() { return messageFormatEnable ? messageChatFormat : chatFormat; }
    public boolean isMessageFormatEnable() { return messageFormatEnable; }
    public boolean isProxyEnable() { return databaseEnabled && proxyEnable; }
    public String getBungeeName() { return bungeeName; }
    public String getRawDatabaseName() { return rawDatabaseName; }
    public boolean isDatabaseEnabled() { return databaseEnabled; }
    public boolean isRankWeightEnabled() { return rankWeightEnabled; }
    public Map<String, Integer> getRankWeights() { return rankWeights; }
    public String getJoinLeaveFormat() { return joinLeaveFormat; }
}